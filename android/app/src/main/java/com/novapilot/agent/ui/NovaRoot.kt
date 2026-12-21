package com.novapilot.agent.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.novapilot.agent.app.AppController
import com.novapilot.agent.core.AssistantMode
import com.novapilot.agent.core.Conversation
import com.novapilot.agent.core.MessageStatus
import com.novapilot.agent.ui.components.GlassDivider
import com.novapilot.agent.ui.components.GradientButton
import com.novapilot.agent.ui.components.GradientTitle
import com.novapilot.agent.ui.components.NovaBackground
import com.novapilot.agent.ui.components.PulsingDot
import com.novapilot.agent.ui.components.StarLogo
import com.novapilot.agent.ui.components.StatusPill
import com.novapilot.agent.ui.theme.NovaColors
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class NovaTab(val label: String, val icon: ImageVector) {
    CHAT("星控", Icons.Rounded.AutoAwesome),
    LIVE("实时", Icons.Rounded.GraphicEq),
    ASSETS("资源库", Icons.Rounded.Folder),
    SETTINGS("设置", Icons.Rounded.Tune),
    CONTROL("操控中心", Icons.Rounded.Bolt)
}

@Composable
fun NovaRoot(controller: AppController, openLiveRequest: Int = 0) {
    val settings by controller.settings.collectAsState()
    val conversations by controller.conversations.collectAsState()
    val assets by controller.assets.collectAsState()
    val activeConversationId by controller.activeConversationId.collectAsState()
    val taskState by controller.taskState.collectAsState()
    val chatState by controller.chatState.collectAsState()
    val sendPrep by controller.sendPreparation.collectAsState()
    val liveState by controller.liveState.collectAsState()
    val busy = taskState.isActive || sendPrep != null || chatState.generating || liveState.active
    val currentMode = settings.assistantMode
    val modeConversations = remember(conversations, currentMode) {
        conversations.filter { it.mode == currentMode }
    }
    val accessibilityConnected by controller.accessibilityConnected.collectAsState()

    var tabName by rememberSaveable { mutableStateOf(NovaTab.CHAT.name) }
    val selectedTab = NovaTab.entries.firstOrNull { it.name == tabName } ?: NovaTab.CHAT
    LaunchedEffect(openLiveRequest) {
        if (openLiveRequest > 0) tabName = NovaTab.LIVE.name
    }
    var inputText by rememberSaveable { mutableStateOf("") }
    var drawerOpen by remember { mutableStateOf(false) }
    var addProfileRequest by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<Conversation?>(null) }
    var clearAllConfirm by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val showSnackbar: (String) -> Unit = { message ->
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message = message, withDismissAction = true, duration = SnackbarDuration.Short)
        }
    }

    BackHandler(enabled = selectedTab != NovaTab.CHAT) {
        tabName = NovaTab.CHAT.name
    }
    BackHandler(enabled = drawerOpen) {
        drawerOpen = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(NovaColors.BgDeep)
    ) {
        NovaBackground()
        Column(Modifier.fillMaxSize()) {
            // 三个页面常驻组合中，仅当前页参与布局：切换底部标签时保留设置草稿、滚动位置与任务状态
            Box(Modifier.weight(1f)) {
                Box(modifier = if (selectedTab == NovaTab.CHAT) Modifier.fillMaxSize() else Modifier.size(0.dp)) {
                    ChatScreen(
                        controller = controller,
                        settings = settings,
                        conversations = conversations,
                        assets = assets,
                        activeConversationId = activeConversationId,
                        taskState = taskState,
                        chatState = chatState,
                        accessibilityConnected = accessibilityConnected,
                        inputText = inputText,
                        onInputChange = { inputText = it },
                        onOpenDrawer = { drawerOpen = true },
                        onNewConversation = {
                            if (controller.newConversation()) {
                                inputText = ""
                            } else {
                                showSnackbar("当前有任务或回复正在生成，暂时不能切换会话。")
                            }
                        },
                        onGoSettings = { tabName = NovaTab.SETTINGS.name },
                        onGoAssets = { tabName = NovaTab.ASSETS.name },
                        onGoControlCenter = { tabName = NovaTab.CONTROL.name },
                        onAddProfile = {
                            if (busy) {
                                showSnackbar("当前有任务或回复正在生成，暂不能添加接口；请稍候。")
                            } else {
                                addProfileRequest = true
                                tabName = NovaTab.SETTINGS.name
                            }
                        },
                        onManageProfiles = { tabName = NovaTab.SETTINGS.name },
                        showSnackbar = showSnackbar
                    )
                }
                Box(modifier = if (selectedTab == NovaTab.LIVE) Modifier.fillMaxSize() else Modifier.size(0.dp)) {
                    LiveScreen(
                        controller = controller,
                        settings = settings,
                        state = liveState,
                        accessibilityConnected = accessibilityConnected,
                        onGoSettings = { tabName = NovaTab.SETTINGS.name },
                        onGoControlCenter = { tabName = NovaTab.CONTROL.name },
                        showSnackbar = showSnackbar
                    )
                }
                Box(modifier = if (selectedTab == NovaTab.ASSETS) Modifier.fillMaxSize() else Modifier.size(0.dp)) {
                    AssetsScreen(
                        controller = controller,
                        assets = assets,
                        taskActive = busy,
                        showSnackbar = showSnackbar
                    )
                }
                Box(modifier = if (selectedTab == NovaTab.SETTINGS) Modifier.fillMaxSize() else Modifier.size(0.dp)) {
                    SettingsScreen(
                        controller = controller,
                        settings = settings,
                        showSnackbar = showSnackbar,
                        addProfileRequest = addProfileRequest,
                        onAddProfileHandled = { addProfileRequest = false }
                    )
                }
                Box(modifier = if (selectedTab == NovaTab.CONTROL) Modifier.fillMaxSize() else Modifier.size(0.dp)) {
                    ControlCenterScreen(
                        controller = controller,
                        settings = settings,
                        showSnackbar = showSnackbar
                    )
                }
            }
            NovaBottomBar(
                selected = selectedTab,
                taskActive = busy,
                liveActive = liveState.active,
                onSelect = { tabName = it.name }
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(start = 16.dp, end = 16.dp, bottom = 88.dp)
        ) { data ->
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color(0xF216223C),
                contentColor = NovaColors.TextPrimary,
                tonalElevation = 0.dp,
                shadowElevation = 6.dp,
                border = BorderStroke(1.dp, Color(0x335FE8FF))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = data.visuals.message,
                        color = NovaColors.TextPrimary,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.weight(1f)
                    )
                    if (data.visuals.withDismissAction) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "关闭",
                            color = NovaColors.Cyan,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { data.dismiss() }
                                .padding(horizontal = 7.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = drawerOpen,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x99000000))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { drawerOpen = false }
            )
        }

        AnimatedVisibility(
            visible = drawerOpen,
            enter = slideInHorizontally(initialOffsetX = { -it }),
            exit = slideOutHorizontally(targetOffsetX = { -it }),
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(0.84f)
                .align(Alignment.CenterStart)
        ) {
            HistoryDrawer(
                conversations = modeConversations,
                mode = currentMode,
                activeId = activeConversationId,
                taskActive = busy,
                onClose = { drawerOpen = false },
                onNewConversation = {
                    if (controller.newConversation()) {
                        inputText = ""
                        drawerOpen = false
                    } else {
                        showSnackbar("当前有任务或回复正在生成，暂时不能新建会话。")
                    }
                },
                onSelect = { id ->
                    if (controller.selectConversation(id)) {
                        tabName = NovaTab.CHAT.name
                        drawerOpen = false
                    } else {
                        showSnackbar("当前有任务或回复正在生成，暂时不能切换会话。")
                    }
                },
                onDelete = { conversation -> deleteTarget = conversation },
                onClearAll = { clearAllConfirm = true }
            )
        }
    }

    deleteTarget?.let { target ->
        val isChatTarget = target.mode == AssistantMode.CHAT
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = Color(0xFF111B30),
            title = {
                Text(
                    text = if (isChatTarget) "删除这条对话？" else "删除这条工作记录？",
                    color = NovaColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
            },
            text = {
                Text(
                    text = "「${target.title.ifBlank { if (isChatTarget) "未命名对话" else "未命名任务" }}」及其中的全部" +
                        (if (isChatTarget) "消息" else "步骤记录") +
                        "将被永久删除，也会从星控的记忆中移除，无法恢复。",
                    color = NovaColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        val ok = controller.deleteConversation(target.id)
                        showSnackbar(
                            when {
                                !ok -> "当前有任务或回复正在生成，暂时不能删除。"
                                isChatTarget -> "对话已删除，并已从记忆中移除"
                                else -> "工作记录已删除，并已从记忆中移除"
                            }
                        )
                    }
                }) {
                    Text("删除", color = NovaColors.Danger, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text("取消", color = NovaColors.TextSecondary)
                }
            }
        )
    }

    if (clearAllConfirm) {
        val clearIsChat = currentMode == AssistantMode.CHAT
        AlertDialog(
            onDismissRequest = { clearAllConfirm = false },
            containerColor = Color(0xFF111B30),
            title = {
                Text(
                    text = if (clearIsChat) "清空全部聊天对话？" else "清空全部工作记录？",
                    color = NovaColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
            },
            text = {
                Text(
                    text = if (clearIsChat) {
                        "所有聊天对话与观察报告都会被删除，也会从记忆中移除；工作记录会保留，无法恢复。"
                    } else {
                        "所有工作记录与其中的步骤都会被删除，也会从记忆中移除；聊天对话会保留，无法恢复。"
                    },
                    color = NovaColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    clearAllConfirm = false
                    scope.launch {
                        val ok = controller.clearConversations()
                        if (ok) {
                            inputText = ""
                            drawerOpen = false
                            showSnackbar(if (clearIsChat) "已清空全部聊天对话" else "已清空全部工作记录")
                        } else {
                            showSnackbar("当前有任务或回复正在生成，暂时不能清空。")
                        }
                    }
                }) {
                    Text("清空", color = NovaColors.Danger, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { clearAllConfirm = false }) {
                    Text("取消", color = NovaColors.TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun NovaBottomBar(
    selected: NovaTab,
    taskActive: Boolean,
    liveActive: Boolean,
    onSelect: (NovaTab) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xED0A1020))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(
                    Brush.horizontalGradient(
                        listOf(Color.Transparent, Color(0x444EABFF), Color.Transparent)
                    )
                )
                .align(Alignment.TopCenter)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            NovaTab.entries.forEach { item ->
                val isSelected = item == selected
                val shape = RoundedCornerShape(16.dp)
                val background: Brush = if (isSelected) {
                    Brush.horizontalGradient(
                        listOf(NovaColors.Cyan.copy(alpha = 0.18f), NovaColors.Violet.copy(alpha = 0.18f))
                    )
                } else {
                    SolidColor(Color.Transparent)
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .clip(shape)
                        .background(background)
                        .border(
                            1.dp,
                            if (isSelected) NovaColors.Cyan.copy(alpha = 0.42f) else Color.Transparent,
                            shape
                        )
                        .clickable(role = Role.Tab) { onSelect(item) }
                        .padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = item.label,
                            tint = if (isSelected) NovaColors.Cyan else NovaColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.height(2.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = item.label,
                                color = if (isSelected) NovaColors.TextPrimary else NovaColors.TextSecondary,
                                fontSize = 10.5.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1
                            )
                            if ((item == NovaTab.CHAT && taskActive && !liveActive) ||
                                (item == NovaTab.LIVE && liveActive)
                            ) {
                                Spacer(Modifier.width(3.dp))
                                PulsingDot(if (item == NovaTab.LIVE) NovaColors.Violet else NovaColors.Cyan, 4.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryDrawer(
    conversations: List<Conversation>,
    mode: AssistantMode,
    activeId: String?,
    taskActive: Boolean,
    onClose: () -> Unit,
    onNewConversation: () -> Unit,
    onSelect: (String) -> Unit,
    onDelete: (Conversation) -> Unit,
    onClearAll: () -> Unit
) {
    val isChat = mode == AssistantMode.CHAT
    val shape = RoundedCornerShape(topEnd = 26.dp, bottomEnd = 26.dp)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(shape)
            .background(Brush.verticalGradient(listOf(Color(0xFF0C1426), Color(0xFF080D1A))))
            .border(1.dp, Color(0x22FFFFFF), shape)
            .padding(horizontal = 14.dp, vertical = 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StarLogo(28.dp)
            Spacer(Modifier.width(9.dp))
            GradientTitle("NovaPilot", fontSize = 19)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "关闭历史记录", tint = NovaColors.TextSecondary)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background((if (isChat) NovaColors.Cyan else NovaColors.Violet).copy(alpha = 0.12f))
                .border(
                    1.dp,
                    (if (isChat) NovaColors.Cyan else NovaColors.Violet).copy(alpha = 0.32f),
                    RoundedCornerShape(999.dp)
                )
                .padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isChat) Icons.Rounded.ChatBubble else Icons.Rounded.Bolt,
                contentDescription = null,
                tint = if (isChat) NovaColors.Cyan else NovaColors.Violet,
                modifier = Modifier.size(12.dp)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = if (isChat) "对话模式 · 只聊天与总结" else "工作模式 · 操控手机并记录过程",
                color = if (isChat) NovaColors.Cyan else Color(0xFFC9C2FF),
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(Modifier.height(10.dp))
        GradientButton(
            text = if (isChat) "新建对话" else "新建工作任务",
            onClick = onNewConversation,
            enabled = !taskActive,
            modifier = Modifier.fillMaxWidth(),
            height = 46.dp,
            icon = Icons.Rounded.Add
        )
        if (taskActive) {
            Spacer(Modifier.height(7.dp))
            Text(
                text = "任务执行、回复生成或消息准备中，暂不能切换、新建或删除记录",
                color = NovaColors.Warning,
                fontSize = 10.5.sp
            )
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (isChat) "对话历史" else "工作记录",
                color = NovaColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            StatusPill("${conversations.size}", NovaColors.TextSecondary, showDot = false)
        }
        Spacer(Modifier.height(8.dp))

        if (conversations.isEmpty()) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    if (isChat) Icons.Rounded.AutoAwesome else Icons.Rounded.ChatBubble,
                    contentDescription = null,
                    tint = NovaColors.TextMuted.copy(alpha = 0.7f),
                    modifier = Modifier.size(32.dp)
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (isChat) "还没有聊天对话" else "还没有工作记录",
                    color = NovaColors.TextSecondary,
                    fontSize = 12.5.sp
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (isChat) "在对话模式聊几句，或生成一份个人观察报告" else "切到工作模式，下发第一条手机操控任务",
                    color = NovaColors.TextMuted,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(modifier = Modifier.weight(1f)) {
                items(conversations, key = { it.id }) { conversation ->
                    val selected = conversation.id == activeId
                    val itemShape = RoundedCornerShape(14.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                            .clip(itemShape)
                            .background(if (selected) NovaColors.Cyan.copy(alpha = 0.10f) else Color(0x0FFFFFFF))
                            .border(
                                1.dp,
                                if (selected) NovaColors.Cyan.copy(alpha = 0.40f) else Color(0x14FFFFFF),
                                itemShape
                            )
                            .clickable(enabled = !taskActive) { onSelect(conversation.id) }
                            .padding(start = 12.dp, top = 9.dp, bottom = 9.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = conversation.title.ifBlank { if (isChat) "未命名对话" else "未命名任务" },
                                    color = NovaColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                val lastStatus = conversation.messages.lastOrNull()?.status
                                when {
                                    lastStatus == MessageStatus.RUNNING -> {
                                        Spacer(Modifier.width(6.dp))
                                        StatusPill("运行中", NovaColors.Cyan, showDot = false)
                                    }
                                    conversation.mode == AssistantMode.CHAT && conversation.linkedWorkConversationId != null -> {
                                        Spacer(Modifier.width(6.dp))
                                        StatusPill("工作复盘", NovaColors.Violet, showDot = false)
                                    }
                                    conversation.mode == AssistantMode.CHAT && conversation.title.startsWith("个人观察报告") -> {
                                        Spacer(Modifier.width(6.dp))
                                        StatusPill("报告", NovaColors.Cyan, showDot = false)
                                    }
                                }
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = "${conversation.messages.size} 条消息 · ${relativeTime(conversation.updatedAt)}",
                                color = NovaColors.TextMuted,
                                fontSize = 10.5.sp,
                                maxLines = 1
                            )
                        }
                        IconButton(
                            onClick = { onDelete(conversation) },
                            enabled = !taskActive,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = if (isChat) "删除对话" else "删除工作记录",
                                tint = if (taskActive) NovaColors.TextMuted.copy(alpha = 0.3f) else NovaColors.TextMuted,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
            }
        }

        GlassDivider()
        Spacer(Modifier.height(6.dp))
        val canClear = !taskActive && conversations.isNotEmpty()
        Text(
            text = if (isChat) "清空全部对话" else "清空全部工作记录",
            color = if (canClear) NovaColors.Danger.copy(alpha = 0.85f) else NovaColors.TextMuted.copy(alpha = 0.4f),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(enabled = canClear) { onClearAll() }
                .padding(vertical = 8.dp)
        )
    }
}

private fun relativeTime(timestamp: Long): String {
    val diff = System.currentTimeMillis() - timestamp
    return when {
        diff < 60_000L -> "刚刚"
        diff < 3_600_000L -> "${diff / 60_000L} 分钟前"
        diff < 86_400_000L -> "${diff / 3_600_000L} 小时前"
        else -> SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(timestamp))
    }
}