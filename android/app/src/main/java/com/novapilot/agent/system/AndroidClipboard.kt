package com.novapilot.agent.system

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 系统剪贴板读写。Android 10+ 限制后台应用读取剪贴板，
 * 因此读取不到时返回 null，由引擎提示用户把 NovaPilot 切回前台或手动复制。
 */
object AndroidClipboard {
    suspend fun readText(context: Context): String? = withContext(Dispatchers.Main.immediate) {
        runCatching {
            val manager = context.applicationContext.getSystemService(ClipboardManager::class.java)
            val clip = manager?.primaryClip ?: return@runCatching null
            if (clip.itemCount <= 0) return@runCatching null
            val sb = StringBuilder()
            for (i in 0 until clip.itemCount) {
                val text = clip.getItemAt(i).coerceToText(context.applicationContext)?.toString().orEmpty()
                if (text.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(text)
                }
            }
            sb.toString().takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    suspend fun writeText(context: Context, text: String): Boolean = withContext(Dispatchers.Main.immediate) {
        runCatching {
            val manager = context.applicationContext.getSystemService(ClipboardManager::class.java) ?: return@runCatching false
            manager.setPrimaryClip(ClipData.newPlainText("NovaPilot", text))
            true
        }.getOrDefault(false)
    }
}