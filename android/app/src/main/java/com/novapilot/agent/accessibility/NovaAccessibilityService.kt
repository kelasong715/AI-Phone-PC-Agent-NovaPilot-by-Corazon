package com.novapilot.agent.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import com.novapilot.agent.app.AppGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * NovaPilot 的屏幕读取与手势执行入口。由系统在用户开启无障碍服务后绑定，
 * 不主动请求任何网络，只通过 AppController 把 DeviceController 交给执行引擎。
 */
class NovaAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var deviceController: AccessibilityDeviceController? = null
    private var overlay: FloatingControlOverlay? = null
    private var overlayJob: Job? = null
    private var liveOverlay: LiveHudOverlay? = null
    private var liveOverlayJob: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        try {
            val controller = deviceController ?: AccessibilityDeviceController(this).also {
                deviceController = it
            }
            val appController = AppGraph.ensureInit(applicationContext)
            appController.onDeviceConnected(controller)

            overlayJob?.cancel()
            overlay?.hide()
            val newOverlay = FloatingControlOverlay(
                this,
                object : FloatingControlOverlay.Callbacks {
                    override fun onStop() {
                        AppGraph.controllerOrNull()?.stopCurrentTask("你已从悬浮胶囊停止任务。")
                    }

                    override fun onPauseOrResume() {
                        AppGraph.controllerOrNull()?.togglePauseCurrentTask()
                    }

                    override fun onApprove() {
                        AppGraph.controllerOrNull()?.resolveConfirmation(true)
                    }

                    override fun onReject() {
                        AppGraph.controllerOrNull()?.resolveConfirmation(false)
                    }
                }
            )
            overlay = newOverlay
            overlayJob = serviceScope.launch {
                appController.taskState.collect { state -> newOverlay.render(state) }
            }

            liveOverlayJob?.cancel()
            liveOverlay?.destroy()
            val newLiveOverlay = LiveHudOverlay(
                this,
                object : LiveHudOverlay.Callbacks {
                    override fun onOpenLive() {
                        // 悬浮球只负责展示状态；单击打开实时页（控制按钮在实时页与通知栏）
                        val intent = Intent(this@NovaAccessibilityService, com.novapilot.agent.MainActivity::class.java).apply {
                            addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                            )
                            putExtra("com.novapilot.agent.extra.OPEN_LIVE", true)
                        }
                        runCatching { startActivity(intent) }
                    }
                }
            )
            liveOverlay = newLiveOverlay
            liveOverlayJob = serviceScope.launch {
                appController.liveState.collect { state -> newLiveOverlay.render(state) }
            }
        } catch (_: Throwable) {
            // 极端情况下（如系统刚启动资源受限）不让服务崩溃；系统会择机重连
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 引擎采用主动轮询屏幕的方式，不依赖事件回调
    }

    override fun onInterrupt() {
        // 无需处理：系统中断时 onUnbind / onDestroy 会触发清理
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun cleanup() {
        if (instance === this) instance = null
        overlayJob?.cancel()
        overlayJob = null
        overlay?.hide()
        overlay = null
        liveOverlayJob?.cancel()
        liveOverlayJob = null
        liveOverlay?.destroy()
        liveOverlay = null
        val controller = deviceController
        deviceController = null
        if (controller != null) {
            AppGraph.controllerOrNull()?.onDeviceDisconnected(controller)
        }
    }

    companion object {
        @Volatile
        var instance: NovaAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }
}