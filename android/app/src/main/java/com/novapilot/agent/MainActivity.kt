package com.novapilot.agent

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.novapilot.agent.app.AppGraph
import com.novapilot.agent.ui.NovaRoot
import com.novapilot.agent.ui.theme.NovaTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val controller = AppGraph.ensureInit(applicationContext)
        // 如果用户开启了后台守护，冷启动时确保前台守护服务在运行
        controller.ensureGuardianRunning()
        setContent {
            NovaTheme {
                NovaRoot(controller)
            }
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
}