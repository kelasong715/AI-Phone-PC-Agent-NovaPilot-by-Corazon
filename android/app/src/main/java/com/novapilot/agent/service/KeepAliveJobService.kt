package com.novapilot.agent.service

import android.app.job.JobParameters
import android.app.job.JobService
import com.novapilot.agent.data.SettingsStore
import com.novapilot.agent.system.KeepAliveManager

/** JobScheduler 每 15 分钟检查一次：守护开启时尝试把前台服务拉起来。 */
class KeepAliveJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        val context = applicationContext
        runCatching {
            if (SettingsStore.isGuardianEnabled(context)) {
                KeepAliveManager.startGuardianService(context)
            }
        }
        // 守护拉起是瞬时操作，返回 false 让系统直接结束本次周期任务，不占用唤醒窗口
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}