package com.novapilot.agent.service

import android.Manifest
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.novapilot.agent.app.AppGraph
import com.novapilot.agent.core.LivePhase
import com.novapilot.agent.core.LiveUiState
import com.novapilot.agent.core.TaskPhase
import com.novapilot.agent.core.TaskUiState
import com.novapilot.agent.system.KeepAliveManager
import com.novapilot.agent.system.NotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 常驻前台服务：
 * - 任务执行期间保持前台优先级并展示当前步骤；
 * - 开启「后台守护」后即使空闲也驻留，降低被系统回收的概率；
 * - 未开启守护且当前没有任务时自动退出，不占通知栏。
 */
class AgentForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observeJob: Job? = null
    private var wakeLockRenewJob: Job? = null
    private var foregroundStarted = false
    private var lastNotificationKey: String? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wakeLockRequested = false

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.ensureChannels(applicationContext)
        val controller = AppGraph.ensureInit(applicationContext)
        try {
            startForegroundCompat(NotificationHelper.buildServiceNotification(this, controller.taskState.value))
            foregroundStarted = true
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground failed", t)
            stopSelf()
            return
        }

        observeJob = scope.launch {
            combine(controller.taskState, controller.settings, controller.liveState) { state, settings, live ->
                Triple(state, settings, live)
            }.collect { (state, settings, live) ->
                    val liveActive = live.isActive
                    val anyActive = state.isActive || liveActive
                    if (anyActive && settings.keepAwake) {
                        if (!wakeLockRequested) {
                            wakeLockRequested = true
                            acquireWakeLock()
                            startWakeLockRenewal()
                        }
                    } else {
                        wakeLockRequested = false
                        wakeLockRenewJob?.cancel()
                        wakeLockRenewJob = null
                        releaseWakeLock()
                    }
                    if (anyActive || settings.guardianEnabled) {
                        updateNotification(displayStateFor(state, live))
                    } else {
                        stopSelfCleanly()
                    }
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foregroundStarted) return START_NOT_STICKY
        val controller = AppGraph.ensureInit(applicationContext)
        when (intent?.action) {
            NotificationHelper.ACTION_STOP_TASK -> {
                if (controller.liveState.value.active) {
                    controller.stopLive("你已从通知栏停止实时互动。")
                } else {
                    controller.stopCurrentTask("你已从通知栏停止任务。")
                }
            }
            NotificationHelper.ACTION_TOGGLE_PAUSE -> {
                if (controller.liveState.value.active) controller.pauseOrResumeLive() else controller.togglePauseCurrentTask()
            }
            NotificationHelper.ACTION_APPROVE -> {
                if (controller.liveState.value.active) controller.resolveLiveConfirmation(true) else controller.resolveConfirmation(true)
            }
            NotificationHelper.ACTION_REJECT -> {
                if (controller.liveState.value.active) controller.resolveLiveConfirmation(false) else controller.resolveConfirmation(false)
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 用户从最近任务划掉应用时，借助 JobScheduler 周期任务尽快把守护服务拉回来
        if (AppGraph.controllerOrNull()?.settings?.value?.guardianEnabled == true) {
            KeepAliveManager.schedule(applicationContext)
            KeepAliveManager.startGuardianService(applicationContext)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        observeJob?.cancel()
        observeJob = null
        wakeLockRenewJob?.cancel()
        wakeLockRenewJob = null
        wakeLockRequested = false
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startWakeLockRenewal() {
        if (wakeLockRenewJob?.isActive == true) return
        wakeLockRenewJob = scope.launch {
            while (isActive) {
                delay(WAKE_LOCK_RENEW_INTERVAL_MS)
                if (wakeLockRequested) acquireWakeLock()
            }
        }
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(PowerManager::class.java) ?: return
            val lock = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NovaPilot:agentTask").apply {
                setReferenceCounted(false)
            }.also { wakeLock = it }
            // 每次以 30 分钟超时申请/续期；任务不限步数时由定时任务在到期前重新续期
            lock.acquire(MAX_WAKE_LOCK_MS)
        } catch (t: Throwable) {
            Log.w(TAG, "acquire wake lock failed", t)
        }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock
        wakeLock = null
        if (lock != null) {
            runCatching { if (lock.isHeld) lock.release() }
        }
    }

    private fun stopSelfCleanly() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foregroundStarted = false
        stopSelf()
    }

    private fun displayStateFor(state: TaskUiState, live: LiveUiState): TaskUiState {
        if (!live.isActive || state.isActive) return state
        val phase = when (live.phase) {
            LivePhase.PAUSED -> TaskPhase.PAUSED
            LivePhase.ERROR -> TaskPhase.ERROR
            LivePhase.ACTING -> TaskPhase.ACTING
            LivePhase.THINKING, LivePhase.CONNECTING -> TaskPhase.THINKING
            LivePhase.LISTENING, LivePhase.IDLE -> TaskPhase.ACTING
        }
        return TaskUiState(
            phase = phase,
            currentStep = live.currentStep,
            maxSteps = 0,
            statusText = "实时互动：${live.overlayTitle}",
            pendingConfirmation = live.pendingConfirmation,
            steps = live.steps,
            notice = live.notice.ifBlank { null }
        )
    }

    private fun updateNotification(state: TaskUiState) {
        val key = "${state.phase}|${state.currentStep}|${state.maxSteps}|${state.statusText}|${state.pauseReason}|${state.pendingConfirmation?.id}|${state.usage.apiCalls}"
        if (key == lastNotificationKey) return
        lastNotificationKey = key
        // Android 13+ 未授予通知权限时系统会隐藏通知，这里显式跳过，避免触发权限异常或无效刷新
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            NotificationManagerCompat.from(this)
                .notify(NotificationHelper.NOTIFICATION_ID, NotificationHelper.buildServiceNotification(this, state))
        } catch (t: SecurityException) {
            Log.w(TAG, "notify without permission", t)
        } catch (t: Throwable) {
            Log.w(TAG, "update notification failed", t)
        }
    }

    private fun startForegroundCompat(notification: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NotificationHelper.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NotificationHelper.NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val TAG = "NovaAgentService"
        private const val MAX_WAKE_LOCK_MS = 30 * 60 * 1000L
        private const val WAKE_LOCK_RENEW_INTERVAL_MS = 15 * 60 * 1000L
    }
}