package com.novapilot.agent.system

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import com.novapilot.agent.MainActivity
import com.novapilot.agent.R
import com.novapilot.agent.core.PendingConfirmation
import com.novapilot.agent.core.TaskPhase
import com.novapilot.agent.core.TaskUiState
import com.novapilot.agent.service.AgentForegroundService

object NotificationHelper {
    const val CHANNEL_GUARDIAN = "nova_guardian"
    const val CHANNEL_IMPORTANT = "nova_important"
    const val NOTIFICATION_ID = 4201
    const val ALERT_NOTIFICATION_ID = 4202
    const val ACTION_STOP_TASK = "com.novapilot.agent.action.STOP_TASK"
    const val ACTION_TOGGLE_PAUSE = "com.novapilot.agent.action.TOGGLE_PAUSE"
    const val ACTION_APPROVE = "com.novapilot.agent.action.APPROVE_CONFIRM"
    const val ACTION_REJECT = "com.novapilot.agent.action.REJECT_CONFIRM"

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val guardian = NotificationChannel(
            CHANNEL_GUARDIAN,
            "后台守护与任务状态",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "显示 NovaPilot 的后台守护状态与正在执行的任务进度"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        val important = NotificationChannel(
            CHANNEL_IMPORTANT,
            "任务确认与完成提醒",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "敏感操作等待你确认、任务完成或失败时提醒"
            enableLights(true)
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 260L, 140L, 260L)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        manager.createNotificationChannel(guardian)
        manager.createNotificationChannel(important)
    }

    private fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun contentIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        1,
        Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun serviceAction(context: Context, action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            context,
            requestCode,
            Intent(context, AgentForegroundService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    fun buildServiceNotification(context: Context, state: TaskUiState): Notification {
        val pending = state.pendingConfirmation
        val waiting = state.phase == TaskPhase.WAITING_CONFIRM && pending != null
        val paused = state.phase == TaskPhase.PAUSED
        val title: String
        val text: String
        when {
            waiting -> {
                title = "NovaPilot 等待你的确认"
                text = pending?.actionSummary ?: "有敏感操作等待确认"
            }
            paused -> {
                title = "NovaPilot 任务已暂停"
                text = state.pauseReason?.takeIf { it.isNotBlank() }
                    ?: state.statusText.trim().ifBlank { "点「继续」接着执行" }
            }
            state.isActive -> {
                title = "NovaPilot 正在执行任务"
                val prefix = if (state.currentStep > 0) state.stepProgressText() + " · " else ""
                text = prefix + state.statusText.trim().ifBlank { "正在操控手机…" }
            }
            else -> {
                title = "NovaPilot 后台守护中"
                text = "无障碍与后台保活已开启，点按返回应用"
            }
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_GUARDIAN)
            .setSmallIcon(R.drawable.ic_stat_nova)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent(context))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        if (state.isActive) {
            if (!waiting) {
                builder.addAction(
                    NotificationCompat.Action(
                        IconCompat.createWithResource(context, R.drawable.ic_stat_nova),
                        if (paused) "继续任务" else "暂停任务",
                        serviceAction(context, ACTION_TOGGLE_PAUSE, 3)
                    )
                )
            }
            builder.addAction(
                NotificationCompat.Action(
                    IconCompat.createWithResource(context, R.drawable.ic_stat_nova),
                    "停止任务",
                    serviceAction(context, ACTION_STOP_TASK, 2)
                )
            )
        }
        return builder.build()
    }

    /** 高优先级确认提醒（带「允许一次 / 拒绝」按钮），用于用户不在应用内或屏幕熄灭时。 */
    @SuppressLint("MissingPermission") // canNotify 已检查 Android 13+ POST_NOTIFICATIONS 与通知总开关，notify 另用 runCatching 兜底
    fun showConfirmationAlert(context: Context, request: PendingConfirmation) {
        if (!canNotify(context)) return
        val text = "${request.actionSummary}\n${request.riskReason}"
        val notification = NotificationCompat.Builder(context, CHANNEL_IMPORTANT)
            .setSmallIcon(R.drawable.ic_stat_nova)
            .setContentTitle("敏感操作等待你确认")
            .setContentText(request.actionSummary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent(context))
            .setAutoCancel(false)
            .setOngoing(false)
            .setOnlyAlertOnce(false)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .addAction(
                0,
                "拒绝",
                serviceAction(context, ACTION_REJECT, 5)
            )
            .addAction(
                0,
                "允许一次",
                serviceAction(context, ACTION_APPROVE, 4)
            )
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(ALERT_NOTIFICATION_ID, notification)
        }
    }

    /** 任务完成 / 需要补充信息 / 失败提醒，点击通知可回到应用。 */
    @SuppressLint("MissingPermission") // 同上：canNotify + runCatching 已覆盖权限检查
    fun showTaskResult(context: Context, title: String, text: String, success: Boolean) {
        if (!canNotify(context)) return
        val body = text.trim().ifBlank { "点按回到 NovaPilot 查看详情" }
        val notification = NotificationCompat.Builder(context, CHANNEL_IMPORTANT)
            .setSmallIcon(R.drawable.ic_stat_nova)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(contentIntent(context))
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setTimeoutAfter(if (success) 10 * 60 * 1000L else 30 * 60 * 1000L)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(ALERT_NOTIFICATION_ID, notification)
        }
    }

    fun cancelTaskAlert(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(ALERT_NOTIFICATION_ID) }
    }
}