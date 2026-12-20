package com.novapilot.agent.data

import android.content.Context
import com.novapilot.agent.core.ApiProfile
import com.novapilot.agent.core.TokenUsage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 单个接口槽位的累计 Token 用量（全部时间 + 当天）。 */
data class UsageStats(
    val slot: Int,
    val requests: Int = 0,
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val elapsedMs: Long = 0L,
    val todayDate: String = "",
    val todayRequests: Int = 0,
    val todayPromptTokens: Long = 0L,
    val todayCompletionTokens: Long = 0L,
    val todayElapsedMs: Long = 0L
) {
    val totalTokens: Long get() = promptTokens + completionTokens
    val todayTotalTokens: Long get() = todayPromptTokens + todayCompletionTokens

    fun estimatedCost(profile: ApiProfile): Double {
        val input = profile.priceInputPerMillion.coerceAtLeast(0.0) / 1_000_000.0
        val output = profile.priceOutputPerMillion.coerceAtLeast(0.0) / 1_000_000.0
        return promptTokens * input + completionTokens * output
    }

    fun todayEstimatedCost(profile: ApiProfile): Double {
        val input = profile.priceInputPerMillion.coerceAtLeast(0.0) / 1_000_000.0
        val output = profile.priceOutputPerMillion.coerceAtLeast(0.0) / 1_000_000.0
        return todayPromptTokens * input + todayCompletionTokens * output
    }
}

/**
 * 按接口槽位持久化模型调用统计（usage_stats.json）。
 * 只保存 Token 数与调用次数，不保存任何对话内容或 Key。
 */
class UsageStore(
    private val file: File,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val mutex = Mutex()
    private val _stats = MutableStateFlow(loadFromDisk())
    val stats: StateFlow<Map<Int, UsageStats>> = _stats.asStateFlow()

    suspend fun record(slot: Int, usage: TokenUsage, latencyMs: Long) = withContext(Dispatchers.IO) {
        if (slot !in 0 until 32) return@withContext
        mutex.withLock {
            val today = dayKey(clock())
            val current = _stats.value
            val old = current[slot] ?: UsageStats(slot = slot)
            val sameDay = old.todayDate == today
            val updated = old.copy(
                requests = old.requests + 1,
                promptTokens = old.promptTokens + usage.promptTokens.coerceAtLeast(0L),
                completionTokens = old.completionTokens + usage.completionTokens.coerceAtLeast(0L),
                elapsedMs = old.elapsedMs + latencyMs.coerceAtLeast(0L),
                todayDate = today,
                todayRequests = (if (sameDay) old.todayRequests else 0) + 1,
                todayPromptTokens = (if (sameDay) old.todayPromptTokens else 0L) + usage.promptTokens.coerceAtLeast(0L),
                todayCompletionTokens = (if (sameDay) old.todayCompletionTokens else 0L) +
                    usage.completionTokens.coerceAtLeast(0L),
                todayElapsedMs = (if (sameDay) old.todayElapsedMs else 0L) + latencyMs.coerceAtLeast(0L)
            )
            persist(current + (slot to updated), today)
        }
    }

    suspend fun reset(slot: Int) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = _stats.value
            if (slot !in current) return@withLock
            persist(current - slot, dayKey(clock()))
        }
    }

    /** 读取时把跨天的当日统计归零，避免界面显示昨天数据。 */
    fun normalized(now: Long = clock()): Map<Int, UsageStats> {
        val today = dayKey(now)
        return _stats.value.mapValues { (_, item) ->
            if (item.todayDate == today) item
            else item.copy(
                todayDate = today,
                todayRequests = 0,
                todayPromptTokens = 0L,
                todayCompletionTokens = 0L,
                todayElapsedMs = 0L
            )
        }
    }

    private suspend fun persist(map: Map<Int, UsageStats>, today: String) {
        val normalizedMap = map.mapValues { (_, item) ->
            if (item.todayDate == today) item
            else item.copy(
                todayDate = today,
                todayRequests = 0,
                todayPromptTokens = 0L,
                todayCompletionTokens = 0L,
                todayElapsedMs = 0L
            )
        }
        runCatching {
            file.parentFile?.mkdirs()
            val root = JSONObject()
            root.put("version", 1)
            root.put("day", today)
            val arr = JSONArray()
            normalizedMap.values.sortedBy { it.slot }.forEach { item ->
                arr.put(
                    JSONObject()
                        .put("slot", item.slot)
                        .put("requests", item.requests)
                        .put("promptTokens", item.promptTokens)
                        .put("completionTokens", item.completionTokens)
                        .put("elapsedMs", item.elapsedMs)
                        .put("todayDate", item.todayDate)
                        .put("todayRequests", item.todayRequests)
                        .put("todayPromptTokens", item.todayPromptTokens)
                        .put("todayCompletionTokens", item.todayCompletionTokens)
                        .put("todayElapsedMs", item.todayElapsedMs)
                )
            }
            root.put("slots", arr)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString())
                tmp.delete()
            }
            _stats.value = normalizedMap
        }
    }

    private fun loadFromDisk(): Map<Int, UsageStats> {
        if (!file.isFile) return emptyMap()
        return runCatching {
            val root = JSONObject(file.readText())
            val arr = root.optJSONArray("slots") ?: JSONArray()
            val result = LinkedHashMap<Int, UsageStats>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val slot = o.optInt("slot", -1)
                if (slot !in 0 until 32) continue
                result[slot] = UsageStats(
                    slot = slot,
                    requests = o.optInt("requests", 0).coerceAtLeast(0),
                    promptTokens = o.optLong("promptTokens", 0L).coerceAtLeast(0L),
                    completionTokens = o.optLong("completionTokens", 0L).coerceAtLeast(0L),
                    elapsedMs = o.optLong("elapsedMs", 0L).coerceAtLeast(0L),
                    todayDate = o.optString("todayDate", ""),
                    todayRequests = o.optInt("todayRequests", 0).coerceAtLeast(0),
                    todayPromptTokens = o.optLong("todayPromptTokens", 0L).coerceAtLeast(0L),
                    todayCompletionTokens = o.optLong("todayCompletionTokens", 0L).coerceAtLeast(0L),
                    todayElapsedMs = o.optLong("todayElapsedMs", 0L).coerceAtLeast(0L)
                )
            }
            result
        }.getOrDefault(emptyMap())
    }

    companion object {
        private const val FILE_NAME = "usage_stats.json"

        fun create(context: Context): UsageStore =
            UsageStore(File(context.applicationContext.filesDir, FILE_NAME))

        fun dayKey(now: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))
    }
}