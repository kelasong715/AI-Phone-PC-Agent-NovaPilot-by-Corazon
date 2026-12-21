package com.novapilot.agent.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.novapilot.agent.app.AppController
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.ProviderPresets
import com.novapilot.agent.system.AccessibilityUtils
import com.novapilot.agent.ui.components.GlassDivider
import com.novapilot.agent.ui.components.GradientButton
import com.novapilot.agent.ui.components.NovaCard
import com.novapilot.agent.ui.components.NovaSwitch
import com.novapilot.agent.ui.components.OutlineButton
import com.novapilot.agent.ui.theme.NovaColors

@Composable
fun ControlCenterScreen(
    controller: AppController,
    settings: AppSettings,
    showSnackbar: (String) -> Unit
) {
    val context = LocalContext.current
    val accessibilityConnected by controller.accessibilityConnected.collectAsState()

    var refreshTick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val serviceEnabled = remember(refreshTick) { AccessibilityUtils.isServiceEnabled(context) }
    val notificationsEnabled = remember(refreshTick) { AccessibilityUtils.areNotificationsEnabled(context) }
    val ignoringBattery = remember(refreshTick) { AccessibilityUtils.isIgnoringBatteryOptimizations(context) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshTick++
        if (!granted) {
            showSnackbar("未授予通知权限：后台守护通知不会显示。")
        }
    }

    fun enableGuardian() {
        controller.updateSettings(settings.copy(guardianEnabled = true))
        refreshTick++
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationsEnabled) {
            runCatching { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }

    fun disableGuardian() {
        controller.updateSettings(settings.copy(guardianEnabled = false))
        refreshTick++
    }

    fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationsEnabled) {
            runCatching { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        } else {
            AccessibilityUtils.openNotificationSettings(context)
        }
    }

    val accessibilityText = when {
        accessibilityConnected -> "已开启"
        serviceEnabled -> "连接中…"
        else -> "未开启"
    }
    val accessibilityColor = when {
        accessibilityConnected -> NovaColors.Success
        serviceEnabled -> NovaColors.Warning
        else -> NovaColors.Danger
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "操控中心",
                color = NovaColors.TextPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = {
                    refreshTick++
                    showSnackbar("已刷新系统状态")
                }
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = "刷新系统状态", tint = NovaColors.TextSecondary)
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp)
        ) {
            NovaCard(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp)) {
                StatusRow(
                    icon = Icons.Rounded.AccessibilityNew,
                    label = "无障碍服务",
                    status = accessibilityText,
                    color = accessibilityColor,
                    onClick = { AccessibilityUtils.openAccessibilitySettings(context) }
                )
                GlassDivider()
                StatusRow(
                    icon = Icons.Rounded.Bolt,
                    label = "后台守护",
                    status = if (settings.guardianEnabled) "已开启" else "未开启",
                    color = if (settings.guardianEnabled) NovaColors.Success else NovaColors.TextMuted,
                    onClick = { if (!settings.guardianEnabled) enableGuardian() }
                )
                GlassDivider()
                StatusRow(
                    icon = Icons.Rounded.Notifications,
                    label = "通知权限",
                    status = if (notificationsEnabled) "已允许" else "未允许",
                    color = if (notificationsEnabled) NovaColors.Success else NovaColors.Warning,
                    onClick = { requestNotificationPermission() }
                )
                GlassDivider()
                StatusRow(
                    icon = Icons.Rounded.BatteryFull,
                    label = "电池优化",
                    status = if (ignoringBattery) "已忽略限制" else "受系统限制",
                    color = if (ignoringBattery) NovaColors.Success else NovaColors.Warning,
                    onClick = { AccessibilityUtils.requestIgnoreBatteryOptimization(context) }
                )
            }

            Spacer(Modifier.height(12.dp))

            NovaCard(contentPadding = PaddingValues(12.dp)) {
                GroupLabel("权限与快捷入口")
                Spacer(Modifier.height(8.dp))
                GradientButton(
                    text = if (accessibilityConnected) "打开无障碍设置" else "开启无障碍服务",
                    onClick = { AccessibilityUtils.openAccessibilitySettings(context) },
                    modifier = Modifier.fillMaxWidth(),
                    height = 42.dp,
                    icon = Icons.Rounded.AccessibilityNew
                )
                Spacer(Modifier.height(7.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlineButton(
                        text = if (notificationsEnabled) "通知已开启" else "允许通知",
                        onClick = { requestNotificationPermission() },
                        modifier = Modifier.weight(1f),
                        height = 38.dp,
                        icon = Icons.Rounded.Notifications,
                        tint = if (notificationsEnabled) NovaColors.Success else NovaColors.Warning,
                        borderColor = if (notificationsEnabled) Color(0x335FE8FF) else Color(0x33FFC56B)
                    )
                    OutlineButton(
                        text = if (ignoringBattery) "电池已放行" else "忽略电池优化",
                        onClick = { AccessibilityUtils.requestIgnoreBatteryOptimization(context) },
                        modifier = Modifier.weight(1f),
                        height = 38.dp,
                        icon = Icons.Rounded.BatteryFull,
                        tint = if (ignoringBattery) NovaColors.Success else NovaColors.Cyan
                    )
                }
                Spacer(Modifier.height(7.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlineButton(
                        text = "自启动设置",
                        onClick = {
                            val openedVendor = AccessibilityUtils.openAutoStartSettings(context)
                            if (!openedVendor) {
                                showSnackbar("未找到厂商自启动页，已打开应用详情。")
                            }
                        },
                        modifier = Modifier.weight(1f),
                        height = 38.dp,
                        icon = Icons.Rounded.Autorenew,
                        tint = NovaColors.TextSecondary
                    )
                    OutlineButton(
                        text = "应用详情",
                        onClick = { AccessibilityUtils.openAppDetails(context) },
                        modifier = Modifier.weight(1f),
                        height = 38.dp,
                        icon = Icons.AutoMirrored.Rounded.OpenInNew,
                        tint = NovaColors.TextSecondary
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            NovaCard(contentPadding = PaddingValues(12.dp)) {
                GroupLabel("后台守护")
                Spacer(Modifier.height(2.dp))
                GuardianToggleRow(
                    title = "后台常驻守护",
                    description = "前台服务 + 定时自检 + 开机恢复",
                    checked = settings.guardianEnabled,
                    onCheckedChange = { checked ->
                        if (checked) enableGuardian() else disableGuardian()
                    }
                )
                GlassDivider(Modifier.padding(vertical = 4.dp))
                GuardianToggleRow(
                    title = "任务期间保持唤醒",
                    description = "保持 CPU 与屏幕常亮",
                    checked = settings.keepAwake,
                    onCheckedChange = { checked ->
                        controller.updateSettings(settings.copy(keepAwake = checked))
                    }
                )
            }

            Spacer(Modifier.height(12.dp))

            NovaCard(contentPadding = PaddingValues(12.dp)) {
                GroupLabel("任务偏好")
                Spacer(Modifier.height(2.dp))
                GuardianToggleRow(
                    title = "接口失败自动切换备用",
                    description = "仅 401/402/403/429 时切换",
                    checked = settings.autoFailover,
                    onCheckedChange = { checked ->
                        controller.updateSettings(settings.copy(autoFailover = checked))
                    }
                )
                GlassDivider(Modifier.padding(vertical = 4.dp))
                GuardianToggleRow(
                    title = "开始前先回到桌面",
                    description = "新任务前按 Home 回桌面",
                    checked = settings.returnHomeBeforeTask,
                    onCheckedChange = { checked ->
                        controller.updateSettings(settings.copy(returnHomeBeforeTask = checked))
                    }
                )
            }

            Spacer(Modifier.height(12.dp))

            NovaCard(contentPadding = PaddingValues(12.dp)) {
                GroupLabel("设备信息")
                Spacer(Modifier.height(4.dp))
                InfoRow("当前设备", AccessibilityUtils.deviceName())
                InfoRow("应用版本", appVersion(context))
                InfoRow(
                    "当前接口",
                    "「${settings.activeProfile.displayName(settings.safeActiveSlot)}」· ${ProviderPresets.byId(settings.providerId).name} · ${settings.model.ifBlank { "未设置模型" }}"
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun StatusRow(
    icon: ImageVector,
    label: String,
    status: String,
    color: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(9.dp))
        Text(
            text = label,
            color = NovaColors.TextPrimary,
            fontSize = 12.5.sp,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = status,
            color = color,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun GroupLabel(text: String) {
    Text(
        text = text,
        color = NovaColors.TextMuted,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold
    )
}

@Composable
private fun GuardianToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = NovaColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(1.dp))
            Text(description, color = NovaColors.TextMuted, fontSize = 10.5.sp, lineHeight = 14.sp)
        }
        Spacer(Modifier.width(8.dp))
        NovaSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = NovaColors.TextMuted,
            fontSize = 11.5.sp,
            modifier = Modifier.width(78.dp)
        )
        Text(
            text = value,
            color = NovaColors.TextSecondary,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            modifier = Modifier.weight(1f)
        )
    }
}

private fun appVersion(context: android.content.Context): String {
    return try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.versionName ?: "1.0.0"
    } catch (_: Throwable) {
        "1.0.0"
    }
}