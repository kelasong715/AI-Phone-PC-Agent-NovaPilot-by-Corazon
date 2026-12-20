package com.novapilot.agent.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.novapilot.agent.data.SettingsStore
import com.novapilot.agent.system.KeepAliveManager

/** 开机或应用更新后恢复守护服务与周期任务。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != ACTION_QUICKBOOT_POWERON
        ) {
            return
        }
        val app = context.applicationContext
        try {
            if (!SettingsStore.isGuardianEnabled(app)) return
            KeepAliveManager.schedule(app)
            KeepAliveManager.startGuardianService(app)
        } catch (_: Throwable) {
            // 广播接收器内任何异常都不能导致系统弹“应用屡次停止运行”
        }
    }

    companion object {
        private const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
    }
}