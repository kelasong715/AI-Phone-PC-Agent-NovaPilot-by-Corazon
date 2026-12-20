package com.novapilot.agent.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.novapilot.agent.app.AppController
import com.novapilot.agent.app.BlockKind
import com.novapilot.agent.app.StartResult
import com.novapilot.agent.core.AgentStep
import com.novapilot.agent.core.ApiProfile
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.AssetItem
import com.novapilot.agent.core.AssetKind
import com.novapilot.agent.core.AssistantMode
import com.novapilot.agent.core.AttachmentRef
import com.novapilot.agent.core.ChatMessage
import com.novapilot.agent.core.ChatUiState
import com.novapilot.agent.core.Conversation
import com.novapilot.agent.core.ImageSupport
import com.novapilot.agent.core.MemoryDigestBuilder
import com.novapilot.agent.core.MemoryStats
import com.novapilot.agent.core.MessageRole
import com.novapilot.agent.core.MessageStatus
import com.novapilot.agent.core.PendingConfirmation
import com.novapilot.agent.core.ProviderPresets
import com.novapilot.agent.core.TaskPhase
import com.novapilot.agent.core.TaskUiState
import com.novapilot.agent.core.TaskUsage
import com.novapilot.agent.core.UrlNormalizer
import com.novapilot.agent.data.ImageImportResult
import com.novapilot.agent.data.rememberThumbnailBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.novapilot.agent.ui.components.GradientButton
import com.novapilot.agent.ui.components.GradientTitle
import com.novapilot.agent.ui.components.MarkdownLite
import com.novapilot.agent.ui.components.NovaCard
import com.novapilot.agent.ui.components.OutlineButton
import com.novapilot.agent.ui.components.PulsingDot
import com.novapilot.agent.ui.components.StarLogo
import com.novapilot.agent.ui.components.StatusPill
import com.novapilot.agent.ui.theme.NovaColors
import com.novapilot.agent.ui.theme.NovaGradients

@Composable
fun ChatScreen(
    controller: AppController,
    settings: AppSettings,
    conversations: List<Conversation>,
    assets: List<AssetItem>,
    activeConversationId: String?,
    taskState: TaskUiState,
    chatState: ChatUiState,
    accessibilityConnected: Boolean,
    inputText: String,
    onInputChange: (String) -> Unit,
    onOpenDrawer: () -> Unit,
    onNewConversation: () -> Unit,
    onGoSettings: () -> Unit,
    onGoAssets: () -> Unit,
    onGoControlCenter: () -> Unit,
    onAddProfile: () -> Unit,
    onManageProfiles: () -> Unit,
    showSnackbar: (String) -> Unit
) {
    val mode = settings.assistantMode
    val conversation = conversations.firstOrNull { it.id == activeConversationId && it.mode == mode }
    val messages = conversation?.messages.orEmpty()
    val workActive = mode == AssistantMode.WORK && taskState.isActive
    val paused = mode == AssistantMode.WORK && taskState.phase == TaskPhase.PAUSED
    val chatGenerating = mode == AssistantMode.CHAT && chatState.generating
    val busyInMode = workActive || chatGenerating
    val activeProfile = settings.apiProfiles.getOrNull(settings.safeActiveSlot) ?: settings.activeProfile
    val memoryStats = remember(conversations) { MemoryDigestBuilder.computeStats(conversations) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val pendingImages = remember { mutableStateListOf<AttachmentRef>() }
    var assetMenuExpanded by remember { mutableStateOf(false) }
    var assetQuery by remember { mutableStateOf("") }
    var autoAtTrigger by remember { mutableStateOf(false) }
    var importingImages by remember { mutableStateOf(false) }
    var submitRequested by remember { mutableStateOf(false) }
    var sendInFlight by remember { mutableStateOf(false) }
    var lastMode by remember { mutableStateOf(mode) }
    val latestMode by rememberUpdatedState(mode)
    val latestSending by rememberUpdatedState(sendInFlight)
    val sendPrep by controller.sendPreparation.collectAsState()
    val preparing = submitRequested || sendPrep != null
    val prepLabel = sendPrep?.message ?: if (submitRequested) "正在准备消息…" else null

    fun clearPendingImages() {
        pendingImages.forEach { controller.discardPendingAttachment(it) }
        pendingImages.clear()
    }

    LaunchedEffect(conversation?.id) {
        if (messages.isNotEmpty()) {
            runCatching { listState.scrollToItem(messages.lastIndex) }
        }
    }
    LaunchedEffect(activeConversationId) {
        // 切换或新建对话时，丢弃尚未发送的待发图片；正在发送的图片已归入会话，不能误删
        if (!latestSending && pendingImages.isNotEmpty()) clearPendingImages()
    }
    LaunchedEffect(mode) {
        // 对话模式和工作模式的草稿互不混用，切模式时清空未发送文字与图片
        if (lastMode != mode) {
            if (pendingImages.isNotEmpty()) clearPendingImages()
            onInputChange("")
            assetMenuExpanded = false
            assetQuery = ""
            autoAtTrigger = false
            lastMode = mode
        }
    }
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(messages.lastIndex) }
        }
    }
    LaunchedEffect(taskState.phase, taskState.currentStep, taskState.pendingConfirmation?.id) {
        if (mode == AssistantMode.WORK && taskState.isActive && messages.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(messages.lastIndex) }
        }
    }
    LaunchedEffect(chatState.generating, chatState.activeMessageId) {
        if (mode == AssistantMode.CHAT && messages.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(messages.lastIndex) }
        }
    }

    val pickImagesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(ImageSupport.MAX_IMAGES_PER_MESSAGE)
    ) { uris ->
        if (preparing || busyInMode) return@rememberLauncherForActivityResult
        if (uris.isNotEmpty()) {
            val remaining = ImageSupport.MAX_IMAGES_PER_MESSAGE - pendingImages.size
            if (remaining <= 0) {
                showSnackbar("每条消息最多附带 ${ImageSupport.MAX_IMAGES_PER_MESSAGE} 张图片，请先移除部分图片。")
            } else {
                val accepted = uris.take(remaining)
                val truncated = uris.size > accepted.size
                val importMode = mode
                scope.launch {
                    importingImages = true
                    var firstError: String? = null
                    try {
                        val results = withContext(Dispatchers.IO) {
                            accepted.map { uri -> controller.importPendingImage(uri) }
                        }
                        if (latestMode != importMode) {
                            // 读取图片期间用户切了模式：丢弃本次导入，避免把上一模式的图片带到另一模式
                            results.forEach { result ->
                                if (result is ImageImportResult.Success) {
                                    controller.discardPendingAttachment(result.attachment)
                                }
                            }
                            return@launch
                        }
                        results.forEach { result ->
                            when (result) {
                                is ImageImportResult.Success -> pendingImages.add(result.attachment)
                                is ImageImportResult.Error -> if (firstError == null) firstError = result.message
                            }
                        }
                    } finally {
                        importingImages = false
                    }
                    firstError?.let { showSnackbar(it) }
                    if (truncated) {
                        showSnackbar("每条消息最多附带 ${ImageSupport.MAX_IMAGES_PER_MESSAGE} 张图片，已保留前 ${accepted.size} 张。")
                    }
                }
            }
        }
    }

    fun handleInputChange(newText: String) {
        onInputChange(newText)
        val match = Regex("(?:^|\\s)@([^\\s@]{0,30})$").find(newText)
        if (match != null && !busyInMode && !preparing) {
            assetQuery = match.groupValues[1]
            assetMenuExpanded = true
            autoAtTrigger = true
        } else if (autoAtTrigger || preparing) {
            assetMenuExpanded = false
            autoAtTrigger = false
            assetQuery = ""
        }
    }

    fun insertAssetReference(asset: AssetItem) {
        val newText = if (autoAtTrigger) {
            inputText.replace(Regex("@[^\\s@]*$"), "@${asset.name} ")
        } else {
            val sep = if (inputText.isEmpty() || inputText.last().isWhitespace()) "" else " "
            inputText + sep + "@${asset.name} "
        }
        onInputChange(newText)
        assetMenuExpanded = false
        autoAtTrigger = false
        assetQuery = ""
    }

    fun handleBlocked(result: StartResult.Blocked) {
        showSnackbar(result.message)
        when (result.kind) {
            BlockKind.ACCESSIBILITY_OFF -> onGoControlCenter()
            BlockKind.NOT_CONFIGURED, BlockKind.INVALID_URL -> onGoSettings()
            BlockKind.VISION_OFF, BlockKind.IMAGE_ERROR, BlockKind.MODE_MISMATCH, BlockKind.EMPTY_MEMORY -> Unit
        }
    }

    fun submit() {
        if (preparing) return
        if (mode == AssistantMode.WORK && paused) {
            // 暂停状态下发送按钮是「继续」：输入框里有文字就作为补充指令带入下一轮
            val instruction = inputText.trim().takeIf { it.isNotEmpty() }
            if (controller.resumeCurrentTask(instruction)) {
                onInputChange("")
                showSnackbar(if (instruction != null) "已继续任务，并带入补充指令" else "已继续任务")
            }
            return
        }
        if (importingImages) {
            showSnackbar("图片还在读取中，请稍候再发送。")
            return
        }
        if (busyInMode) return
        submitRequested = true
        sendInFlight = true
        val targetMode = mode
        scope.launch {
            try {
                val result = if (targetMode == AssistantMode.CHAT) {
                    controller.sendChatMessage(inputText, pendingImages.toList())
                } else {
                    controller.sendMessage(inputText, pendingImages.toList())
                }
                when (result) {
                    StartResult.Started -> {
                        // 图片已随消息写入会话附件，这里只清空待发列表，不删除附件文件
                        pendingImages.clear()
                        onInputChange("")
                        assetMenuExpanded = false
                        assetQuery = ""
                        autoAtTrigger = false
                    }
                    StartResult.Empty -> Unit
                    StartResult.Busy -> showSnackbar("当前有任务或回复正在生成，请稍候。")
                    is StartResult.Blocked -> handleBlocked(result)
                }
            } finally {
                submitRequested = false
                sendInFlight = false
            }
        }
    }

    fun startUserReport() {
        if (preparing || busyInMode) {
            showSnackbar("当前有任务或回复正在生成，请稍候。")
            return
        }
        when (val result = controller.generateUserReport()) {
            StartResult.Started -> Unit
            StartResult.Empty, StartResult.Busy -> showSnackbar("当前有任务或回复正在生成，请稍候。")
            is StartResult.Blocked -> handleBlocked(result)
        }
    }

    fun selectMode(target: AssistantMode) {
        if (target == mode) return
        if (!controller.switchAssistantMode(target)) {
            showSnackbar("当前有任务或回复正在生成，完成或停止后再切换模式。")
        }
    }

    Column(Modifier.fillMaxSize()) {
        ChatTopBar(
            title = conversation?.title?.takeIf { it.isNotBlank() },
            mode = mode,
            profiles = settings.apiProfiles,
            activeSlot = settings.safeActiveSlot,
            taskActive = taskState.isActive || chatState.generating || preparing,
            onOpenDrawer = onOpenDrawer,
            onNewConversation = {
                if (!busyInMode && !preparing) {
                    if (pendingImages.isNotEmpty()) clearPendingImages()
                    onInputChange("")
                }
                onNewConversation()
            },
            onTaskBlocked = {
                showSnackbar("任务或回复生成中，暂不能切换或管理接口；请稍候。")
            },
            onSelectSlot = { slot ->
                val switched = controller.switchApiSlot(slot)
                if (switched == null) {
                    showSnackbar("任务或回复生成中，暂不能切换接口；请稍候。")
                } else {
                    val profile = switched.activeProfile
                    val label = profile.displayName(switched.safeActiveSlot)
                    showSnackbar(
                        if (profile.isConfigured) {
                            "已切换到「$label」：${profile.model}"
                        } else {
                            "已切换到「$label」，请到「设置」补全这组接口的地址、Key 和模型"
                        }
                    )
                }
            },
            onAddProfile = onAddProfile,
            onManageProfiles = onManageProfiles
        )
        ModeSwitchBar(
            mode = mode,
            workActive = mode == AssistantMode.WORK && taskState.isActive,
            chatGenerating = mode == AssistantMode.CHAT && chatState.generating,
            onSelect = ::selectMode
        )
        Box(Modifier.weight(1f)) {
            if (mode == AssistantMode.WORK) {
                if (conversation == null || messages.isEmpty()) {
                    WelcomeContent(
                        settings = settings,
                        accessibilityConnected = accessibilityConnected,
                        onFillSuggestion = { handleInputChange(it) },
                        onGoSettings = onGoSettings,
                        onGoControlCenter = onGoControlCenter
                    )
                } else {
                    MessageList(
                        conversation = conversation,
                        mode = mode,
                        taskState = taskState,
                        chatState = chatState,
                        controller = controller,
                        listState = listState,
                        activeProfile = activeProfile,
                        onChatAboutWork = { messageId ->
                            if (controller.startChatAboutWork(conversation.id, messageId)) {
                                showSnackbar("已切到对话模式，可以接着聊这次任务了")
                            } else {
                                showSnackbar("当前有任务或回复正在运行，完成或停止后再聊。")
                            }
                        }
                    )
                }
            } else {
                if (conversation == null || messages.isEmpty()) {
                    if (chatState.generating) {
                        ChatGeneratingPlaceholder(chatState.statusText.ifBlank { "正在思考…" })
                    } else {
                        ChatWelcomeContent(
                            settings = settings,
                            stats = memoryStats,
                            busy = preparing || busyInMode,
                            onFillSuggestion = { handleInputChange(it) },
                            onGenerateReport = { startUserReport() },
                            onGoSettings = onGoSettings
                        )
                    }
                } else {
                    MessageList(
                        conversation = conversation,
                        mode = mode,
                        taskState = taskState,
                        chatState = chatState,
                        controller = controller,
                        listState = listState,
                        activeProfile = activeProfile,
                        onChatAboutWork = null
                    )
                }
            }
        }
        if (mode == AssistantMode.WORK && taskState.isActive) {
            ActiveTaskStrip(
                taskState = taskState,
                onPauseOrResume = { controller.togglePauseCurrentTask() },
                onStop = { controller.stopCurrentTask() }
            )
        }
        InputBar(
            mode = mode,
            inputText = inputText,
            onInputChange = { handleInputChange(it) },
            enabledVision = !busyInMode && !preparing,
            visionOn = settings.visionEnabled,
            returnHomeBeforeTask = settings.returnHomeBeforeTask,
            taskActive = taskState.isActive,
            paused = paused,
            chatGenerating = chatState.generating,
            chatStatusText = chatState.statusText,
            preparing = preparing,
            prepLabel = prepLabel,
            pendingImages = pendingImages,
            importingImages = importingImages,
            assets = assets,
            assetQuery = assetQuery,
            onAssetQueryChange = { assetQuery = it },
            assetMenuExpanded = assetMenuExpanded,
            onToggleAssetMenu = {
                if (!busyInMode && !preparing) {
                    autoAtTrigger = false
                    assetQuery = ""
                    assetMenuExpanded = !assetMenuExpanded
                }
            },
            onDismissAssetMenu = {
                assetMenuExpanded = false
                autoAtTrigger = false
            },
            onPickImages = {
                if (!busyInMode && !preparing && !importingImages) {
                    if (pendingImages.size >= ImageSupport.MAX_IMAGES_PER_MESSAGE) {
                        showSnackbar("每条消息最多附带 ${ImageSupport.MAX_IMAGES_PER_MESSAGE} 张图片，请先移除部分图片。")
                    } else {
                        pickImagesLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                }
            },
            onRemoveImage = { ref ->
                if (!preparing) {
                    pendingImages.remove(ref)
                    controller.discardPendingAttachment(ref)
                }
            },
            onInsertAsset = { asset -> insertAssetReference(asset) },
            onManageAssets = {
                assetMenuExpanded = false
                onGoAssets()
            },
            onSend = { submit() },
            onResume = { submit() },
            onStop = { controller.stopCurrentTask() },
            onStopChat = { controller.stopChatGeneration() },
            onToggleVision = {
                val next = !settings.visionEnabled
                controller.updateSettings(settings.withActiveProfile { it.copy(visionEnabled = next) })
                showSnackbar(
                    if (next) "视觉模式已开启：可发送图片，工作模式每步会截屏发送给模型"
                    else "视觉模式已关闭：附带图片前需要重新开启"
                )
            },
            onToggleReturnHome = {
                val next = !settings.returnHomeBeforeTask
                controller.updateSettings(settings.copy(returnHomeBeforeTask = next))
                showSnackbar(
                    if (next) "新任务开始前会先回到桌面，避免误操作星控自身界面"
                    else "新任务将从当前界面直接开始（适合处理眼前页面；注意不要停留在星控界面）"
                )
            }
        )
    }
}

@Composable
private fun ModeSwitchBar(
    mode: AssistantMode,
    workActive: Boolean,
    chatGenerating: Boolean,
    onSelect: (AssistantMode) -> Unit
) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 5.dp)
            .clip(shape)
            .background(Color(0xC20C1528))
            .border(1.dp, Color(0x2B5FE8FF), shape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AssistantMode.entries.forEach { item ->
            val selected = item == mode
            val isChat = item == AssistantMode.CHAT
            val activeBrush = if (isChat) {
                Brush.horizontalGradient(listOf(NovaColors.Cyan, Color(0xFF8FA7FF)))
            } else {
                Brush.horizontalGradient(listOf(NovaColors.Violet, NovaColors.Pink))
            }
            val segShape = RoundedCornerShape(14.dp)
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp)
                    .clip(segShape)
                    .background(if (selected) activeBrush else SolidColor(Color.Transparent))
                    .clickable(role = Role.Tab) { onSelect(item) }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = if (isChat) Icons.Rounded.ChatBubble else Icons.Rounded.TouchApp,
                    contentDescription = null,
                    tint = if (selected) NovaColors.OnGradient else NovaColors.TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(7.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = item.label,
                            color = if (selected) NovaColors.OnGradient else NovaColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                        if ((isChat && chatGenerating) || (!isChat && workActive)) {
                            Spacer(Modifier.width(5.dp))
                            PulsingDot(color = if (selected) Color(0xFF071022) else NovaColors.Cyan, size = 5.dp)
                        }
                    }
                    Text(
                        text = if (isChat) "聊天 · 复盘 · 不操控手机" else "操控手机 · 记录过程",
                        color = if (selected) NovaColors.OnGradient.copy(alpha = 0.72f) else NovaColors.TextMuted,
                        fontSize = 9.5.sp,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatGeneratingPlaceholder(statusText: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        StarLogo(54.dp)
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulsingDot(NovaColors.Cyan, 6.dp)
            Spacer(Modifier.width(7.dp))
            PulsingDot(NovaColors.Violet, 6.dp)
            Spacer(Modifier.width(7.dp))
            PulsingDot(NovaColors.Pink, 6.dp)
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = statusText,
            color = NovaColors.TextSecondary,
            fontSize = 13.sp,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun ChatTopBar(
    title: String?,
    mode: AssistantMode,
    profiles: List<ApiProfile>,
    activeSlot: Int,
    taskActive: Boolean,
    onOpenDrawer: () -> Unit,
    onNewConversation: () -> Unit,
    onTaskBlocked: () -> Unit,
    onSelectSlot: (Int) -> Unit,
    onAddProfile: () -> Unit,
    onManageProfiles: () -> Unit
) {
    val activeIndex = activeSlot.coerceIn(0, profiles.lastIndex.coerceAtLeast(0))
    val activeProfile = profiles.getOrNull(activeIndex) ?: ApiProfile()
    val activeLabel = activeProfile.displayName(activeIndex)
    var menuExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(taskActive) {
        if (taskActive) menuExpanded = false
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 6.dp, top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onOpenDrawer) {
            Icon(Icons.Rounded.Menu, contentDescription = "打开历史对话", tint = NovaColors.TextPrimary)
        }
        StarLogo(30.dp)
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            GradientTitle("NovaPilot", fontSize = 19)
            Text(
                text = title ?: if (mode == AssistantMode.CHAT) "对话与复盘 · 记得聊过的事和操控记录" else "AI 手机操控助手",
                color = NovaColors.TextMuted,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        val slotColor = if (activeIndex % 2 == 0) NovaColors.Cyan else NovaColors.Violet
        val slotShape = RoundedCornerShape(11.dp)
        Box {
            Row(
                modifier = Modifier
                    .clip(slotShape)
                    .background(slotColor.copy(alpha = if (taskActive) 0.06f else 0.14f))
                    .border(1.dp, slotColor.copy(alpha = if (taskActive) 0.2f else 0.5f), slotShape)
                    .clickable { if (taskActive) onTaskBlocked() else menuExpanded = true }
                    .padding(horizontal = 7.dp, vertical = 5.dp)
                    .semantics { contentDescription = "切换或管理接口，当前 $activeLabel" },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = activeLabel,
                    color = if (taskActive) NovaColors.TextMuted else slotColor,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 84.dp)
                )
                Spacer(Modifier.width(2.dp))
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = if (taskActive) NovaColors.TextMuted else slotColor,
                    modifier = Modifier.size(14.dp)
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                modifier = Modifier.widthIn(min = 232.dp, max = 310.dp)
            ) {
                profiles.forEachIndexed { index, profile ->
                    val isActive = index == activeIndex
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(
                                    text = profile.displayName(index),
                                    color = NovaColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = buildString {
                                        append(ProviderPresets.byId(profile.providerId).name)
                                        append(" · ")
                                        append(profile.model.ifBlank { "未设置模型" })
                                        if (!profile.isConfigured) append(" · 未配置")
                                    },
                                    color = NovaColors.TextMuted,
                                    fontSize = 10.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        },
                        onClick = {
                            menuExpanded = false
                            onSelectSlot(index)
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (isActive) Icons.Rounded.CheckCircle else Icons.Rounded.Key,
                                contentDescription = null,
                                tint = if (isActive) NovaColors.Cyan else NovaColors.TextMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = if (isActive) {
                            {
                                Text(
                                    text = "当前",
                                    color = NovaColors.Success,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        } else {
                            null
                        }
                    )
                }
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (profiles.size >= AppSettings.MAX_PROFILES) {
                                "已达 ${AppSettings.MAX_PROFILES} 套上限"
                            } else {
                                "添加新接口…"
                            },
                            color = if (profiles.size >= AppSettings.MAX_PROFILES) NovaColors.TextMuted else NovaColors.TextPrimary,
                            fontSize = 12.5.sp
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onAddProfile()
                    },
                    enabled = profiles.size < AppSettings.MAX_PROFILES,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = if (profiles.size >= AppSettings.MAX_PROFILES) NovaColors.TextMuted else NovaColors.Cyan,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "管理全部接口",
                            color = NovaColors.TextPrimary,
                            fontSize = 12.5.sp
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onManageProfiles()
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = null,
                            tint = NovaColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )
            }
        }
        IconButton(onClick = onNewConversation, enabled = !taskActive) {
            Icon(
                Icons.Rounded.Add,
                contentDescription = if (mode == AssistantMode.CHAT) "新建对话" else "新建工作任务",
                tint = if (taskActive) NovaColors.TextMuted.copy(alpha = 0.4f) else NovaColors.TextPrimary
            )
        }
    }
}

private data class Suggestion(
    val icon: ImageVector,
    val title: String,
    val subtitle: String
)

private val welcomeSuggestions = listOf(
    Suggestion(
        icon = Icons.Rounded.Calculate,
        title = "打开计算器，算一下 128 × 64 并告诉我结果",
        subtitle = "启动应用 · 点击输入 · 读取结果"
    ),
    Suggestion(
        icon = Icons.Rounded.Language,
        title = "打开浏览器搜索「常州天气」，告诉我结果",
        subtitle = "多步导航 · 文字输入 · 信息提取"
    ),
    Suggestion(
        icon = Icons.Rounded.Settings,
        title = "打开设置，看看当前 Wi-Fi 连接的是哪个网络",
        subtitle = "系统设置 · 页面识别"
    ),
    Suggestion(
        icon = Icons.Rounded.ChatBubble,
        title = "打开微信，给文件传输助手发一句「测试」",
        subtitle = "敏感操作会先征求你的确认"
    )
)

@Composable
private fun WelcomeContent(
    settings: AppSettings,
    accessibilityConnected: Boolean,
    onFillSuggestion: (String) -> Unit,
    onGoSettings: () -> Unit,
    onGoControlCenter: () -> Unit
) {
    val apiReady = settings.isConfigured && UrlNormalizer.validate(settings.baseUrl) == null
    val allReady = apiReady && accessibilityConnected && settings.guardianEnabled

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 6.dp, bottom = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(modifier = Modifier.size(108.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(104.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            listOf(
                                NovaColors.Cyan.copy(alpha = 0.20f),
                                NovaColors.Violet.copy(alpha = 0.12f),
                                Color.Transparent
                            )
                        )
                    )
            )
            StarLogo(80.dp)
        }
        Spacer(Modifier.height(8.dp))
        GradientTitle("星控 Nova", fontSize = 31)
        Spacer(Modifier.height(5.dp))
        Text(
            text = "把一句话交给它，手机自己动起来",
            color = NovaColors.TextSecondary,
            fontSize = 13.5.sp,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            CapabilityChip(Icons.Rounded.AccessibilityNew, "无障碍读屏")
            CapabilityChip(Icons.Rounded.NorthEast, "自动点击输入")
            CapabilityChip(Icons.Rounded.Shield, "敏感确认")
        }
        Spacer(Modifier.height(16.dp))

        NovaCard(contentPadding = PaddingValues(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "准备就绪度",
                    color = NovaColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                StatusPill(
                    text = if (allReady) "一切就绪" else "还需设置",
                    color = if (allReady) NovaColors.Success else NovaColors.Warning
                )
            }
            Spacer(Modifier.height(8.dp))
            ReadinessRow(
                icon = Icons.Rounded.Key,
                title = "模型 API",
                detail = if (apiReady) {
                    "${settings.activeProfile.displayName(settings.safeActiveSlot)} · ${ProviderPresets.byId(settings.providerId).name} · ${settings.model}"
                } else if (settings.apiKey.isBlank()) {
                    "「${settings.activeProfile.displayName(settings.safeActiveSlot)}」尚未填写 API Key，点击去配置"
                } else {
                    "接口地址或模型名称需要检查"
                },
                ready = apiReady,
                actionText = if (apiReady) "去查看" else "去设置",
                onClick = onGoSettings
            )
            ReadinessDivider()
            ReadinessRow(
                icon = Icons.Rounded.AccessibilityNew,
                title = "无障碍服务",
                detail = if (accessibilityConnected) "已连接，可读取屏幕并执行手势" else "未开启，任务无法操控手机",
                ready = accessibilityConnected,
                actionText = if (accessibilityConnected) "已开启" else "去开启",
                onClick = onGoControlCenter
            )
            ReadinessDivider()
            ReadinessRow(
                icon = Icons.Rounded.Bolt,
                title = "后台守护",
                detail = if (settings.guardianEnabled) "已开启，降低被系统回收概率" else "未开启，后台可能被系统清理",
                ready = settings.guardianEnabled,
                actionText = if (settings.guardianEnabled) "已开启" else "去开启",
                onClick = onGoControlCenter
            )
        }

        Spacer(Modifier.height(16.dp))
        Text(
            text = "试试这样说",
            color = NovaColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 2.dp, bottom = 8.dp)
        )
        welcomeSuggestions.forEach { suggestion ->
            SuggestionCard(
                suggestion = suggestion,
                onClick = { onFillSuggestion(suggestion.title) }
            )
            Spacer(Modifier.height(9.dp))
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = "由你配置的 OpenAI 兼容接口驱动 · 所有操作均在本机执行",
            color = NovaColors.TextMuted,
            fontSize = 10.5.sp,
            textAlign = TextAlign.Center
        )
    }
}

private val chatSuggestions = listOf(
    Suggestion(
        icon = Icons.Rounded.AutoAwesome,
        title = "根据你记得的事情，说说我是个怎样的人",
        subtitle = "结合历史对话与手机操控记录"
    ),
    Suggestion(
        icon = Icons.AutoMirrored.Rounded.Article,
        title = "我最近都在忙什么？帮我梳理一下",
        subtitle = "从近期话题和工作任务里找线索"
    ),
    Suggestion(
        icon = Icons.Rounded.ChatBubbleOutline,
        title = "复盘一下最近的工作，给我一些改进建议",
        subtitle = "针对任务过程与结果给反馈"
    ),
    Suggestion(
        icon = Icons.Rounded.Bookmarks,
        title = "你觉得我用手机的习惯怎么样？",
        subtitle = "基于操控记录给出观察"
    )
)

@Composable
private fun ChatWelcomeContent(
    settings: AppSettings,
    stats: MemoryStats,
    busy: Boolean,
    onFillSuggestion: (String) -> Unit,
    onGenerateReport: () -> Unit,
    onGoSettings: () -> Unit
) {
    val apiReady = settings.isConfigured && UrlNormalizer.validate(settings.baseUrl) == null
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 4.dp, bottom = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(modifier = Modifier.size(98.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(94.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            listOf(
                                NovaColors.Cyan.copy(alpha = 0.22f),
                                NovaColors.Violet.copy(alpha = 0.14f),
                                Color.Transparent
                            )
                        )
                    )
            )
            StarLogo(72.dp)
        }
        Spacer(Modifier.height(4.dp))
        GradientTitle("和星控聊聊", fontSize = 29)
        Spacer(Modifier.height(5.dp))
        Text(
            text = "它记得你们聊过的事，也记得替你操控手机时看到的过程",
            color = NovaColors.TextSecondary,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            lineHeight = 19.sp
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            CapabilityChip(Icons.Rounded.ChatBubbleOutline, "正常聊天")
            CapabilityChip(Icons.Rounded.AutoAwesome, "记得历史")
            CapabilityChip(Icons.AutoMirrored.Rounded.Article, "观察报告")
        }
        Spacer(Modifier.height(15.dp))

        if (!apiReady) {
            NovaCard(
                onClick = onGoSettings,
                contentPadding = PaddingValues(13.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(NovaColors.Warning.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Key, contentDescription = null, tint = NovaColors.Warning, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("模型 API 还没准备好", color = NovaColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = if (settings.apiKey.isBlank()) {
                                "当前接口「${settings.activeProfile.displayName(settings.safeActiveSlot)}」未填写 API Key，点击去设置"
                            } else {
                                "接口地址或模型名称需要检查，点击去设置"
                            },
                            color = NovaColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("去设置", color = NovaColors.Cyan, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        NovaCard(contentPadding = PaddingValues(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(NovaColors.Cyan.copy(alpha = 0.22f), NovaColors.Violet.copy(alpha = 0.26f))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = NovaColors.Cyan, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("星控的记忆", color = NovaColors.TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = if (stats.hasAnyRecord) "已记住 ${stats.compact()}" else "还没有记忆，聊几句或做次任务就会开始积累",
                        color = NovaColors.TextMuted,
                        fontSize = 10.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                StatusPill(
                    text = if (stats.hasAnyRecord) "可总结" else "空记忆",
                    color = if (stats.hasAnyRecord) NovaColors.Success else NovaColors.TextMuted
                )
            }
            Spacer(Modifier.height(11.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                ChatMemoryTile(value = stats.chatConversations.toString(), label = "段对话", color = NovaColors.Cyan, modifier = Modifier.weight(1f))
                ChatMemoryTile(value = stats.workTasks.toString(), label = "次操控记录", color = NovaColors.Violet, modifier = Modifier.weight(1f))
                ChatMemoryTile(value = stats.workSteps.toString(), label = "个操作观察", color = NovaColors.Pink, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "记忆只来自本机保存的聊天与工作记录，不会读取其它应用数据；在历史里删除某段记录后，它也会从记忆中移除。",
                color = NovaColors.TextMuted,
                fontSize = 10.sp,
                lineHeight = 15.sp
            )
        }

        Spacer(Modifier.height(12.dp))
        val reportShape = RoundedCornerShape(18.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(reportShape)
                .background(
                    Brush.linearGradient(
                        listOf(
                            NovaColors.Cyan.copy(alpha = 0.18f),
                            NovaColors.Violet.copy(alpha = 0.20f),
                            NovaColors.Pink.copy(alpha = 0.13f)
                        )
                    )
                )
                .border(1.dp, NovaColors.Cyan.copy(alpha = 0.36f), reportShape)
                .clickable(enabled = !busy, onClick = onGenerateReport)
                .padding(14.dp)
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(
                                Brush.linearGradient(listOf(NovaColors.Cyan, NovaColors.Violet, NovaColors.Pink))
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Article, contentDescription = null, tint = NovaColors.OnGradient, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(11.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "生成个人观察报告",
                            color = NovaColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "把历史对话和手机操控记录串起来，看看你是怎样一个人、最近在关注什么",
                            color = NovaColors.TextSecondary,
                            fontSize = 11.sp,
                            lineHeight = 16.sp
                        )
                    }
                }
                Spacer(Modifier.height(11.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Bolt, contentDescription = null, tint = NovaColors.Cyan, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (!stats.hasAnyRecord) {
                            "先聊几句或完成一次工作任务，报告才有依据"
                        } else if (!apiReady) {
                            "配置好模型 API 后即可生成"
                        } else {
                            "约 10–30 秒生成 · 结果保存为对话，可继续追问"
                        },
                        color = NovaColors.TextMuted,
                        fontSize = 10.5.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(6.dp))
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (busy) Color(0x22FFFFFF) else NovaColors.Cyan)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (busy) "请稍候" else "开始生成",
                            color = if (busy) NovaColors.TextMuted else NovaColors.OnGradient,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (!busy) {
                            Spacer(Modifier.width(2.dp))
                            Icon(
                                Icons.Rounded.NorthEast,
                                contentDescription = null,
                                tint = NovaColors.OnGradient,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            text = "可以这样聊",
            color = NovaColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 2.dp, bottom = 8.dp)
        )
        chatSuggestions.forEach { suggestion ->
            SuggestionCard(
                suggestion = suggestion,
                onClick = { onFillSuggestion(suggestion.title) }
            )
            Spacer(Modifier.height(9.dp))
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = "对话模式不会点击或读取实时屏幕 · 所有聊天与报告只保存在本机",
            color = NovaColors.TextMuted,
            fontSize = 10.5.sp,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun ChatMemoryTile(value: String, label: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0x12FFFFFF))
            .border(1.dp, Color(0x1AFFFFFF), RoundedCornerShape(12.dp))
            .padding(vertical = 9.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            color = color,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
        Spacer(Modifier.height(1.dp))
        Text(
            text = label,
            color = NovaColors.TextMuted,
            fontSize = 10.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun CapabilityChip(icon: ImageVector, text: String) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0x1AFFFFFF))
            .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(999.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = NovaColors.Cyan, modifier = Modifier.size(12.dp))
        Spacer(Modifier.width(4.dp))
        Text(text, color = NovaColors.TextSecondary, fontSize = 10.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun ReadinessRow(
    icon: ImageVector,
    title: String,
    detail: String,
    ready: Boolean,
    actionText: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background((if (ready) NovaColors.Success else NovaColors.Warning).copy(alpha = 0.13f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (ready) NovaColors.Success else NovaColors.Warning,
                modifier = Modifier.size(17.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = NovaColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, color = NovaColors.TextMuted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = actionText,
            color = if (ready) NovaColors.Success else NovaColors.Cyan,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun ReadinessDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Color(0x14FFFFFF))
    )
}

@Composable
private fun SuggestionCard(suggestion: Suggestion, onClick: () -> Unit) {
    NovaCard(
        onClick = onClick,
        contentPadding = PaddingValues(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(NovaColors.Cyan.copy(alpha = 0.20f), NovaColors.Violet.copy(alpha = 0.22f))
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(suggestion.icon, contentDescription = null, tint = NovaColors.Cyan, modifier = Modifier.size(19.dp))
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = suggestion.title,
                    color = NovaColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 18.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = suggestion.subtitle,
                    color = NovaColors.TextMuted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Rounded.NorthEast, contentDescription = null, tint = NovaColors.TextMuted, modifier = Modifier.size(15.dp))
        }
    }
}

@Composable
private fun MessageList(
    conversation: Conversation,
    mode: AssistantMode,
    taskState: TaskUiState,
    chatState: ChatUiState,
    controller: AppController,
    listState: LazyListState,
    activeProfile: ApiProfile,
    onChatAboutWork: ((String) -> Unit)?
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        items(conversation.messages, key = { it.id }) { message ->
            if (message.role == MessageRole.USER) {
                UserBubble(message)
            } else {
                val isWorkActive = mode == AssistantMode.WORK && message.id == taskState.activeMessageId && taskState.isActive
                val isChatActive = mode == AssistantMode.CHAT && message.id == chatState.activeMessageId && chatState.generating
                val canChatAbout = mode == AssistantMode.WORK &&
                    onChatAboutWork != null &&
                    message.status != MessageStatus.RUNNING &&
                    message.status != MessageStatus.WAITING_USER
                AssistantMessage(
                    message = message,
                    mode = mode,
                    isActive = isWorkActive || isChatActive,
                    taskState = taskState,
                    chatState = chatState,
                    controller = controller,
                    activeProfile = activeProfile,
                    onChatAboutWork = if (canChatAbout) {
                        { onChatAboutWork?.invoke(message.id) }
                    } else {
                        null
                    }
                )
            }
        }
    }
}

@Composable
private fun UserBubble(message: ChatMessage) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 310.dp)
                .clip(RoundedCornerShape(topStart = 19.dp, topEnd = 19.dp, bottomStart = 19.dp, bottomEnd = 6.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF2E7BFF), Color(0xFF7B61FF))))
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                if (message.attachments.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        message.attachments.forEach { ref ->
                            Box(
                                modifier = Modifier
                                    .width(132.dp)
                                    .height(92.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(Color(0x33FFFFFF))
                                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(11.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                val bitmap by rememberThumbnailBitmap(ref.localPath, 280)
                                if (bitmap != null) {
                                    Image(
                                        bitmap = bitmap!!.asImageBitmap(),
                                        contentDescription = "附图：${ref.fileName}",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Text(
                                        text = "图片\n${ref.fileName.take(14)}",
                                        color = Color.White.copy(alpha = 0.85f),
                                        fontSize = 10.sp,
                                        lineHeight = 14.sp,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    }
                }
                if (message.referencedAssets.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        message.referencedAssets.forEach { ref ->
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0x2EFFFFFF))
                                    .border(1.dp, Color(0x44FFFFFF), RoundedCornerShape(999.dp))
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "引用 · @${ref.name}",
                                    color = Color.White,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = ref.kind.label,
                                    color = Color.White.copy(alpha = 0.72f),
                                    fontSize = 9.5.sp,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
                if (message.content.isNotBlank()) {
                    SelectionContainer {
                        Text(
                            text = message.content,
                            color = Color.White,
                            fontSize = 15.sp,
                            lineHeight = 22.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AssistantMessage(
    message: ChatMessage,
    mode: AssistantMode,
    isActive: Boolean,
    taskState: TaskUiState,
    chatState: ChatUiState,
    controller: AppController,
    activeProfile: ApiProfile,
    onChatAboutWork: (() -> Unit)?
) {
    Row(Modifier.fillMaxWidth()) {
        StarLogo(26.dp, Modifier.padding(top = 2.dp))
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "星控 Nova",
                    color = NovaColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.width(8.dp))
                if (mode == AssistantMode.CHAT) {
                    when {
                        isActive -> StatusPill("思考中", NovaColors.Cyan)
                        message.meta?.startsWith("来自工作记录") == true -> StatusPill("工作回顾", NovaColors.Violet)
                        message.status == MessageStatus.ERROR -> StatusPill("未完成", NovaColors.Danger)
                        message.status == MessageStatus.STOPPED -> StatusPill("已停止", NovaColors.TextSecondary)
                        message.status == MessageStatus.RUNNING -> StatusPill("处理中", NovaColors.Cyan)
                        else -> StatusPill("已完成", NovaColors.Success)
                    }
                } else {
                    when {
                        isActive && taskState.phase == TaskPhase.WAITING_CONFIRM ->
                            StatusPill("等待确认", NovaColors.Warning)
                        isActive && taskState.phase == TaskPhase.PAUSED ->
                            StatusPill("已暂停", NovaColors.Warning)
                        isActive && taskState.phase == TaskPhase.THINKING ->
                            StatusPill("思考中", NovaColors.Cyan)
                        isActive ->
                            StatusPill("执行中", NovaColors.Violet)
                        message.status == MessageStatus.WAITING_USER ->
                            StatusPill("需要你补充", NovaColors.Cyan)
                        message.status == MessageStatus.ERROR ->
                            StatusPill("未完成", NovaColors.Danger)
                        message.status == MessageStatus.STOPPED ->
                            StatusPill("已停止", NovaColors.TextSecondary)
                        message.status == MessageStatus.RUNNING ->
                            StatusPill("处理中", NovaColors.Cyan)
                        else ->
                            StatusPill("已完成", NovaColors.Success)
                    }
                }
            }
            Spacer(Modifier.height(6.dp))

            if (mode == AssistantMode.CHAT) {
                message.meta?.takeIf { it.isNotBlank() }?.let { meta ->
                    if (meta.startsWith("来自工作记录")) {
                        WorkSourceTag(meta)
                    } else {
                        NoticeCard(meta)
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (isActive) {
                    ChatThinkingCard(
                        statusText = chatState.statusText.ifBlank { "正在思考…" },
                        notice = chatState.notice
                    )
                    Spacer(Modifier.height(8.dp))
                }
                if (message.content.isNotBlank()) {
                    MessageContent(message)
                }
                if (message.usage != null && !message.usage.isEmpty) {
                    Spacer(Modifier.height(8.dp))
                    UsageFooter(usage = message.usage, profile = activeProfile)
                }
            } else {
                message.meta?.takeIf { it.isNotBlank() }?.let { notice ->
                    NoticeCard(notice)
                    Spacer(Modifier.height(8.dp))
                }
                if (isActive && !taskState.notice.isNullOrBlank() && taskState.notice != message.meta) {
                    NoticeCard(taskState.notice)
                    Spacer(Modifier.height(8.dp))
                }

                val steps = if (isActive) taskState.steps else message.steps
                if (steps.isNotEmpty() || isActive) {
                    StepsTimeline(
                        messageId = message.id,
                        steps = steps,
                        running = isActive,
                        taskState = taskState,
                        finalStatus = message.status
                    )
                    Spacer(Modifier.height(8.dp))
                }

                val pending = taskState.pendingConfirmation
                if (isActive && pending != null &&
                    taskState.activeMessageId == message.id &&
                    taskState.phase == TaskPhase.WAITING_CONFIRM
                ) {
                    ConfirmCard(
                        pending = pending,
                        onAllow = { controller.resolveConfirmation(true) },
                        onDeny = { controller.resolveConfirmation(false) }
                    )
                    Spacer(Modifier.height(8.dp))
                }

                if (message.content.isNotBlank()) {
                    MessageContent(message)
                }

                val usage = if (isActive) taskState.usage else message.usage
                if (usage != null && !usage.isEmpty) {
                    Spacer(Modifier.height(8.dp))
                    UsageFooter(usage = usage, profile = activeProfile)
                }

                if (onChatAboutWork != null && !isActive) {
                    Spacer(Modifier.height(10.dp))
                    WorkFeedbackCard(onClick = onChatAboutWork)
                }
            }
        }
    }
}

@Composable
private fun ChatThinkingCard(statusText: String, notice: String?) {
    val shape = RoundedCornerShape(15.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(
                        NovaColors.Cyan.copy(alpha = 0.10f),
                        NovaColors.Violet.copy(alpha = 0.12f)
                    )
                )
            )
            .border(1.dp, NovaColors.Cyan.copy(alpha = 0.24f), shape)
            .padding(horizontal = 12.dp, vertical = 11.dp)
    ) {
        if (!notice.isNullOrBlank()) {
            NoticeCard(notice)
            Spacer(Modifier.height(9.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PulsingDot(NovaColors.Cyan, 6.dp)
                Spacer(Modifier.width(5.dp))
                PulsingDot(NovaColors.Violet, 6.dp)
                Spacer(Modifier.width(5.dp))
                PulsingDot(NovaColors.Pink, 6.dp)
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = statusText.ifBlank { "正在思考…" },
                color = NovaColors.TextSecondary,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun WorkSourceTag(text: String) {
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(NovaColors.Violet.copy(alpha = 0.12f))
            .border(1.dp, NovaColors.Violet.copy(alpha = 0.28f), shape)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.ChatBubbleOutline,
            contentDescription = null,
            tint = NovaColors.Violet,
            modifier = Modifier.size(12.dp)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = text,
            color = NovaColors.TextSecondary,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun WorkFeedbackCard(onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.horizontalGradient(
                    listOf(
                        NovaColors.Cyan.copy(alpha = 0.13f),
                        NovaColors.Violet.copy(alpha = 0.15f)
                    )
                )
            )
            .border(1.dp, NovaColors.Cyan.copy(alpha = 0.30f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(NovaColors.Cyan.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.ChatBubbleOutline,
                contentDescription = null,
                tint = NovaColors.Cyan,
                modifier = Modifier.size(17.dp)
            )
        }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = "和星控聊聊这次任务",
                color = NovaColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "切到对话模式，反馈问题、继续追问或复盘",
                color = NovaColors.TextMuted,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = Icons.Rounded.NorthEast,
            contentDescription = null,
            tint = NovaColors.Cyan,
            modifier = Modifier.size(15.dp)
        )
    }
}

@Composable
private fun UsageFooter(usage: TaskUsage, profile: ApiProfile) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0x660E172A))
            .border(1.dp, Color(0x18FFFFFF), shape)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.Bolt,
            contentDescription = null,
            tint = NovaColors.Cyan.copy(alpha = 0.85f),
            modifier = Modifier.size(12.dp)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = usage.summary(profile),
            color = NovaColors.TextMuted,
            fontSize = 10.sp,
            lineHeight = 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MessageContent(message: ChatMessage) {
    val shape = RoundedCornerShape(15.dp)
    when (message.status) {
        MessageStatus.ERROR -> {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(NovaColors.Danger.copy(alpha = 0.09f))
                    .border(1.dp, NovaColors.Danger.copy(alpha = 0.30f), shape)
                    .padding(12.dp)
            ) {
                SelectionContainer {
                    MarkdownLite(message.content, baseColor = Color(0xFFFFD6DE), fontSize = 14.sp)
                }
            }
        }
        MessageStatus.STOPPED -> {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(Color(0x14FFFFFF))
                    .border(1.dp, Color(0x24FFFFFF), shape)
                    .padding(12.dp)
            ) {
                SelectionContainer {
                    MarkdownLite(message.content, baseColor = NovaColors.TextSecondary, fontSize = 14.sp)
                }
            }
        }
        MessageStatus.WAITING_USER -> {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(NovaColors.Cyan.copy(alpha = 0.08f))
                    .border(1.dp, NovaColors.Cyan.copy(alpha = 0.28f), shape)
                    .padding(12.dp)
            ) {
                SelectionContainer {
                    MarkdownLite(message.content, baseColor = NovaColors.TextPrimary)
                }
                Spacer(Modifier.height(7.dp))
                Text(
                    text = "直接在下方输入回复，星控会接着刚才的进度继续执行。",
                    color = NovaColors.Cyan.copy(alpha = 0.85f),
                    fontSize = 11.sp
                )
            }
        }
        else -> {
            SelectionContainer {
                MarkdownLite(message.content, baseColor = NovaColors.TextPrimary)
            }
        }
    }
}

@Composable
private fun NoticeCard(text: String) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(NovaColors.Warning.copy(alpha = 0.10f))
            .border(1.dp, NovaColors.Warning.copy(alpha = 0.28f), shape)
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
        Text(text = text, color = Color(0xFFFFE2B5), fontSize = 11.5.sp, lineHeight = 16.sp)
    }
}

@Composable
private fun StepsTimeline(
    messageId: String,
    steps: List<AgentStep>,
    running: Boolean,
    taskState: TaskUiState,
    finalStatus: MessageStatus
) {
    var userToggled by remember(messageId) { mutableStateOf<Boolean?>(null) }
    val defaultExpanded = running || finalStatus != MessageStatus.DONE
    val expanded = userToggled ?: defaultExpanded
    val failedCount = steps.count { !it.success }
    val shape = RoundedCornerShape(14.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0x9910182B))
            .border(1.dp, Color(0x26FFFFFF), shape)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { userToggled = !expanded }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (running) {
                if (taskState.phase == TaskPhase.PAUSED) {
                    Icon(
                        imageVector = Icons.Rounded.Pause,
                        contentDescription = null,
                        tint = NovaColors.Warning,
                        modifier = Modifier.size(14.dp)
                    )
                } else {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        color = NovaColors.Cyan,
                        strokeWidth = 2.dp,
                        trackColor = Color(0x225FE8FF)
                    )
                }
            } else {
                Icon(
                    imageVector = if (failedCount == 0) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = if (failedCount == 0) NovaColors.Success else NovaColors.Warning,
                    modifier = Modifier.size(16.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
            val headerText = buildString {
                if (steps.isEmpty()) append("开始执行") else append("执行过程 · ${steps.size} 步")
                if (failedCount > 0) append(" · $failedCount 步失败")
            }
            Text(
                text = headerText,
                color = NovaColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            if (running) {
                Text(
                    text = taskState.stepProgressText(),
                    color = NovaColors.Cyan,
                    fontSize = 10.5.sp
                )
                Spacer(Modifier.width(3.dp))
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = if (expanded) "收起执行过程" else "展开执行过程",
                tint = NovaColors.TextMuted,
                modifier = Modifier.size(18.dp)
            )
        }
        if (expanded) {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
                steps.forEachIndexed { index, step ->
                    if (index > 0) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(Color(0x14FFFFFF))
                        )
                    }
                    StepRow(step)
                }
                if (running) {
                    if (steps.isNotEmpty()) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(Color(0x14FFFFFF))
                        )
                    }
                    Row(
                        modifier = Modifier.padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val pausedNow = taskState.phase == TaskPhase.PAUSED
                        if (pausedNow) {
                            Box(
                                Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(NovaColors.Warning)
                            )
                        } else {
                            PulsingDot(NovaColors.Cyan, 6.dp)
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (pausedNow) {
                                "已暂停：" + taskState.pauseReason.orEmpty().ifBlank { "点「继续」接着执行…" }
                            } else {
                                taskState.statusText.trim().ifBlank { "正在继续执行…" }
                            },
                            color = if (pausedNow) NovaColors.Warning else NovaColors.Cyan,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else if (steps.isEmpty()) {
                    Text(
                        text = "没有执行任何操作",
                        color = NovaColors.TextMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun StepRow(step: AgentStep) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(CircleShape)
                .background((if (step.success) NovaColors.Success else NovaColors.Danger).copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (step.success) Icons.Rounded.Check else Icons.Rounded.Close,
                contentDescription = null,
                tint = if (step.success) NovaColors.Success else NovaColors.Danger,
                modifier = Modifier.size(12.dp)
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = step.actionSummary,
                    color = NovaColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 17.sp,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (step.risky) {
                    Spacer(Modifier.width(6.dp))
                    StatusPill("敏感", NovaColors.Pink, showDot = false)
                }
            }
            if (step.thought.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = step.thought,
                    color = NovaColors.TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = step.result,
                color = if (step.success) NovaColors.TextSecondary else Color(0xFFFF9FB2),
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ConfirmCard(
    pending: PendingConfirmation,
    onAllow: () -> Unit,
    onDeny: () -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.linearGradient(listOf(Color(0xCC2A1830), Color(0xCC191630)))
            )
            .border(
                1.dp,
                Brush.linearGradient(listOf(NovaColors.Pink.copy(alpha = 0.65f), NovaColors.Warning.copy(alpha = 0.45f))),
                shape
            )
            .padding(13.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(NovaColors.Pink.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = NovaColors.Pink,
                    modifier = Modifier.size(14.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = "需要你的确认",
                color = Color(0xFFFFD9EE),
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = pending.actionSummary,
            color = NovaColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 20.sp
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = pending.riskReason,
            color = Color(0xFFC9BBD9),
            fontSize = 11.5.sp,
            lineHeight = 16.sp
        )
        Spacer(Modifier.height(11.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlineButton(
                text = "拒绝",
                onClick = onDeny,
                modifier = Modifier.weight(1f),
                height = 42.dp,
                tint = Color(0xFFFFD7DF),
                borderColor = Color(0x55FF6B8A)
            )
            GradientButton(
                text = "允许一次",
                onClick = onAllow,
                modifier = Modifier.weight(1.1f),
                height = 42.dp
            )
        }
    }
}

@Composable
private fun ActiveTaskStrip(
    taskState: TaskUiState,
    onPauseOrResume: () -> Unit,
    onStop: () -> Unit
) {
    val waiting = taskState.phase == TaskPhase.WAITING_CONFIRM
    val paused = taskState.phase == TaskPhase.PAUSED
    val accent = when {
        waiting -> NovaColors.Warning
        paused -> NovaColors.Warning
        else -> NovaColors.Cyan
    }
    val shape = RoundedCornerShape(14.dp)
    val limited = taskState.maxSteps > 0
    val fraction = if (limited) {
        (taskState.currentStep.toFloat() / taskState.maxSteps.toFloat()).coerceIn(0.04f, 1f)
    } else 0f

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(shape)
            .background(Color(0xCC0E172A))
            .border(1.dp, accent.copy(alpha = 0.35f), shape)
            .padding(start = 12.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        when {
            waiting -> Icon(
                Icons.Rounded.Shield,
                contentDescription = null,
                tint = NovaColors.Warning,
                modifier = Modifier.size(16.dp)
            )
            paused -> Icon(
                Icons.Rounded.Pause,
                contentDescription = null,
                tint = NovaColors.Warning,
                modifier = Modifier.size(16.dp)
            )
            else -> CircularProgressIndicator(
                modifier = Modifier.size(15.dp),
                color = NovaColors.Cyan,
                strokeWidth = 2.dp,
                trackColor = Color(0x225FE8FF)
            )
        }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            val text = when {
                waiting -> "等待你确认敏感操作"
                paused -> "已暂停 · " + (taskState.pauseReason ?: "可输入补充指令后点继续")
                else -> {
                    val status = taskState.statusText.trim().ifBlank { "正在执行…" }
                    "${taskState.stepProgressText()} · $status"
                }
            }
            Text(
                text = text,
                color = if (paused) Color(0xFFFFE2B5) else NovaColors.TextPrimary,
                fontSize = 12.sp,
                maxLines = if (paused) 2 else 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!waiting) {
                Spacer(Modifier.height(5.dp))
                if (paused) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(NovaColors.Warning.copy(alpha = 0.35f))
                    )
                } else if (limited) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(Color(0x1FFFFFFF))
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(fraction)
                                .height(3.dp)
                                .background(
                                    Brush.horizontalGradient(listOf(NovaColors.Cyan, NovaColors.Violet))
                                )
                        )
                    }
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(99.dp)),
                        color = NovaColors.Cyan,
                        trackColor = Color(0x1FFFFFFF)
                    )
                }
            }
        }
        Spacer(Modifier.width(6.dp))
        if (!waiting) {
            Text(
                text = if (paused) "继续" else "暂停",
                color = if (paused) Color(0xFF061220) else NovaColors.Cyan,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (paused) Brush.horizontalGradient(listOf(Color(0xFF5FE8FF), Color(0xFF7FE7D0)))
                        else SolidColor(NovaColors.Cyan.copy(alpha = 0.12f))
                    )
                    .clickable(role = Role.Button, onClick = onPauseOrResume)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
            Spacer(Modifier.width(2.dp))
        }
        Text(
            text = "停止",
            color = NovaColors.Danger,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = onStop)
                .padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun InputBar(
    mode: AssistantMode,
    inputText: String,
    onInputChange: (String) -> Unit,
    enabledVision: Boolean,
    visionOn: Boolean,
    returnHomeBeforeTask: Boolean,
    taskActive: Boolean,
    paused: Boolean,
    chatGenerating: Boolean,
    chatStatusText: String,
    preparing: Boolean,
    prepLabel: String?,
    pendingImages: List<AttachmentRef>,
    importingImages: Boolean,
    assets: List<AssetItem>,
    assetQuery: String,
    onAssetQueryChange: (String) -> Unit,
    assetMenuExpanded: Boolean,
    onToggleAssetMenu: () -> Unit,
    onDismissAssetMenu: () -> Unit,
    onPickImages: () -> Unit,
    onRemoveImage: (AttachmentRef) -> Unit,
    onInsertAsset: (AssetItem) -> Unit,
    onManageAssets: () -> Unit,
    onSend: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onStopChat: () -> Unit,
    onToggleVision: () -> Unit,
    onToggleReturnHome: () -> Unit
) {
    val shape = RoundedCornerShape(24.dp)
    val chatMode = mode == AssistantMode.CHAT
    val workStopping = !chatMode && taskActive && !paused
    val chatStopping = chatMode && chatGenerating
    val stopMode = workStopping || chatStopping
    val mediaLocked = taskActive || chatGenerating
    val canSend = when {
        stopMode -> true
        !chatMode && taskActive && paused -> true
        preparing || importingImages -> false
        else -> inputText.isNotBlank() || pendingImages.isNotEmpty()
    }
    val actionBackground: Brush = when {
        !chatMode && taskActive && paused -> Brush.linearGradient(listOf(Color(0xFF5FE8FF), Color(0xFF6FE7C8)))
        stopMode -> Brush.linearGradient(listOf(NovaColors.Pink, Color(0xFFFF5C7A)))
        preparing || importingImages -> SolidColor(Color(0xFF26324D))
        inputText.isNotBlank() || pendingImages.isNotEmpty() -> Brush.linearGradient(NovaGradients.primary)
        else -> SolidColor(Color(0xFF26324D))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 8.dp)
    ) {
        if (pendingImages.isNotEmpty() || importingImages) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 4.dp, end = 4.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                pendingImages.forEach { ref ->
                    PendingImageChip(
                        ref = ref,
                        removable = !preparing && !mediaLocked,
                        onRemove = { onRemoveImage(ref) }
                    )
                }
                if (importingImages) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xCC0D1527))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = NovaColors.Cyan,
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("正在读取图片…", color = NovaColors.TextSecondary, fontSize = 11.sp)
                    }
                }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(Color(0xD90D1527))
                .border(
                    width = 1.dp,
                    brush = Brush.linearGradient(
                        listOf(Color(0x555FE8FF), Color(0x33FFFFFF), Color(0x448B7CFF))
                    ),
                    shape = shape
                )
                .padding(start = 5.dp, end = 5.dp, top = 3.dp, bottom = 5.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 5.dp, end = 6.dp, top = 2.dp, bottom = 1.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (visionOn) NovaColors.Cyan.copy(alpha = 0.14f) else Color(0x14FFFFFF))
                        .border(
                            1.dp,
                            if (visionOn) NovaColors.Cyan.copy(alpha = 0.38f) else Color(0x22FFFFFF),
                            RoundedCornerShape(999.dp)
                        )
                        .clickable(enabled = enabledVision, role = Role.Button, onClick = onToggleVision)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (visionOn) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                        contentDescription = if (visionOn) "视觉模式已开启，点击关闭" else "视觉模式已关闭，点击开启",
                        tint = if (visionOn) NovaColors.Cyan else NovaColors.TextMuted,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "视觉 ${if (visionOn) "开" else "关"}",
                        color = if (visionOn) NovaColors.Cyan else NovaColors.TextSecondary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.width(6.dp))
                if (chatMode) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(NovaColors.Violet.copy(alpha = 0.12f))
                            .border(1.dp, NovaColors.Violet.copy(alpha = 0.30f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ChatBubbleOutline,
                            contentDescription = null,
                            tint = NovaColors.Violet,
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = "仅聊天",
                            color = Color(0xFFC9C2FF),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (returnHomeBeforeTask) NovaColors.Violet.copy(alpha = 0.14f) else Color(0x14FFFFFF))
                            .border(
                                1.dp,
                                if (returnHomeBeforeTask) NovaColors.Violet.copy(alpha = 0.40f) else Color(0x22FFFFFF),
                                RoundedCornerShape(999.dp)
                            )
                            .clickable(enabled = !taskActive && !preparing, role = Role.Button, onClick = onToggleReturnHome)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = if (returnHomeBeforeTask) "新任务开始前回到桌面，已开启，点击关闭" else "新任务从当前界面开始，点击开启回桌面",
                            tint = if (returnHomeBeforeTask) NovaColors.Violet else NovaColors.TextMuted,
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = "回桌面 ${if (returnHomeBeforeTask) "开" else "关"}",
                            color = if (returnHomeBeforeTask) Color(0xFFC9C2FF) else NovaColors.TextSecondary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = when {
                        preparing -> prepLabel ?: "正在准备消息…"
                        !chatMode && paused -> "任务已暂停 · 可输入补充指令后点继续"
                        !chatMode && taskActive -> "任务执行中 · 可先输入下一条指令…"
                        chatMode && chatGenerating -> "${chatStatusText.ifBlank { "正在思考…" }} · 点右侧可停止"
                        pendingImages.isNotEmpty() && !visionOn -> "已附图，请先打开视觉再发送"
                        pendingImages.isNotEmpty() -> "已选 ${pendingImages.size}/${ImageSupport.MAX_IMAGES_PER_MESSAGE} 张图片，可补充文字说明"
                        chatMode -> "对话模式 · 可发图片，输入 @ 引用资源库"
                        else -> "可发送图片 · 输入 @ 引用资源库"
                    },
                    color = when {
                        preparing -> NovaColors.Cyan
                        !chatMode && paused -> NovaColors.Warning
                        chatMode && chatGenerating -> NovaColors.Cyan
                        pendingImages.isNotEmpty() && !visionOn -> NovaColors.Warning
                        else -> NovaColors.TextMuted
                    },
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom
            ) {
                IconButton(
                    onClick = onPickImages,
                    enabled = !mediaLocked && !preparing && !importingImages && pendingImages.size < ImageSupport.MAX_IMAGES_PER_MESSAGE,
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AddPhotoAlternate,
                        contentDescription = "从相册选择图片",
                        tint = if (!mediaLocked && !preparing && pendingImages.size < ImageSupport.MAX_IMAGES_PER_MESSAGE) NovaColors.Cyan else NovaColors.TextMuted,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Box {
                    IconButton(
                        onClick = onToggleAssetMenu,
                        enabled = !mediaLocked && !preparing,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bookmarks,
                            contentDescription = "引用资源库",
                            tint = if (assetMenuExpanded) NovaColors.Cyan else NovaColors.TextMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    AssetReferenceMenu(
                        expanded = assetMenuExpanded,
                        onDismissRequest = onDismissAssetMenu,
                        assets = assets,
                        query = assetQuery,
                        onQueryChange = onAssetQueryChange,
                        onInsertAsset = onInsertAsset,
                        onManageAssets = onManageAssets
                    )
                }
                BasicTextField(
                    value = inputText,
                    onValueChange = onInputChange,
                    enabled = !preparing && !chatStopping,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 2.dp, vertical = 9.dp),
                    textStyle = TextStyle(color = NovaColors.TextPrimary, fontSize = 15.sp, lineHeight = 21.sp),
                    cursorBrush = SolidColor(NovaColors.Cyan),
                    maxLines = 5,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = {
                        when {
                            !chatMode && paused && !preparing -> onResume()
                            !chatMode && !taskActive && !preparing && canSend -> onSend()
                            chatMode && !chatGenerating && !preparing && canSend -> onSend()
                        }
                    }),
                    decorationBox = { innerTextField ->
                        Box {
                            if (inputText.isEmpty()) {
                                Text(
                                    text = when {
                                        !chatMode && paused -> "输入补充指令，点「继续」一并带给它（可留空）…"
                                        !chatMode && taskActive -> "任务进行中，可先输入下一条指令…"
                                        chatMode && chatGenerating -> "正在生成回复，可点右侧停止…"
                                        pendingImages.isNotEmpty() -> if (chatMode) "补充说明想让我怎么处理图片…" else "补充说明要如何处理图片，或直接发送…"
                                        chatMode -> "和星控说点什么… 可发图片，输入 @ 引用资源库"
                                        else -> "描述任务，可写图片名；输入 @ 引用资源库…"
                                    },
                                    color = NovaColors.TextMuted,
                                    fontSize = 14.5.sp,
                                    lineHeight = 20.sp,
                                    maxLines = 2
                                )
                            }
                            innerTextField()
                        }
                    }
                )
                Spacer(Modifier.width(3.dp))
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(actionBackground)
                        .semantics {
                            contentDescription = when {
                                !chatMode && taskActive && paused -> if (inputText.isNotBlank()) "发送补充指令并继续任务" else "继续任务"
                                workStopping -> "停止任务"
                                chatStopping -> "停止生成"
                                preparing -> "正在准备消息"
                                else -> "发送"
                            }
                        }
                        .clickable(
                            enabled = canSend,
                            role = Role.Button,
                            onClick = {
                                when {
                                    !chatMode && taskActive && paused -> onResume()
                                    workStopping -> onStop()
                                    chatStopping -> onStopChat()
                                    else -> onSend()
                                }
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (!chatMode && taskActive && paused) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = Color(0xFF061220),
                            modifier = Modifier.size(23.dp)
                        )
                    } else if (stopMode) {
                        Box(
                            Modifier
                                .size(12.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(Color.White)
                        )
                    } else if (preparing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = NovaColors.Cyan,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.ArrowUpward,
                            contentDescription = null,
                            tint = if (inputText.isNotBlank() || pendingImages.isNotEmpty()) NovaColors.OnGradient else NovaColors.TextMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PendingImageChip(ref: AttachmentRef, removable: Boolean, onRemove: () -> Unit) {
    Column(
        modifier = Modifier
            .width(68.dp)
            .alpha(if (removable) 1f else 0.72f),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF14213D))
                .border(1.dp, Color(0x445FE8FF), RoundedCornerShape(12.dp))
        ) {
            val bitmap by rememberThumbnailBitmap(ref.localPath, 180)
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!.asImageBitmap(),
                    contentDescription = "待发送图片：${ref.fileName}",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Image,
                    contentDescription = null,
                    tint = NovaColors.TextMuted,
                    modifier = Modifier.size(24.dp).align(Alignment.Center)
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .size(19.dp)
                    .clip(CircleShape)
                    .background(Color(0xCC0B1324))
                    .clickable(enabled = removable, onClick = onRemove)
                    .semantics { contentDescription = "移除待发送图片 ${ref.fileName}" },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(13.dp)
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = ref.fileName,
            color = NovaColors.TextSecondary,
            fontSize = 9.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AssetReferenceMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    assets: List<AssetItem>,
    query: String,
    onQueryChange: (String) -> Unit,
    onInsertAsset: (AssetItem) -> Unit,
    onManageAssets: () -> Unit
) {
    if (!expanded) return
    val filtered = remember(assets, query) {
        val q = query.trim()
        assets.filter { asset ->
            q.isEmpty() || asset.name.contains(q, ignoreCase = true) ||
                asset.category.contains(q, ignoreCase = true) ||
                asset.content.contains(q, ignoreCase = true)
        }.sortedByDescending { it.updatedAt }
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = Color(0xFF101A2E),
        contentColor = NovaColors.TextPrimary,
        scrimColor = Color(0xB3040A14),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "引用资源库",
                    color = NovaColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "管理资源库 ›",
                    color = NovaColors.Cyan,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onManageAssets)
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }
            Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                    .background(NovaColors.InputBg)
                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(10.dp))
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = NovaColors.TextMuted,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(5.dp))
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(color = NovaColors.TextPrimary, fontSize = 13.sp),
                    cursorBrush = SolidColor(NovaColors.Cyan),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        Box {
                            if (query.isEmpty()) {
                                Text("搜索名称、分类或内容", color = NovaColors.TextMuted, fontSize = 12.5.sp)
                            }
                            inner()
                        }
                    }
                )
            }
            Spacer(Modifier.height(8.dp))
            when {
                assets.isEmpty() -> {
                    Text(
                        text = "资源库还是空的。可以先到「资源库」页添加文本资料或图片素材，再输入 @名称 引用。",
                        color = NovaColors.TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(vertical = 10.dp)
                    )
                }
                filtered.isEmpty() -> {
                    Text(
                        text = "没有匹配「${query.trim()}」的资源",
                        color = NovaColors.TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 10.dp)
                    )
                }
                else -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        filtered.forEach { asset ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onInsertAsset(asset) }
                                    .padding(horizontal = 8.dp, vertical = 9.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "@${asset.name}",
                                        color = NovaColors.TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = buildString {
                                            append(asset.kind.label)
                                            if (asset.category.isNotBlank()) append(" · ${asset.category}")
                                        },
                                        color = NovaColors.Cyan,
                                        fontSize = 10.sp,
                                        maxLines = 1
                                    )
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = asset.preview(46),
                                    color = NovaColors.TextSecondary,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "点击后在输入框插入 @名称；文本会自动展开，图片资源会随消息附带。",
                color = NovaColors.TextMuted,
                fontSize = 10.5.sp,
                lineHeight = 15.sp,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }
    }
}