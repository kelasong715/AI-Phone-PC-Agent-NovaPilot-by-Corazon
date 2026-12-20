package com.novapilot.agent.app

import android.content.Context
import com.novapilot.agent.data.AssetStore
import com.novapilot.agent.data.ChatStore
import com.novapilot.agent.data.SettingsStore
import com.novapilot.agent.data.UsageStore

/** 全局依赖容器（Application / Activity / Service 共用同一份实例）。 */
object AppGraph {
    @Volatile
    private var controllerRef: AppController? = null

    fun ensureInit(context: Context): AppController {
        controllerRef?.let { return it }
        synchronized(this) {
            controllerRef?.let { return it }
            val app = context.applicationContext
            val settingsStore = SettingsStore(app)
            val chatStore = ChatStore.create(app)
            val assetStore = AssetStore.create(app)
            val usageStore = UsageStore.create(app)
            val controller = AppController(app, settingsStore, chatStore, assetStore, usageStore = usageStore)
            controllerRef = controller
            return controller
        }
    }

    fun controllerOrNull(): AppController? = controllerRef

    val controller: AppController
        get() = controllerRef ?: error("AppGraph 尚未初始化")
}