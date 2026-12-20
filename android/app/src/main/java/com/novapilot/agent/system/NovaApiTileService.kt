package com.novapilot.agent.system

import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.novapilot.agent.R
import com.novapilot.agent.app.AppGraph

/**
 * 快捷设置磁贴：不用回到星控 Nova，下拉通知栏点一下即可在已配置的多套接口之间切换。
 * 磁贴标题实时显示当前接口的自定义备注或「接口 N」。
 */
class NovaApiTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val controller = runCatching { AppGraph.ensureInit(applicationContext) }.getOrNull()
        if (controller == null) {
            refreshTile()
            return
        }
        val currentSettings = controller.settings.value
        if (currentSettings.apiProfiles.size <= 1) {
            Toast.makeText(this, "仅配置了一套接口，请先在「设置」里添加备用接口", Toast.LENGTH_SHORT).show()
            refreshTile()
            return
        }
        val switched = controller.switchApiSlot()
        if (switched == null) {
            val busy = controller.taskState.value.isActive
            Toast.makeText(
                this,
                if (busy) "任务执行中，暂时不能切换接口" else "暂无可切换的接口",
                Toast.LENGTH_SHORT
            ).show()
        } else {
            val slot = switched.safeActiveSlot
            Toast.makeText(
                this,
                "已切换到「${switched.profile(slot).displayName(slot)}」",
                Toast.LENGTH_SHORT
            ).show()
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val controller = runCatching { AppGraph.ensureInit(applicationContext) }.getOrNull()
        if (controller == null) {
            tile.label = "星控 Nova"
            tile.state = Tile.STATE_UNAVAILABLE
            tile.updateTile()
            return
        }
        val settings = controller.settings.value
        val slot = settings.safeActiveSlot
        val active = settings.profile(slot)
        val name = active.remark.ifBlank { "接口 ${slot + 1}" }.take(12)
        tile.label = "星控: $name"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val canSwitch = settings.apiProfiles.size > 1
            tile.subtitle = when {
                controller.taskState.value.isActive -> "任务中，暂不可切换"
                canSwitch -> "点按切换到下一套接口"
                else -> "仅配置了一套接口"
            }
        }
        tile.state = if (settings.apiProfiles.size > 1) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.icon = Icon.createWithResource(this, R.drawable.ic_stat_nova)
        tile.updateTile()
    }
}