package com.novapilot.agent

import android.app.Application
import com.novapilot.agent.system.NotificationHelper

class NovaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        NotificationHelper.ensureChannels(this)
    }
}