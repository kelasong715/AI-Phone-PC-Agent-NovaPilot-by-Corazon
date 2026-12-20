package com.novapilot.agent.system

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.novapilot.agent.service.AgentForegroundService
import com.novapilot.agent.service.KeepAliveJobService

/** 后台防杀组合拳：前台服务 + JobScheduler 周期任务 + 开机恢复 + 电池优化白名单引导。 */
object KeepAliveManager {
    private const val TAG = "NovaKeepAlive"
    const val JOB_ID = 4201
    private const val PERIOD_MS = 15 * 60 * 1000L

    fun sync(context: Context, enabled: Boolean) {
        if (enabled) {
            schedule(context)
            startGuardianService(context)
        } else {
            cancel(context)
            // 若服务正在运行，它会监听设置变化并在任务结束后自行退出
        }
    }

    fun schedule(context: Context) {
        val app = context.applicationContext
        try {
            val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
            if (scheduler.getPendingJob(JOB_ID) != null) return
            val component = ComponentName(app, KeepAliveJobService::class.java)
            val job = JobInfo.Builder(JOB_ID, component)
                .setPeriodic(PERIOD_MS)
                .setPersisted(true)
                .build()
            scheduler.schedule(job)
        } catch (t: Throwable) {
            Log.w(TAG, "schedule keep-alive job failed", t)
        }
    }

    fun cancel(context: Context) {
        val app = context.applicationContext
        runCatching { app.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID) }
    }

    fun startGuardianService(context: Context): Boolean {
        val app = context.applicationContext
        return try {
            ContextCompat.startForegroundService(app, Intent(app, AgentForegroundService::class.java))
            true
        } catch (t: Throwable) {
            // Android 12+ 在后台可能限制启动前台服务；失败不崩溃，等下次用户打开应用或系统允许时再启动
            Log.w(TAG, "start guardian service failed", t)
            false
        }
    }
}