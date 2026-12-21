package com.novapilot.agent.data

import android.content.Context
import android.content.SharedPreferences
import com.novapilot.agent.core.ApiProfile
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.AssistantMode
import com.novapilot.agent.core.ConfirmMode
import com.novapilot.agent.core.LiveVoiceEngine
import com.novapilot.agent.core.ProviderPresets
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val vault = SecretVault(context.applicationContext)
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    @Synchronized
    fun update(newSettings: AppSettings) {
        val sanitized = newSettings.sanitized()
        val old = _settings.value
        // 每套接口的 Key 独立加密保存：第 0 套沿用旧 api_key 槽位，第 1 套沿用旧 api_key_secondary，第 2~5 套使用新槽位
        for (slot in 0 until AppSettings.MAX_PROFILES) {
            val newKey = sanitized.profile(slot).apiKey
            val oldKey = old.profile(slot).apiKey
            if (newKey != oldKey) {
                runCatching { vault.saveSlot(slot, newKey) }
            }
        }
        if (sanitized.liveRealtimeApiKey != old.liveRealtimeApiKey) {
            runCatching { vault.saveRealtime(sanitized.liveRealtimeApiKey) }
        }
        if (sanitized.liveDoubaoApiKey != old.liveDoubaoApiKey) {
            runCatching { vault.saveSpeech(sanitized.liveDoubaoApiKey) }
        }
        val editor = prefs.edit()
        writeSettings(editor, sanitized)
        editor.apply()
        _settings.value = sanitized
    }

    private fun writeSettings(editor: SharedPreferences.Editor, settings: AppSettings) {
        val clean = settings.sanitized()
        val active = clean.activeProfile
        editor
            // 兼容旧版与外部快速读取的「当前生效接口」镜像字段
            .putString(KEY_PROVIDER, active.providerId)
            .putString(KEY_BASE_URL, active.baseUrl)
            .putString(KEY_MODEL, active.model)
            .putString(KEY_ASSISTANT_MODE, clean.assistantMode.name)
            .putBoolean(KEY_VISION, active.visionEnabled)
            .putString(KEY_CONFIRM_MODE, clean.confirmMode.name)
            .putInt(KEY_MAX_STEPS, clean.maxSteps)
            .putLong(KEY_STEP_DELAY, clean.stepDelayMs)
            .putBoolean(KEY_GUARDIAN, clean.guardianEnabled)
            .putBoolean(KEY_KEEP_AWAKE, clean.keepAwake)
            .putInt(KEY_TIMEOUT, clean.requestTimeoutSec)
            .putFloat(KEY_TEMPERATURE, clean.temperature.toFloat())
            .putBoolean(KEY_RETURN_HOME, clean.returnHomeBeforeTask)
            .putBoolean(KEY_AUTO_FAILOVER, clean.autoFailover)
            .putInt(KEY_ACTIVE_SLOT, clean.safeActiveSlot)
            .putInt(KEY_PROFILE_COUNT, clean.apiProfiles.size)
            .putInt(KEY_SCHEMA_VERSION, SETTINGS_SCHEMA_VERSION)
            .putString(KEY_LIVE_TRANSPORT, clean.liveTransport.name)
            .putString(KEY_LIVE_REALTIME_URL, clean.liveRealtimeBaseUrl)
            .putString(KEY_LIVE_REALTIME_MODEL, clean.liveRealtimeModel)
            .putBoolean(KEY_LIVE_CONTINUOUS_VOICE, clean.liveContinuousVoice)
            .putString(KEY_LIVE_VOICE_ENGINE, clean.liveVoiceEngine.name)
            .putBoolean(KEY_LIVE_SPEAK_REPLIES, clean.liveSpeakReplies)
            .putBoolean(KEY_LIVE_PROACTIVE_ANNOTATE, clean.liveProactiveAnnotate)
            // 清理 v3 遗留的固定第二套字段
            .remove(KEY_SECONDARY_PROVIDER)
            .remove(KEY_SECONDARY_BASE_URL)
            .remove(KEY_SECONDARY_MODEL)
            .remove(KEY_SECONDARY_VISION)

        for (slot in 0 until AppSettings.MAX_PROFILES) {
            val profile = clean.apiProfiles.getOrNull(slot)
            if (profile != null) {
                editor
                    .putString(profileProviderKey(slot), profile.providerId)
                    .putString(profileBaseUrlKey(slot), profile.baseUrl)
                    .putString(profileModelKey(slot), profile.model)
                    .putBoolean(profileVisionKey(slot), profile.visionEnabled)
                    .putString(profileRemarkKey(slot), profile.remark)
                    .putString(profilePriceInputKey(slot), profile.priceInputPerMillion.toString())
                    .putString(profilePriceOutputKey(slot), profile.priceOutputPerMillion.toString())
            } else {
                editor
                    .remove(profileProviderKey(slot))
                    .remove(profileBaseUrlKey(slot))
                    .remove(profileModelKey(slot))
                    .remove(profileVisionKey(slot))
                    .remove(profileRemarkKey(slot))
                    .remove(profilePriceInputKey(slot))
                    .remove(profilePriceOutputKey(slot))
            }
        }
    }

    private fun load(): AppSettings {
        val storedSchema = runCatching { prefs.getInt(KEY_SCHEMA_VERSION, 1) }.getOrDefault(1)
        return when {
            storedSchema < 2 -> migrateFromV1ToV4()
            storedSchema < 3 -> migrateFromV2ToV4()
            storedSchema < 4 -> migrateFromV3ToV4()
            else -> loadCurrent()
        }
    }

    /** v1 → v4：切回 DeepSeek 官方默认配置 + 无上限步数，清空第三方旧 Key，只保留一套接口。 */
    private fun migrateFromV1ToV4(): AppSettings {
        val defaults = AppSettings()
        val oldBase = prefs.getString(KEY_BASE_URL, null)
        val oldKey = runCatching { vault.load() }.getOrDefault("")
        val migrated = SettingsMigrations.migrateToV2(
            oldBaseUrl = oldBase,
            oldApiKey = oldKey,
            oldConfirmModeName = prefs.getString(KEY_CONFIRM_MODE, defaults.confirmMode.name),
            oldStepDelayMs = prefs.getLong(KEY_STEP_DELAY, defaults.stepDelayMs),
            oldGuardianEnabled = prefs.getBoolean(KEY_GUARDIAN, defaults.guardianEnabled),
            oldKeepAwake = prefs.getBoolean(KEY_KEEP_AWAKE, defaults.keepAwake),
            oldRequestTimeoutSec = prefs.getInt(KEY_TIMEOUT, defaults.requestTimeoutSec),
            oldTemperature = prefs.getFloat(KEY_TEMPERATURE, defaults.temperature.toFloat()).toDouble()
        ).sanitized()
        runCatching {
            // 先处理 Key（不属于官方的旧 Key 会在这里被清空），成功后写入 schema 版本，避免半途失败却标记迁移完成
            vault.saveSlot(0, migrated.apiKey)
            for (slot in 1 until AppSettings.MAX_PROFILES) vault.saveSlot(slot, "")
            val editor = prefs.edit()
            writeSettings(editor, migrated)
            editor.apply()
        }
        return migrated
    }

    /** v2 → v4：保留原单套配置作为列表第 0 套（当前生效），不额外添加预设备注。 */
    private fun migrateFromV2ToV4(): AppSettings {
        val defaults = AppSettings()
        val legacy = ApiProfile(
            providerId = validProviderId(prefs.getString(KEY_PROVIDER, defaults.providerId)),
            baseUrl = prefs.getString(KEY_BASE_URL, defaults.baseUrl) ?: defaults.baseUrl,
            apiKey = runCatching { vault.load() }.getOrDefault(""),
            model = prefs.getString(KEY_MODEL, defaults.model) ?: defaults.model,
            visionEnabled = prefs.getBoolean(KEY_VISION, defaults.visionEnabled),
            remark = ""
        ).sanitized()
        val migrated = readGeneralPrefs(defaults)
            .copy(
                apiProfiles = SettingsMigrations.migrateToV4FromV2(legacy),
                activeSlot = 0
            )
            .sanitized()
        runCatching {
            vault.saveSlot(0, migrated.apiKey)
            for (slot in 1 until AppSettings.MAX_PROFILES) vault.saveSlot(slot, "")
            val editor = prefs.edit()
            writeSettings(editor, migrated)
            editor.apply()
        }
        return migrated
    }

    /** v3 → v4：把固定的方案 A / 方案 B 转成有序列表，清空旧版没有的备注，保持当前生效接口不变。 */
    private fun migrateFromV3ToV4(): AppSettings {
        val defaults = AppSettings()
        val top = ApiProfile(
            providerId = validProviderId(prefs.getString(KEY_PROVIDER, defaults.providerId)),
            baseUrl = prefs.getString(KEY_BASE_URL, defaults.baseUrl) ?: defaults.baseUrl,
            apiKey = runCatching { vault.load() }.getOrDefault(""),
            model = prefs.getString(KEY_MODEL, defaults.model) ?: defaults.model,
            visionEnabled = prefs.getBoolean(KEY_VISION, defaults.visionEnabled),
            remark = ""
        ).sanitized()
        val secondaryDefaults = ApiProfile.blankCustom()
        val secondary = ApiProfile(
            providerId = validProviderId(prefs.getString(KEY_SECONDARY_PROVIDER, secondaryDefaults.providerId)),
            baseUrl = prefs.getString(KEY_SECONDARY_BASE_URL, secondaryDefaults.baseUrl)
                ?: secondaryDefaults.baseUrl,
            apiKey = runCatching { vault.loadSecondary() }.getOrDefault(""),
            model = prefs.getString(KEY_SECONDARY_MODEL, secondaryDefaults.model) ?: secondaryDefaults.model,
            visionEnabled = prefs.getBoolean(KEY_SECONDARY_VISION, secondaryDefaults.visionEnabled),
            remark = ""
        ).sanitized()
        val oldActiveSlot = prefs.getInt(KEY_ACTIVE_SLOT, 0).coerceIn(0, 1)
        val migrated = readGeneralPrefs(defaults)
            .copy(
                apiProfiles = SettingsMigrations.migrateToV4FromV3(top, secondary, oldActiveSlot),
                activeSlot = oldActiveSlot
            )
            .sanitized()
        runCatching {
            for (slot in 0 until AppSettings.MAX_PROFILES) {
                vault.saveSlot(slot, migrated.apiProfiles.getOrNull(slot)?.apiKey.orEmpty())
            }
            val editor = prefs.edit()
            writeSettings(editor, migrated)
            editor.apply()
        }
        return migrated
    }

    private fun loadCurrent(): AppSettings {
        val defaults = AppSettings()
        val profileCount = runCatching {
            prefs.getInt(KEY_PROFILE_COUNT, 1).coerceIn(1, AppSettings.MAX_PROFILES)
        }.getOrDefault(1)
        val storedActiveSlot = runCatching { prefs.getInt(KEY_ACTIVE_SLOT, 0) }.getOrDefault(0)
        return try {
            val profiles = (0 until profileCount).map { slot ->
                val fallback = if (slot == 0) ApiProfile() else ApiProfile.blankCustom()
                ApiProfile(
                    providerId = validProviderId(
                        prefs.getString(profileProviderKey(slot), fallback.providerId),
                        fallback.providerId
                    ),
                    baseUrl = prefs.getString(profileBaseUrlKey(slot), fallback.baseUrl) ?: fallback.baseUrl,
                    apiKey = vault.loadSlot(slot),
                    model = prefs.getString(profileModelKey(slot), fallback.model) ?: fallback.model,
                    visionEnabled = prefs.getBoolean(profileVisionKey(slot), fallback.visionEnabled),
                    remark = prefs.getString(profileRemarkKey(slot), "") ?: "",
                    priceInputPerMillion = prefs.getString(profilePriceInputKey(slot), "0")
                        ?.toDoubleOrNull() ?: 0.0,
                    priceOutputPerMillion = prefs.getString(profilePriceOutputKey(slot), "0")
                        ?.toDoubleOrNull() ?: 0.0
                ).sanitized()
            }
            readGeneralPrefs(defaults)
                .copy(apiProfiles = profiles, activeSlot = storedActiveSlot)
                .sanitized()
        } catch (_: Throwable) {
            val fallbackProfiles = (0 until profileCount).map { slot ->
                val fallback = if (slot == 0) ApiProfile() else ApiProfile.blankCustom()
                fallback.copy(apiKey = runCatching { vault.loadSlot(slot) }.getOrDefault(""))
            }
            defaults.copy(apiProfiles = fallbackProfiles, activeSlot = storedActiveSlot).sanitized()
        }
    }

    private fun readGeneralPrefs(base: AppSettings): AppSettings {
        val confirmMode = prefs.getString(KEY_CONFIRM_MODE, base.confirmMode.name)
            ?.let { name -> runCatching { ConfirmMode.valueOf(name) }.getOrNull() }
            ?: base.confirmMode
        val assistantMode = prefs.getString(KEY_ASSISTANT_MODE, base.assistantMode.name)
            ?.let { name -> runCatching { AssistantMode.valueOf(name) }.getOrNull() }
            ?: base.assistantMode
        val liveTransport = prefs.getString(KEY_LIVE_TRANSPORT, base.liveTransport.name)
            ?.let { name -> runCatching { com.novapilot.agent.core.LiveTransportMode.valueOf(name) }.getOrNull() }
            ?: base.liveTransport
        return base.copy(
            assistantMode = assistantMode,
            confirmMode = confirmMode,
            maxSteps = prefs.getInt(KEY_MAX_STEPS, base.maxSteps),
            stepDelayMs = prefs.getLong(KEY_STEP_DELAY, base.stepDelayMs),
            guardianEnabled = prefs.getBoolean(KEY_GUARDIAN, base.guardianEnabled),
            keepAwake = prefs.getBoolean(KEY_KEEP_AWAKE, base.keepAwake),
            requestTimeoutSec = prefs.getInt(KEY_TIMEOUT, base.requestTimeoutSec),
            temperature = prefs.getFloat(KEY_TEMPERATURE, base.temperature.toFloat()).toDouble(),
            returnHomeBeforeTask = prefs.getBoolean(KEY_RETURN_HOME, base.returnHomeBeforeTask),
            autoFailover = prefs.getBoolean(KEY_AUTO_FAILOVER, base.autoFailover),
            liveTransport = liveTransport,
            liveRealtimeBaseUrl = prefs.getString(KEY_LIVE_REALTIME_URL, base.liveRealtimeBaseUrl) ?: base.liveRealtimeBaseUrl,
            liveRealtimeApiKey = runCatching { vault.loadRealtime() }.getOrDefault(""),
            liveRealtimeModel = prefs.getString(KEY_LIVE_REALTIME_MODEL, base.liveRealtimeModel) ?: base.liveRealtimeModel,
            liveContinuousVoice = prefs.getBoolean(KEY_LIVE_CONTINUOUS_VOICE, base.liveContinuousVoice),
            liveVoiceEngine = prefs.getString(KEY_LIVE_VOICE_ENGINE, base.liveVoiceEngine.name)
                ?.let { name -> runCatching { LiveVoiceEngine.valueOf(name) }.getOrNull() }
                ?: base.liveVoiceEngine,
            liveDoubaoApiKey = runCatching { vault.loadSpeech() }.getOrDefault(""),
            liveSpeakReplies = prefs.getBoolean(KEY_LIVE_SPEAK_REPLIES, base.liveSpeakReplies),
            liveProactiveAnnotate = prefs.getBoolean(KEY_LIVE_PROACTIVE_ANNOTATE, base.liveProactiveAnnotate)
        )
    }

    private fun validProviderId(raw: String?, fallback: String = ProviderPresets.CUSTOM_ID): String {
        val id = raw?.takeIf { candidate -> ProviderPresets.all.any { it.id == candidate } } ?: fallback
        return id.ifBlank { fallback }
    }

    companion object {
        private const val PREFS_NAME = "nova_settings"
        private const val SETTINGS_SCHEMA_VERSION = 4
        private const val KEY_SCHEMA_VERSION = "settings_schema"
        private const val KEY_ASSISTANT_MODE = "assistant_mode"
        private const val KEY_PROVIDER = "provider_id"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_MODEL = "model"
        private const val KEY_CONFIRM_MODE = "confirm_mode"
        private const val KEY_MAX_STEPS = "max_steps"
        private const val KEY_STEP_DELAY = "step_delay_ms"
        private const val KEY_VISION = "vision_enabled"
        private const val KEY_GUARDIAN = "guardian_enabled"
        private const val KEY_KEEP_AWAKE = "keep_awake"
        private const val KEY_TIMEOUT = "request_timeout_sec"
        private const val KEY_TEMPERATURE = "temperature"
        private const val KEY_RETURN_HOME = "return_home_before_task"
        private const val KEY_AUTO_FAILOVER = "auto_failover"
        private const val KEY_LIVE_TRANSPORT = "live_transport"
        private const val KEY_LIVE_REALTIME_URL = "live_realtime_url"
        private const val KEY_LIVE_REALTIME_MODEL = "live_realtime_model"
        private const val KEY_LIVE_CONTINUOUS_VOICE = "live_continuous_voice"
    private const val KEY_LIVE_VOICE_ENGINE = "live_voice_engine"
        private const val KEY_LIVE_SPEAK_REPLIES = "live_speak_replies"
        private const val KEY_LIVE_PROACTIVE_ANNOTATE = "live_proactive_annotate"
        private const val KEY_ACTIVE_SLOT = "active_slot"
        private const val KEY_PROFILE_COUNT = "api_profile_count"
        private const val KEY_SECONDARY_PROVIDER = "secondary_provider_id"
        private const val KEY_SECONDARY_BASE_URL = "secondary_base_url"
        private const val KEY_SECONDARY_MODEL = "secondary_model"
        private const val KEY_SECONDARY_VISION = "secondary_vision_enabled"

        private fun profileProviderKey(slot: Int) = "api_profile_${slot}_provider"
        private fun profileBaseUrlKey(slot: Int) = "api_profile_${slot}_base_url"
        private fun profileModelKey(slot: Int) = "api_profile_${slot}_model"
        private fun profileVisionKey(slot: Int) = "api_profile_${slot}_vision"
        private fun profileRemarkKey(slot: Int) = "api_profile_${slot}_remark"
        private fun profilePriceInputKey(slot: Int) = "api_profile_${slot}_price_input"
        private fun profilePriceOutputKey(slot: Int) = "api_profile_${slot}_price_output"

        /** 供 BootReceiver / 保活任务在不初始化整套依赖时快速读取。 */
        fun isGuardianEnabled(context: Context): Boolean {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return runCatching { prefs.getBoolean(KEY_GUARDIAN, true) }.getOrDefault(true)
        }

        fun getProviderId(context: Context): String {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return runCatching { prefs.getString(KEY_PROVIDER, ProviderPresets.DEEPSEEK_ID) }.getOrNull()
                ?: ProviderPresets.DEEPSEEK_ID
        }
    }
}