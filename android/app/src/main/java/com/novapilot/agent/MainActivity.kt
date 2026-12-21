package com.novapilot.agent

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.novapilot.agent.app.AppGraph
import com.novapilot.agent.ui.NovaRoot
import com.novapilot.agent.ui.theme.NovaTheme

class MainActivity : ComponentActivity() {
    private var openLiveRequest by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val controller = AppGraph.ensureInit(applicationContext)
        // 如果用户开启了后台守护，冷启动时确保前台守护服务在运行
        controller.ensureGuardianRunning()
        consumeOpenLiveIntent(intent)
        setContent {
            NovaTheme {
                NovaRoot(controller, openLiveRequest = openLiveRequest)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeOpenLiveIntent(intent)
    }

    private fun consumeOpenLiveIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_LIVE, false) == true) {
            openLiveRequest += 1
            intent.removeExtra(EXTRA_OPEN_LIVE)
        }
    }

    override fun onStart() {
        super.onStart()
        AppGraph.controllerOrNull()?.setUiVisible(true)
    }

    override fun onStop() {
        AppGraph.controllerOrNull()?.setUiVisible(false)
        super.onStop()
    }

    companion object {
        const val EXTRA_OPEN_LIVE = "com.novapilot.agent.extra.OPEN_LIVE"
    }
}