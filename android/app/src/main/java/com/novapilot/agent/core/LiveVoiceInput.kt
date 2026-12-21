package com.novapilot.agent.core

/** 实时语音输入引擎的统一生命周期接口。 */
interface LiveVoiceInput {
    fun start()
    fun restart()
    fun pause()
    fun resume()
    fun stop()
}