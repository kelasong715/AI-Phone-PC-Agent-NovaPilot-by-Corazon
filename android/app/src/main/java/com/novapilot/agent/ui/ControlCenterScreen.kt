package com.novapilot.agent.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import com.novapilot.agent.ui.components.GradientTitle
import com.novapilot.agent.ui.components.NovaCard
import com.novapilot.agent.ui.components.NovaSwitch
import com.novapilot.agent.ui.components.OutlineButton
import com.novapilot.agent.ui.components.PulsingDot
import com.novapilot.agent.ui.components.StatusPill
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
            showSnackbar("未授予通知权限：后台守护通知不会显示，建议到系统设置中允许通知。")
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

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(top = 14.dp, bottom = 10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Column(Modifier.weight(1f)) {
                GradientTitle("操控中心", fontSize = 26)
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "把系统权限配置到位，任务执行才稳定",
                    color = NovaColors.TextSecondary,
                    fontSize = 12.5.sp
                )
            }
            IconButton(
                onClick = {
                    refreshTick++
                    showSnackbar("已刷新系统状态")
                }
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = "刷新系统状态", tint = NovaColors.TextPrimary)
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp)
        ) {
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

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatusTile(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Rounded.AccessibilityNew,
                    label = "无障碍服务",
                    status = accessibilityText,
                    color = accessibilityColor,
                    onClick = { AccessibilityUtils.openAccessibilitySettings(context) }
                )
                StatusTile(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Rounded.Bolt,
                    label = "后台守护",
                    status = if (settings.guardianEnabled) "已开启" else "未开启",
                    color = if (settings.guardianEnabled) NovaColors.Success else NovaColors.TextMuted,
                    onClick = { if (!settings.guardianEnabled) enableGuardian() }
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatusTile(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Rounded.Notifications,
                    label = "通知权限",
                    status = if (notificationsEnabled) "已允许" else "未允许",
                    color = if (notificationsEnabled) NovaColors.Success else NovaColors.Warning,
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationsEnabled) {
                            runCatching { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                        } else {
                            AccessibilityUtils.openNotificationSettings(context)
                        }
                    }
                )
                StatusTile(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Rounded.BatteryFull,
                    label = "电池优化",
                    status = if (ignoringBattery) "已忽略限制" else "受系统限制",
                    color = if (ignoringBattery) NovaColors.Success else NovaColors.Warning,
                    onClick = { AccessibilityUtils.requestIgnoreBatteryOptimization(context) }
                )
            }

            Spacer(Modifier.height(14.dp))

            // ---------- 无障碍服务 ----------
            NovaCard(contentPadding = PaddingValues(15.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionHeader(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Rounded.AccessibilityNew,
                        title = "开启无障碍服务",
                        subtitle = "星控的「眼睛和手」，读取屏幕并执行手势"
                    )
                    Spacer(Modifier.width(8.dp))
                    StatusPill(
                        text = accessibilityText,
                        color = accessibilityColor
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "星控只在你下达任务并开始执行后读取当前屏幕的控件文字与位置，用于点击、滑动和输入，不会在后台偷偷读取其它应用的内容。",
                    color = NovaColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
                Spacer(Modifier.height(10.dp))
                GuideStep(1, "点击下方按钮进入系统「无障碍」设置。不同品牌路径略有差异，一般在「已下载的服务 / 已安装的应用」中。")
                GuideStep(2, "找到「星控 Nova」并打开开关。")
                GuideStep(3, "按系统弹窗提示允许完全访问；回到本页看到「已开启」即可开始使用。")
                Spacer(Modifier.height(11.dp))
                GradientButton(
                    text = if (accessibilityConnected) "打开无障碍设置" else "去开启无障碍服务",
                    onClick = { AccessibilityUtils.openAccessibilitySettings(context) },
                    modifier = Modifier.fillMaxWidth(),
                    height = 48.dp,
                    icon = Icons.Rounded.AccessibilityNew
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlineButton(
                        text = "刷新状态",
                        onClick = {
                            refreshTick++
                            showSnackbar("已刷新系统状态")
                        },
                        modifier = Modifier.weight(1f),
                        height = 42.dp,
                        icon = Icons.Rounded.Refresh,
                        tint = NovaColors.TextSecondary
                    )
                    OutlineButton(
                        text = "打开应用详情",
                        onClick = { AccessibilityUtils.openAppDetails(context) },
                        modifier = Modifier.weight(1f),
                        height = 42.dp,
                        icon = Icons.AutoMirrored.Rounded.OpenInNew,
                        tint = NovaColors.TextSecondary
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // ---------- 后台防杀 ----------
            NovaCard(contentPadding = PaddingValues(15.dp)) {
                SectionHeader(
                    icon = Icons.Rounded.Shield,
                    title = "后台防杀与守护",
                    subtitle = "前台服务 + 周期任务 + 开机恢复"
                )
                Spacer(Modifier.height(12.dp))
                GuardianToggleRow(
                    title = "后台常驻守护",
                    description = "显示低优先级常驻通知；JobScheduler 每 15 分钟检查一次并尝试拉回服务；开机或应用更新后自动恢复守护。",
                    checked = settings.guardianEnabled,
                    onCheckedChange = { checked ->
                        if (checked) enableGuardian() else disableGuardian()
                    }
                )
                GlassDivider(Modifier.padding(vertical = 10.dp))
                GuardianToggleRow(
                    title = "任务期间保持唤醒",
                    description = "执行任务时持有 PARTIAL_WAKE_LOCK 并每 15 分钟自动续期，避免 CPU 休眠导致点击卡住；任务期间悬浮胶囊还会通过 FLAG_KEEP_SCREEN_ON 保持屏幕常亮，任务结束或暂停收起后自动释放。",
                    checked = settings.keepAwake,
                    onCheckedChange = { checked ->
                        controller.updateSettings(settings.copy(keepAwake = checked))
                    }
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlineButton(
                        text = if (notificationsEnabled) "通知权限已开启" else "允许通知",
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationsEnabled) {
                                runCatching { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                            } else {
                                AccessibilityUtils.openNotificationSettings(context)
                            }
                        },
                        modifier = Modifier.weight(1f),
                        height = 44.dp,
                        icon = Icons.Rounded.Notifications,
                        tint = if (notificationsEnabled) NovaColors.Success else NovaColors.Warning,
                        borderColor = (if (notificationsEnabled) NovaColors.Success else NovaColors.Warning).copy(alpha = 0.4f)
                    )
                    OutlineButton(
                        text = if (ignoringBattery) "电池优化已忽略" else "忽略电池优化",
                        onClick = { AccessibilityUtils.requestIgnoreBatteryOptimization(context) },
                        modifier = Modifier.weight(1f),
                        height = 44.dp,
                        icon = Icons.Rounded.BatteryFull,
                        tint = if (ignoringBattery) NovaColors.Success else NovaColors.Cyan,
                        borderColor = (if (ignoringBattery) NovaColors.Success else NovaColors.Cyan).copy(alpha = 0.4f)
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlineButton(
                    text = "打开厂商自启动 / 后台管理设置",
                    onClick = {
                        val openedVendor = AccessibilityUtils.openAutoStartSettings(context)
                        if (!openedVendor) {
                            showSnackbar("未找到厂商自启动页，已打开应用详情，请在「电池 / 省电 / 自启动」中允许后台运行。")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    height = 44.dp,
                    icon = Icons.Rounded.Autorenew,
                    tint = NovaColors.TextPrimary
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(NovaColors.Warning.copy(alpha = 0.08f))
                        .border(1.dp, NovaColors.Warning.copy(alpha = 0.22f), RoundedCornerShape(14.dp))
                        .padding(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        Icons.Rounded.Info,
                        contentDescription = null,
                        tint = NovaColors.Warning,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(15.dp)
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = "任何应用都无法 100% 绕过厂商的省电与强制清理策略：请把星控加入电池白名单、允许自启动，并在最近任务里锁定它。若进程仍被系统强行终止，正在执行的任务会中断，重新打开应用后继续发指令即可。",
                        color = Color(0xFFFFE2B5),
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // ---------- 任务执行偏好 ----------
            NovaCard(contentPadding = PaddingValues(15.dp)) {
                SectionHeader(
                    icon = Icons.Rounded.Bolt,
                    title = "任务执行偏好",
                    subtitle = "接口切换策略与任务起点设置，保存后立即生效"
                )
                Spacer(Modifier.height(12.dp))
                GuardianToggleRow(
                    title = "接口失败自动切换备用",
                    description = "默认关闭。开启后仅当当前接口返回 401/402/403/429（Key 无效、余额不足、被限流）时，自动切到下一套已配置接口继续当前任务，并在对话里提示已切换；单价差异较大的接口请谨慎开启。",
                    checked = settings.autoFailover,
                    onCheckedChange = { checked ->
                        controller.updateSettings(settings.copy(autoFailover = checked))
                    }
                )
                GlassDivider(Modifier.padding(vertical = 10.dp))
                GuardianToggleRow(
                    title = "开始前先回到桌面",
                    description = "默认开启：新任务开始前按 Home 回到桌面，避免误操作星控界面。关闭后从你当前停留的页面直接开始，适合让星控处理眼前页面；对话输入栏也有「回桌面」快捷开关。",
                    checked = settings.returnHomeBeforeTask,
                    onCheckedChange = { checked ->
                        controller.updateSettings(settings.copy(returnHomeBeforeTask = checked))
                    }
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(NovaColors.Cyan.copy(alpha = 0.07f))
                        .border(1.dp, NovaColors.Cyan.copy(alpha = 0.20f), RoundedCornerShape(14.dp))
                        .padding(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        Icons.Rounded.Info,
                        contentDescription = null,
                        tint = NovaColors.Cyan,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(15.dp)
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = "快捷切换接口：部分系统支持从顶部下拉快捷设置里添加「星控」磁贴，点一下即可切到下一套已配置接口（Android 7.0 及以上；带备注会直接显示在磁贴名称里）。对话页右上角的接口菜单仍是最完整的切换入口。",
                        color = NovaColors.TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // ---------- 悬浮胶囊预览 ----------
            NovaCard(contentPadding = PaddingValues(15.dp)) {
                SectionHeader(
                    icon = Icons.Rounded.Layers,
                    title = "悬浮胶囊预览",
                    subtitle = "任务运行时悬浮在屏幕上，可拖动、收起成球、暂停或停止"
                )
                Spacer(Modifier.height(12.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(Brush.linearGradient(listOf(Color(0xFF131C31), Color(0xFF0A1020))))
                        .border(1.dp, Color(0x665FE8FF), RoundedCornerShape(18.dp))
                        .padding(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PulsingDot(NovaColors.Cyan, 8.dp)
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "第 3/25 步 · 正在点击「搜索」",
                                color = NovaColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(5.dp))
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(Color(0x1FFFFFFF))
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth(0.62f)
                                        .height(3.dp)
                                        .background(
                                            Brush.horizontalGradient(listOf(NovaColors.Cyan, NovaColors.Violet))
                                        )
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        val pauseShape = RoundedCornerShape(10.dp)
                        Box(
                            modifier = Modifier
                                .clip(pauseShape)
                                .background(Color(0x225FE8FF))
                                .border(1.dp, Color(0x665FE8FF), pauseShape)
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Text("暂停", color = Color(0xFFCDEBFF), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(5.dp))
                        val stopShape = RoundedCornerShape(10.dp)
                        Box(
                            modifier = Modifier
                                .clip(stopShape)
                                .background(Color(0x33FF5C7A))
                                .border(1.dp, Color(0x80FF7AD9), stopShape)
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text("停止", color = Color(0xFFFFE6F2), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    val confirmShape = RoundedCornerShape(14.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(confirmShape)
                            .background(Color(0x14FF7AD9))
                            .border(1.dp, Color(0x4DFF7AD9), confirmShape)
                            .padding(10.dp)
                    ) {
                        Text(
                            text = "需要你的确认",
                            color = Color(0xFFFFD9EE),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = "遇到支付、删除、发送等敏感操作时，会展开操作摘要和「拒绝 / 允许一次」两个按钮。",
                            color = NovaColors.TextSecondary,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                }
                Spacer(Modifier.height(9.dp))
                Text(
                    text = "胶囊可按住拖动，点「— 收起」缩成圆球不挡画面（球上显示进度/暂停/确认标记）；运行中可点「暂停」并回到对话页补充指令，等待确认时展开摘要和「拒绝 / 允许一次」按钮；任务结束或等待你回复时自动隐藏。",
                    color = NovaColors.TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
            }

            Spacer(Modifier.height(14.dp))

            // ---------- 运行信息 ----------
            NovaCard(contentPadding = PaddingValues(15.dp)) {
                Text("运行信息", color = NovaColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(9.dp))
                InfoRow("当前设备", AccessibilityUtils.deviceName())
                InfoRow("应用版本", appVersion(context))
                InfoRow(
                    "当前接口",
                    "「${settings.activeProfile.displayName(settings.safeActiveSlot)}」· ${ProviderPresets.byId(settings.providerId).name} · ${settings.model.ifBlank { "未设置模型" }}"
                )
                InfoRow("悬浮胶囊权限", "随无障碍服务自动具备，无需额外授权")
                InfoRow("快捷设置磁贴", "下拉快捷设置里添加「星控」磁贴可一键切换接口（Android 7.0+）")
                InfoRow("自动切换备用", if (settings.autoFailover) "已开启（仅 401/402/403/429 时切换）" else "未开启（仅手动切换）")
                InfoRow("API Key 存储", "已保存 ${settings.apiProfiles.size} 套接口的 Key 分别用 Android Keystore 加密，仅保存在本机")
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun StatusTile(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    label: String,
    status: String,
    color: Color,
    onClick: () -> Unit
) {
    NovaCard(
        modifier = modifier,
        contentPadding = PaddingValues(12.dp),
        onClick = onClick
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(color.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(label, color = NovaColors.TextSecondary, fontSize = 11.5.sp, maxLines = 1)
        }
        Spacer(Modifier.height(8.dp))
        Text(status, color = color, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun SectionHeader(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(
                    Brush.linearGradient(
                        listOf(NovaColors.Cyan.copy(alpha = 0.20f), NovaColors.Violet.copy(alpha = 0.24f))
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = NovaColors.Cyan, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = NovaColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = NovaColors.TextMuted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun GuideStep(number: Int, text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(19.dp)
                .clip(CircleShape)
                .background(NovaColors.Cyan.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Text("$number", color = NovaColors.Cyan, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(8.dp))
        Text(text = text, color = NovaColors.TextSecondary, fontSize = 12.sp, lineHeight = 17.sp)
    }
}

@Composable
private fun GuardianToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = NovaColors.TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(3.dp))
            Text(description, color = NovaColors.TextMuted, fontSize = 11.sp, lineHeight = 15.5.sp)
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
            modifier = Modifier.width(92.dp)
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