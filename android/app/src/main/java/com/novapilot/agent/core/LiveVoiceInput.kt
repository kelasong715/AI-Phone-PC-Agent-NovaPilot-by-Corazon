package com.novapilot.agent.core

/** 实时语音输入引擎的统一生命周期接口。 */
interface LiveVoiceInput {
    fun start()
    fun restart()
    fun pause()
    fun resume()

    /**
     * 语音打断后恢复收音：可附带用户开口前录到的 PCM 预卷（16kHz 单声道 16-bit），
     * 让识别器把被打断那一刻已经说出的开头部分也纳入识别。
     */
    fun resumeWithPreroll(preroll: ShortArray?) {
        resume()
    }

    fun stop()
}