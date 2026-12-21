package com.novapilot.agent

import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.LiveVoiceEngine
import com.novapilot.agent.core.VoskTextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.8.3：内置离线中文语音（Vosk）配置、文本整理与 JSON 解析。 */
class LocalVoiceV183Test {

    @Test
    fun offlineEngineIsDefaultAndSelectable() {
        assertEquals(LiveVoiceEngine.OFFLINE, AppSettings().liveVoiceEngine)
        assertEquals(listOf(LiveVoiceEngine.OFFLINE, LiveVoiceEngine.SYSTEM, LiveVoiceEngine.DOUBAO), LiveVoiceEngine.values().toList())
        assertTrue(LiveVoiceEngine.OFFLINE.label.contains("离线中文"))
        assertTrue(LiveVoiceEngine.OFFLINE.description.contains("Vosk"))
        assertTrue(LiveVoiceEngine.SYSTEM.label.contains("系统语音"))
        assertTrue(LiveVoiceEngine.DOUBAO.label.contains("豆包"))
    }

    @Test
    fun sanitizedKeepsSelectedEngine() {
        assertEquals(LiveVoiceEngine.OFFLINE, AppSettings().sanitized().liveVoiceEngine)
        assertEquals(
            LiveVoiceEngine.SYSTEM,
            AppSettings(liveVoiceEngine = LiveVoiceEngine.SYSTEM).sanitized().liveVoiceEngine
        )
    }

    @Test
    fun normalizerRemovesCjkWordSpacesAndKeepsEnglishSpacing() {
        assertEquals("打开微信给张三发消息", VoskTextNormalizer.normalize("打 开 微 信 给 张 三 发 消 息"))
        assertEquals("打开Chrome浏览器", VoskTextNormalizer.normalize("打 开 Chrome 浏 览 器"))
        assertEquals("你好，世界！", VoskTextNormalizer.normalize("你 好 ， 世 界 ！"))
        assertEquals("open settings please", VoskTextNormalizer.normalize("  open   settings   please "))
        assertEquals("", VoskTextNormalizer.normalize("   "))
    }

    @Test
    fun extractParsesPartialAndFinalJsonSafely() {
        assertEquals("打 开 设 置", VoskTextNormalizer.extract("{\"text\" : \"打 开 设 置\"}", "text"))
        assertEquals("打 开", VoskTextNormalizer.extract("{\"partial\" : \"打 开\"}", "partial"))
        assertEquals("", VoskTextNormalizer.extract("not-json", "text"))
        assertEquals("", VoskTextNormalizer.extract("{}", "text"))
    }
}