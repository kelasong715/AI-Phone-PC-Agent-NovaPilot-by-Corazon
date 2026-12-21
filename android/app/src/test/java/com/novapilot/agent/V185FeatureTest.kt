package com.novapilot.agent

import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.LiveVoiceEngine
import com.novapilot.agent.core.ScreenContextCorrector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.8.5：豆包流式语音配置 + 按屏幕内容纠正同音误识别。 */
class V185FeatureTest {

    // ---------- 豆包语音配置 ----------

    @Test
    fun doubaoEngineDefaultsAndSanitize() {
        val defaults = AppSettings()
        assertFalse(defaults.liveDoubaoConfigured)
        assertTrue(LiveVoiceEngine.DOUBAO.label.contains("豆包流式语音识别"))
        assertTrue(LiveVoiceEngine.DOUBAO.description.contains("1 元/小时"))
        assertEquals(
            "wss://openspeech.bytedance.com/api/v3/speech-to-text/realtime",
            LiveVoiceEngine.DOUBAO_REALTIME_ENDPOINT
        )
        assertEquals("seed-asr-realtime-2.0", LiveVoiceEngine.DOUBAO_REALTIME_MODEL)

        val configured = AppSettings(
            liveVoiceEngine = LiveVoiceEngine.DOUBAO,
            liveDoubaoApiKey = "  abc-123  "
        ).sanitized()
        assertEquals("abc-123", configured.liveDoubaoApiKey)
        assertTrue(configured.liveDoubaoConfigured)
        assertEquals(LiveVoiceEngine.DOUBAO, configured.liveVoiceEngine)
    }

    // ---------- 屏幕语境纠错 ----------

    private val chars = mapOf(
        '打' to "da", '开' to "kai", '微' to "wei", '信' to "xin", '威' to "wei",
        '找' to "zhao", '到' to "dao", '一' to "yi", '家' to "jia", '李' to "li",
        '嘉' to "jia", '给' to "gei", '他' to "ta", '发' to "fa", '消' to "xiao",
        '息' to "xi", '条' to "tiao", '店' to "dian", '今' to "jin", '天' to "tian",
        '去' to "qu", '了' to "le", '餐' to "can", '厅' to "ting", '张' to "zhang",
        '三' to "san", '珊' to "shan"
    )

    private fun fakePinyin(raw: String): String =
        raw.map { ch -> chars[ch] ?: ch.lowercaseChar().toString() }.joinToString("")

    @Test
    fun correctsContactTypoUsingScreenText() {
        val result = ScreenContextCorrector.correct(
            text = "打开微信找到一家给他发条消息",
            screenTexts = listOf("李嘉", "通讯录", "发消息", "返回"),
            pinyin = ::fakePinyin
        )
        assertEquals("打开微信找到李嘉给他发条消息", result.text)
        assertTrue(result.changed)
        assertEquals("一家", result.corrections.first().from)
        assertEquals("李嘉", result.corrections.first().to)
    }

    @Test
    fun keepsOrdinaryPhrasesAndMeasureWordsUntouched() {
        val screen = listOf("李嘉")
        val ordinary = ScreenContextCorrector.correct("今天去了一家餐厅", screen, ::fakePinyin)
        assertEquals("今天去了一家餐厅", ordinary.text)
        assertFalse(ordinary.changed)

        val measure = ScreenContextCorrector.correct("打开一家店", screen, ::fakePinyin)
        assertEquals("打开一家店", measure.text)
        assertFalse(measure.changed)

        val alreadyRight = ScreenContextCorrector.correct("给李嘉发消息", screen, ::fakePinyin)
        assertEquals("给李嘉发消息", alreadyRight.text)
        assertFalse(alreadyRight.changed)
    }

    @Test
    fun correctsExactHomophoneInsideActionContext() {
        val result = ScreenContextCorrector.correct(
            text = "打开威信找张三",
            screenTexts = listOf("微信", "通讯录"),
            pinyin = ::fakePinyin
        )
        // 微信拼音完全一致：威信 → 微信
        assertTrue(result.text.contains("微信"))
    }

    @Test
    fun extractCandidatesKeepsShortChineseTermsAndDeduplicates() {
        val list = ScreenContextCorrector.extractCandidates(listOf("李嘉", "李嘉", "发送", "聊天信息", "12:30"))
        assertTrue(list.contains("李嘉"))
        assertTrue(list.contains("聊天信息"))
        assertFalse(list.contains("发送"))
        assertEquals(1, list.count { it == "李嘉" })
    }

    @Test
    fun levenshteinWorksWithLimit() {
        assertEquals(1, ScreenContextCorrector.levenshtein("yijia", "lijia", 1))
        assertEquals(0, ScreenContextCorrector.levenshtein("weixin", "weixin", 2))
        assertTrue(ScreenContextCorrector.levenshtein("abcde", "vwxyz", 1) > 1)
    }
}