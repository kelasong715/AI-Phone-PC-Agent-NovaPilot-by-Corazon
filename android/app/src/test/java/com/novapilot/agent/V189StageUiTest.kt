package com.novapilot.agent

import com.novapilot.agent.core.AssistantMode
import com.novapilot.agent.core.LivePhase
import com.novapilot.agent.core.LiveUiState
import com.novapilot.agent.core.ModeSwipe
import com.novapilot.agent.core.PendingConfirmation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.8.9：星轨球旁常驻阶段文字 + 主界面左右滑动切换对话/工作模式。 */
class V189StageUiTest {

    @Test
    fun stageLabelShowsListeningAndHeardPartial() {
        val listening = LiveUiState(
            active = true,
            phase = LivePhase.LISTENING,
            micEnabled = true,
            lastPartial = "打开微信给李嘉发消息"
        )
        assertEquals("正在听你说…", listening.stageLabelTitle)
        assertTrue(listening.stageLabelDetail.contains("听到："))
        assertTrue(listening.stageLabelDetail.contains("打开微信"))
    }

    @Test
    fun stageLabelClearlySeparatesPreparingAndThinking() {
        val preparing = LiveUiState(active = true, phase = LivePhase.PREPARING, statusText = "正在读取屏幕（还没开始思考）…")
        assertEquals("准备中（还没开始思考）", preparing.stageLabelTitle)
        assertTrue(preparing.stageLabelDetail.contains("还没开始思考"))

        val thinking = LiveUiState(active = true, phase = LivePhase.THINKING, statusText = "大模型思考中…")
        assertEquals("大模型思考中…", thinking.stageLabelTitle)
        assertTrue(thinking.stageLabelDetail.contains("等待模型回复"))
        assertTrue(!thinking.stageLabelTitle.contains("准备"))
    }

    @Test
    fun stageLabelShowsActionSpeakingPausedErrorAndConfirm() {
        val acting = LiveUiState(active = true, phase = LivePhase.ACTING, currentAction = "点击 搜索")
        assertEquals("执行动作中…", acting.stageLabelTitle)
        assertEquals("点击 搜索", acting.stageLabelDetail)

        val speaking = LiveUiState(active = true, phase = LivePhase.LISTENING, speaking = true, micEnabled = true)
        assertEquals("正在播报…", speaking.stageLabelTitle)
        assertTrue(speaking.stageLabelDetail.contains("打断"))

        val paused = LiveUiState(active = true, phase = LivePhase.PAUSED)
        assertEquals("已暂停", paused.stageLabelTitle)

        val error = LiveUiState(active = true, phase = LivePhase.ERROR, error = "接口超时")
        assertEquals("出错了", error.stageLabelTitle)
        assertEquals("接口超时", error.stageLabelDetail)

        val confirm = LiveUiState(
            active = true,
            phase = LivePhase.PAUSED,
            pendingConfirmation = PendingConfirmation(
                stepIndex = 1,
                actionType = "send_message",
                actionSummary = "发送消息给李嘉",
                riskReason = "发送消息属于敏感操作"
            )
        )
        assertEquals("等你确认", confirm.stageLabelTitle)
        assertEquals("发送消息给李嘉", confirm.stageLabelDetail)
        assertEquals("", LiveUiState(active = false).stageLabelTitle)
    }

    @Test
    fun leftSwipeGoesToNextModeAndRightSwipeGoesBack() {
        // 只有两个模式：任意方向滑动都切到另一个模式（左滑去下一个，右滑回上一个，两个模式时互为同一个）
        assertEquals(AssistantMode.WORK, ModeSwipe.targetMode(AssistantMode.CHAT, -200f, 72f))
        assertEquals(AssistantMode.CHAT, ModeSwipe.targetMode(AssistantMode.WORK, 200f, 72f))
        assertEquals(AssistantMode.WORK, ModeSwipe.targetMode(AssistantMode.CHAT, 200f, 72f))
        assertEquals(AssistantMode.CHAT, ModeSwipe.targetMode(AssistantMode.WORK, -200f, 72f))
        assertNull(ModeSwipe.targetMode(AssistantMode.CHAT, -40f, 72f))
        assertNull(ModeSwipe.targetMode(AssistantMode.CHAT, 0f, 72f))
        assertNotNull(ModeSwipe.targetMode(AssistantMode.WORK, 120f, 72f))
    }
}