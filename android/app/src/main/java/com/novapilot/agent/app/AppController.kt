package com.novapilot.agent.app

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.PowerManager
import com.novapilot.agent.core.AgentEngine
import com.novapilot.agent.core.AgentStep
import com.novapilot.agent.core.ApiException
import com.novapilot.agent.core.ApiMessage
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.AssetItem
import com.novapilot.agent.core.AssetKind
import com.novapilot.agent.core.AssetReference
import com.novapilot.agent.core.AssistantMode
import com.novapilot.agent.core.AttachmentRef
import com.novapilot.agent.core.ChatApiClient
import com.novapilot.agent.core.ChatMessage
import com.novapilot.agent.core.ChatPromptBuilder
import com.novapilot.agent.core.ChatUiState
import com.novapilot.agent.core.ConnectionTestResult
import com.novapilot.agent.core.Conversation
import com.novapilot.agent.core.DeviceController
import com.novapilot.agent.core.EngineControl
import com.novapilot.agent.core.EngineListener
import com.novapilot.agent.core.HttpWebToolService
import com.novapilot.agent.core.ImageReferenceResolver
import com.novapilot.agent.core.ImageSupport
import com.novapilot.agent.core.LlmClient
import com.novapilot.agent.core.LlmCompletion
import com.novapilot.agent.core.LlmImage
import com.novapilot.agent.core.LiveTransportMode
import com.novapilot.agent.core.LiveUiState
import com.novapilot.agent.core.RealtimeLlmClient
import com.novapilot.agent.core.MemoryDigestBuilder
import com.novapilot.agent.core.MessageRole
import com.novapilot.agent.core.MessageStatus
import com.novapilot.agent.core.ModelListResult
import com.novapilot.agent.core.PendingConfirmation
import com.novapilot.agent.core.ProfileFailover
import com.novapilot.agent.core.PromptBuilder
import com.novapilot.agent.core.RunContext
import com.novapilot.agent.core.RunParams
import com.novapilot.agent.core.RunResult
import com.novapilot.agent.core.TaskPhase
import com.novapilot.agent.core.TaskUiState
import com.novapilot.agent.core.TaskUsage
import com.novapilot.agent.core.TokenUsage
import com.novapilot.agent.core.UrlNormalizer
import com.novapilot.agent.core.WebToolService
import com.novapilot.agent.data.AndroidImageCodec
import com.novapilot.agent.data.AssetBackupResult
import com.novapilot.agent.data.AssetSaveResult
import com.novapilot.agent.data.AssetStore
import com.novapilot.agent.data.AttachmentCleanup
import com.novapilot.agent.data.AttachmentFiles
import com.novapilot.agent.data.ChatStore
import com.novapilot.agent.data.ImageImportResult
import com.novapilot.agent.data.SettingsStore
import com.novapilot.agent.data.StageImageResult
import com.novapilot.agent.data.UsageStats
import com.novapilot.agent.data.UsageStore
import com.novapilot.agent.system.AndroidClipboard
import com.novapilot.agent.system.KeepAliveManager
import com.novapilot.agent.system.NotificationHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

private const val CHECKPOINT_INTERVAL_MS = 3_000L

sealed interface StartResult {
    data object Started : StartResult
    data object Empty : StartResult
    data object Busy : StartResult
    data class Blocked(val kind: BlockKind, val message: String) : StartResult
}

enum class BlockKind { NOT_CONFIGURED, INVALID_URL, ACCESSIBILITY_OFF, VISION_OFF, IMAGE_ERROR, MODE_MISMATCH, EMPTY_MEMORY }

data class SendPrepState(
    val message: String,
    val current: Int = 0,
    val total: Int = 0
)

class AppController(
    private val appContext: Context,
    private val settingsStore: SettingsStore,
    private val chatStore: ChatStore,
    private val assetStore: AssetStore,
    private val llmFactory: () -> LlmClient = { ChatApiClient() },
    private val webTools: WebToolService = HttpWebToolService(),
    private val usageStore: UsageStore = UsageStore(File(appContext.filesDir, "usage_stats.json"))
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settings: StateFlow<AppSettings> = settingsStore.settings
    val conversations: StateFlow<List<Conversation>> = chatStore.conversations
    val assets: StateFlow<List<AssetItem>> = assetStore.assets
    val usageStats: StateFlow<Map<Int, UsageStats>> = usageStore.stats

    private val _activeConversationId = MutableStateFlow<String?>(null)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    private val _taskState = MutableStateFlow(TaskUiState())
    val taskState: StateFlow<TaskUiState> = _taskState.asStateFlow()

    private val _sendPreparation = MutableStateFlow<SendPrepState?>(null)
    val sendPreparation: StateFlow<SendPrepState?> = _sendPreparation.asStateFlow()

    private val _chatState = MutableStateFlow(ChatUiState())
    val chatState: StateFlow<ChatUiState> = _chatState.asStateFlow()

    private val _accessibilityConnected = MutableStateFlow(false)
    val accessibilityConnected: StateFlow<Boolean> = _accessibilityConnected.asStateFlow()

    /** 实时互动（Skydive 风格）控制器与状态；悬浮 HUD 与 LiveScreen 都订阅同一个 StateFlow。 */
    val liveController: LiveController = LiveController(
        appContext = appContext,
        settingsStore = settingsStore,
        assetStore = assetStore,
        llmFactory = llmFactory,
        deviceProvider = { device },
        webTools = webTools,
        usageStore = usageStore,
        scope = scope,
        otherBusy = { isTaskBusy() || isChatBusy() || _sendPreparation.value != null }
    )
    val liveState: StateFlow<LiveUiState> = liveController.state

    // 尚未发送的相册图片路径（受保护，避免清理孤立附件时被误删）
    private val pendingAttachmentPaths = java.util.Collections.synchronizedSet(HashSet<String>())

    @Volatile
    private var device: DeviceController? = null

    @Volatile
    private var activeRun: ActiveRun? = null

    @Volatile
    private var activeChat: ActiveChat? = null

    /** 两种模式各自记住上次打开的会话，切换模式不会把工作记录和聊天记录混在一起。 */
    @Volatile
    private var activeWorkConversationId: String? = null

    @Volatile
    private var activeChatConversationId: String? = null

    /** 界面是否可见；用于判断任务完成/等待确认时是否需要发系统高优先级提醒。 */
    @Volatile
    private var uiVisible = false

    fun setUiVisible(visible: Boolean) {
        uiVisible = visible
    }

    fun shouldAlertExternally(): Boolean {
        if (!uiVisible) return true
        val pm = appContext.getSystemService(PowerManager::class.java) ?: return true
        return !pm.isInteractive
    }

    init {
        scope.launch(Dispatchers.IO) {
            runCatching {
                AttachmentCleanup.cleanupOrphans(
                    filesDir = appContext.filesDir,
                    conversations = chatStore.conversations.value,
                    protectedPaths = pendingPathsSnapshot(),
                    cleanupStaged = true
                )
            }
        }
    }

    private fun currentMode(): AssistantMode = settingsStore.settings.value.assistantMode

    private fun isTaskBusy(): Boolean = _taskState.value.isActive || activeRun != null

    private fun isChatBusy(): Boolean = _chatState.value.generating || activeChat != null

    private fun isAnyBusy(): Boolean =
        isTaskBusy() || isChatBusy() || _sendPreparation.value != null || liveController.state.value.active

    private fun activeIdFor(mode: AssistantMode): String? =
        if (mode == AssistantMode.WORK) activeWorkConversationId else activeChatConversationId

    private fun rememberActive(mode: AssistantMode, conversationId: String?) {
        if (mode == AssistantMode.WORK) activeWorkConversationId = conversationId else activeChatConversationId = conversationId
        if (currentMode() == mode) _activeConversationId.value = conversationId
    }

    private fun activateModeAndConversation(mode: AssistantMode, conversationId: String?) {
        val current = settingsStore.settings.value
        if (current.assistantMode != mode) {
            settingsStore.update(current.copy(assistantMode = mode).sanitized())
        }
        rememberActive(mode, conversationId)
        _activeConversationId.value = conversationId
    }

    private class ActiveChat(
        val conversationId: String,
        val assistantMessageId: String,
        val startedAt: Long
    ) {
        @Volatile
        var job: Job? = null

        @Volatile
        var stopReason: String? = null

        @Volatile
        var notice: String? = null

        @Volatile
        var finalized: Boolean = false
    }

    private data class PreparedOutgoing(
        val assetsSnapshot: List<AssetItem>,
        val attachments: List<AttachmentRef>,
        val images: List<LlmImage>,
        val referenced: List<AssetReference>,
        val missingNames: List<String>,
        val extraDirs: List<String>
    )

    private sealed interface PrepOutcome {
        data class Ready(val value: PreparedOutgoing) : PrepOutcome
        data class Blocked(val kind: BlockKind, val message: String) : PrepOutcome
    }

    private fun pendingPathsSnapshot(): Set<String> {
        synchronized(pendingAttachmentPaths) {
            return pendingAttachmentPaths.toSet()
        }
    }

    private fun protectPendingPath(path: String) {
        if (path.isBlank()) return
        val canonical = runCatching { File(path).canonicalPath }.getOrDefault(path)
        pendingAttachmentPaths.add(canonical)
    }

    private fun unprotectPendingPath(path: String) {
        if (path.isBlank()) return
        val canonical = runCatching { File(path).canonicalPath }.getOrDefault(path)
        pendingAttachmentPaths.remove(canonical)
    }

    private class ActiveRun(
        val conversationId: String,
        val assistantMessageId: String,
        val startedAt: Long
    ) {
        // 引擎在 IO 线程写入步骤，界面/确认回调在主线程读取，使用线程安全列表避免并发读写异常
        val steps = CopyOnWriteArrayList<AgentStep>()
        val notices = CopyOnWriteArrayList<String>()

        @Volatile
        var pendingConfirmation: CompletableDeferred<Boolean>? = null

        @Volatile
        var stopReason: String? = null

        @Volatile
        var job: Job? = null

        // 暂停 / 继续控制
        @Volatile
        var paused: Boolean = false

        @Volatile
        var pauseReason: String? = null

        @Volatile
        var resumeDeferred: CompletableDeferred<Unit>? = null

        val steeringQueue = ConcurrentLinkedQueue<String>()

        // 本次任务累计用量
        @Volatile
        var noticeText: String? = null

        @Volatile
        var promptTokens: Long = 0L

        @Volatile
        var completionTokens: Long = 0L

        @Volatile
        var totalTokens: Long = 0L

        @Volatile
        var apiCalls: Int = 0

        @Volatile
        var modelElapsedMs: Long = 0L

        @Volatile
        var finalized: Boolean = false

        @Volatile
        var lastCheckpointAt: Long = 0L

        val checkpointRunning = AtomicBoolean(false)

        fun usageSnapshot(): TaskUsage = TaskUsage(
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            totalTokens = totalTokens,
            apiCalls = apiCalls,
            elapsedMs = modelElapsedMs
        )
    }

    // region ---------- 无障碍设备连接 ----------

    fun onDeviceConnected(controller: DeviceController) {
        device = controller
        _accessibilityConnected.value = true
    }

    fun onDeviceDisconnected(controller: DeviceController) {
        if (device !== controller) return
        device = null
        _accessibilityConnected.value = false
        if (liveController.state.value.active) {
            liveController.stop("无障碍服务已断开，实时互动已停止。请到操控中心重新开启后再试。")
        }
        val run = activeRun ?: return
        run.stopReason = "无障碍服务已断开，任务已停止。请到操控中心重新开启后再试。"
        run.job?.cancel()
    }

    // endregion

    // region ---------- 设置与守护 ----------

    fun updateSettings(newSettings: AppSettings) {
        val sanitized = newSettings.sanitized()
        settingsStore.update(sanitized)
        KeepAliveManager.sync(appContext, sanitized.guardianEnabled)
    }

    /**
     * 在多套接口之间即时切换，每套的地址、Key、模型、视觉开关和自定义备注各自保留。
     * targetSlot 为空时切到下一套；任务执行期间返回 null，避免执行到一半换了接口。
     */
    fun switchApiSlot(targetSlot: Int? = null): AppSettings? {
        if (isAnyBusy()) return null
        val current = settingsStore.settings.value
        val profiles = current.apiProfiles
        if (profiles.isEmpty()) return null
        val target = targetSlot ?: ((current.safeActiveSlot + 1) % profiles.size)
        if (target !in profiles.indices) return null
        if (target == current.safeActiveSlot) return current
        val switched = current.switchToSlot(target).sanitized()
        settingsStore.update(switched)
        return switched
    }

    fun ensureGuardianRunning() {
        if (settingsStore.settings.value.guardianEnabled) {
            KeepAliveManager.sync(appContext, true)
        }
    }

    suspend fun testConnection(draft: AppSettings): ConnectionTestResult = withContext(Dispatchers.IO) {
        ChatApiClient().testConnection(draft.sanitized())
    }

    /** 测试 OpenAI Realtime 类 WebSocket：临时连接并请求一句 OK，完成后立即关闭。 */
    suspend fun testRealtimeConnection(draft: AppSettings): ConnectionTestResult = withContext(Dispatchers.IO) {
        val client = RealtimeLlmClient(maxTurnsPerConnection = 1)
        try {
            client.testConnection(draft.sanitized())
        } finally {
            client.close()
        }
    }

    // region ---------- 实时互动（Skydive 风格） ----------

    fun startLive(initialInstruction: String? = null): String? = liveController.start(initialInstruction)

    fun stopLive(reason: String = "你已结束实时互动。") {
        liveController.stop(reason)
    }

    fun toggleLiveMic() = liveController.toggleMic()

    fun pauseOrResumeLive() = liveController.togglePause()

    fun resolveLiveConfirmation(allow: Boolean) = liveController.resolveConfirmation(allow)

    fun submitLiveInstruction(text: String) = liveController.submitTextInstruction(text)

    fun enableLiveVoice(): String? = liveController.enableVoice()

    fun clearLiveAnnotations() = liveController.clearAnnotations()

    fun clearLiveTranscript() = liveController.clearTranscript()

    fun switchLiveTransport(mode: LiveTransportMode) {
        val current = settingsStore.settings.value
        if (current.liveTransport != mode) {
            settingsStore.update(current.copy(liveTransport = mode).sanitized())
        }
        liveController.switchTransport(mode)
    }

    // endregion

    /** 一键扫描当前编辑接口的可用模型：只使用草稿中这套接口的 Base URL 与 API Key。 */
    suspend fun scanModels(draft: AppSettings): ModelListResult = withContext(Dispatchers.IO) {
        ChatApiClient().listModels(draft.sanitized())
    }

    // endregion

    // region ---------- 个人资源库 ----------

    suspend fun stageAssetImage(uri: Uri): StageImageResult = withContext(Dispatchers.IO) {
        AttachmentFiles.stageAssetImage(appContext, uri)
    }

    fun discardStagedImage(path: String?) {
        val target = path?.takeIf { it.isNotBlank() }?.let { File(it) } ?: return
        runCatching {
            val stagedDir = File(File(appContext.filesDir, AttachmentFiles.STAGED_DIR).canonicalPath)
            if (target.canonicalFile.parentFile == stagedDir) target.delete()
        }
    }

    suspend fun saveAsset(draft: AssetItem, stagedImagePath: String? = null): AssetSaveResult = withContext(Dispatchers.IO) {
        if (isAnyBusy()) {
            return@withContext AssetSaveResult.Error("任务执行中，暂不能修改资源库；请先停止或等任务结束。")
        }
        val source = stagedImagePath?.takeIf { it.isNotBlank() }?.let { File(it) }
        val outcome = assetStore.upsert(draft, source)
        if (outcome is AssetSaveResult.Saved && source != null) {
            runCatching {
                val stagedDir = File(File(appContext.filesDir, AttachmentFiles.STAGED_DIR).canonicalPath)
                if (source.canonicalFile.parentFile == stagedDir && source.absolutePath != outcome.asset.imagePath) {
                    source.delete()
                }
            }
        }
        outcome
    }

    suspend fun deleteAsset(assetId: String): Boolean = withContext(Dispatchers.IO) {
        if (isAnyBusy()) return@withContext false
        assetStore.delete(assetId)
    }

    /** 导出整个资源库与图片为 ZIP 备份（用户通过系统文件选择器指定位置，无需存储权限）。 */
    suspend fun exportAssetsBackup(uri: Uri): AssetBackupResult = withContext(Dispatchers.IO) {
        if (isAnyBusy()) {
            return@withContext AssetBackupResult.Error("任务执行中，暂不能导出资源库；请先停止或等任务结束。")
        }
        try {
            val stream = appContext.contentResolver.openOutputStream(uri)
                ?: return@withContext AssetBackupResult.Error("无法打开导出位置，请重新选择保存路径。")
            stream.use { assetStore.exportBackup(it) }
        } catch (t: Throwable) {
            AssetBackupResult.Error("导出资源库失败：${t.message ?: t.javaClass.simpleName}")
        }
    }

    /** 从备份 ZIP 合并导入资源库：重名跳过、损坏条目跳过，不会覆盖现有资源。 */
    suspend fun importAssetsBackup(uri: Uri): AssetBackupResult = withContext(Dispatchers.IO) {
        if (isAnyBusy()) {
            return@withContext AssetBackupResult.Error("任务执行中，暂不能导入资源库；请先停止或等任务结束。")
        }
        try {
            val stream = appContext.contentResolver.openInputStream(uri)
                ?: return@withContext AssetBackupResult.Error("无法读取所选备份文件，请重新选择。")
            stream.use { assetStore.importBackup(it) }
        } catch (t: Throwable) {
            AssetBackupResult.Error("导入资源库失败：${t.message ?: t.javaClass.simpleName}")
        }
    }

    // endregion

    // region ---------- 对话图片与附件 ----------

    suspend fun importPendingImage(uri: Uri): ImageImportResult {
        val result = withContext(Dispatchers.IO) {
            AttachmentFiles.importPendingImage(appContext, uri)
        }
        if (result is ImageImportResult.Success) protectPendingPath(result.attachment.localPath)
        return result
    }

    fun discardPendingAttachment(ref: AttachmentRef) {
        unprotectPendingPath(ref.localPath)
        runCatching {
            val file = File(ref.localPath)
            val attachDir = File(appContext.filesDir, AttachmentFiles.ATTACHMENTS_DIR).canonicalFile
            if (file.canonicalFile.parentFile == attachDir && file.name.startsWith("att_")) {
                file.delete()
            }
        }
    }

    // endregion

    // region ---------- 模式与会话管理 ----------

    /**
     * 在「对话模式」与「工作模式」之间切换。
     * 任务或回复生成期间暂不允许切换，避免一次运行中途换了上下文；完成后可随时切回各自上次的会话。
     */
    fun switchAssistantMode(mode: AssistantMode): Boolean {
        if (isAnyBusy()) return false
        val current = settingsStore.settings.value
        if (current.assistantMode == mode) return true
        settingsStore.update(current.copy(assistantMode = mode).sanitized())
        val saved = activeIdFor(mode)?.takeIf { id ->
            conversations.value.any { it.id == id && it.mode == mode }
        }
        if (mode == AssistantMode.WORK) activeWorkConversationId = saved else activeChatConversationId = saved
        _activeConversationId.value = saved
        return true
    }

    fun selectConversation(conversationId: String?): Boolean {
        if (isAnyBusy()) return false
        val mode = currentMode()
        if (conversationId == null) {
            rememberActive(mode, null)
            _activeConversationId.value = null
            return true
        }
        val target = conversations.value.firstOrNull { it.id == conversationId } ?: return false
        if (target.mode != mode) return false
        rememberActive(mode, conversationId)
        _activeConversationId.value = conversationId
        return true
    }

    fun newConversation(): Boolean {
        if (isAnyBusy()) return false
        rememberActive(currentMode(), null)
        _activeConversationId.value = null
        return true
    }

    suspend fun deleteConversation(conversationId: String): Boolean {
        if (isAnyBusy()) return false
        val target = conversations.value.firstOrNull { it.id == conversationId } ?: return false
        chatStore.delete(conversationId)
        if (target.mode == AssistantMode.WORK) {
            if (activeWorkConversationId == conversationId) activeWorkConversationId = null
        } else {
            if (activeChatConversationId == conversationId) activeChatConversationId = null
        }
        if (_activeConversationId.value == conversationId) {
            _activeConversationId.value = null
        }
        withContext(Dispatchers.IO) {
            runCatching {
                AttachmentCleanup.cleanupOrphans(
                    filesDir = appContext.filesDir,
                    conversations = chatStore.conversations.value,
                    protectedPaths = pendingPathsSnapshot(),
                    cleanupStaged = false
                )
            }
        }
        return true
    }

    /** 只清空当前模式的会话：清空聊天记录不会删除工作观察记录，反之亦然。 */
    suspend fun clearConversations(): Boolean {
        if (isAnyBusy()) return false
        val mode = currentMode()
        chatStore.mutate { list -> list.filterNot { it.mode == mode } }
        rememberActive(mode, null)
        _activeConversationId.value = null
        withContext(Dispatchers.IO) {
            runCatching {
                AttachmentCleanup.cleanupOrphans(
                    filesDir = appContext.filesDir,
                    conversations = chatStore.conversations.value,
                    protectedPaths = pendingPathsSnapshot(),
                    cleanupStaged = false
                )
            }
        }
        return true
    }

    // endregion

    // region ---------- 对话模式：聊天、反馈与观察报告 ----------

    /**
     * 从一条已经结束的工作记录进入对话模式：新建（或复用）一条关联对话，
     * 生成一条本地开场白后由用户继续反馈，聊天时模型会拿到这次任务的完整过程。
     */
    fun startChatAboutWork(workConversationId: String, assistantMessageId: String? = null): Boolean {
        if (isAnyBusy()) return false
        val work = conversations.value.firstOrNull { it.id == workConversationId && it.mode == AssistantMode.WORK }
            ?: return false
        val focusAssistant = work.messages.firstOrNull {
            it.id == assistantMessageId && it.role == MessageRole.ASSISTANT && it.status != MessageStatus.RUNNING
        } ?: work.messages.lastOrNull {
            it.role == MessageRole.ASSISTANT && it.status != MessageStatus.RUNNING
        }
        val focusId = focusAssistant?.id

        val existingChat = conversations.value.firstOrNull {
            it.mode == AssistantMode.CHAT &&
                it.linkedWorkConversationId == work.id &&
                (focusId == null || it.linkedWorkMessageId == focusId)
        }
        if (existingChat != null) {
            activateModeAndConversation(AssistantMode.CHAT, existingChat.id)
            return true
        }

        val now = System.currentTimeMillis()
        val opening = ChatPromptBuilder.buildWorkChatOpening(work, focusId)
        val chat = Conversation(
            id = UUID.randomUUID().toString(),
            title = "聊聊：${work.title.ifBlank { "刚才的任务" }.take(16)}",
            mode = AssistantMode.CHAT,
            linkedWorkConversationId = work.id,
            linkedWorkMessageId = focusId,
            createdAt = now,
            updatedAt = now,
            messages = listOf(
                ChatMessage(
                    role = MessageRole.ASSISTANT,
                    content = opening,
                    status = MessageStatus.DONE,
                    meta = "来自工作记录 · 可以直接反馈或追问",
                    createdAt = now
                )
            )
        )
        activeChatConversationId = chat.id
        val current = settingsStore.settings.value
        if (current.assistantMode != AssistantMode.CHAT) {
            settingsStore.update(current.copy(assistantMode = AssistantMode.CHAT).sanitized())
        }
        _activeConversationId.value = chat.id
        scope.launch {
            runCatching { chatStore.upsert(chat) }
            if (activeChatConversationId == chat.id) _activeConversationId.value = chat.id
        }
        return true
    }

    suspend fun sendChatMessage(text: String, pendingImages: List<AttachmentRef> = emptyList()): StartResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty() && pendingImages.isEmpty()) return StartResult.Empty
        if (isTaskBusy() || isChatBusy()) return StartResult.Busy
        val currentSettings = settingsStore.settings.value.sanitized()
        if (currentSettings.assistantMode != AssistantMode.CHAT) {
            return StartResult.Blocked(BlockKind.MODE_MISMATCH, "当前不是对话模式，请先切到「对话模式」再聊天。")
        }
        validateChatApi(currentSettings)?.let { return it }
        if (!_sendPreparation.compareAndSet(null, SendPrepState("正在准备消息…"))) {
            return StartResult.Busy
        }
        return try {
            withContext(Dispatchers.IO) {
                val autoImportedFiles = ArrayList<File>()
                fun cleanupAutoImported() {
                    autoImportedFiles.forEach { file -> runCatching { file.delete() } }
                    autoImportedFiles.clear()
                }
                try {
                    when (val outcome = prepareOutgoing(trimmed, pendingImages, currentSettings, autoImportedFiles)) {
                        is PrepOutcome.Blocked -> {
                            cleanupAutoImported()
                            StartResult.Blocked(outcome.kind, outcome.message)
                        }
                        is PrepOutcome.Ready -> {
                            launchChatRun(
                                trimmed = trimmed,
                                prep = outcome.value,
                                currentSettings = currentSettings,
                                reportMode = false
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    cleanupAutoImported()
                    throw e
                } catch (t: Throwable) {
                    cleanupAutoImported()
                    StartResult.Blocked(
                        BlockKind.IMAGE_ERROR,
                        "准备消息失败：${t.message ?: t.javaClass.simpleName}"
                    )
                }
            }
        } finally {
            _sendPreparation.value = null
        }
    }

    /** 生成个人观察报告：把历史对话与手机操控记录交给模型，结果保存在一条对话会话里，可继续追问。 */
    fun generateUserReport(): StartResult {
        if (isTaskBusy() || isChatBusy()) return StartResult.Busy
        val currentSettings = settingsStore.settings.value.sanitized()
        validateChatApi(currentSettings)?.let { return it }
        val stats = MemoryDigestBuilder.computeStats(conversations.value)
        if (!stats.hasAnyRecord) {
            return StartResult.Blocked(
                BlockKind.EMPTY_MEMORY,
                "还没有可参考的记录：先和星控聊几句，或完成一次工作模式任务，再生成观察报告。"
            )
        }
        if (activeChat != null) return StartResult.Busy

        val now = System.currentTimeMillis()
        val stamp = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(now))
        val userMessage = ChatMessage(
            role = MessageRole.USER,
            content = ChatPromptBuilder.REPORT_REQUEST_TEXT,
            status = MessageStatus.DONE,
            createdAt = now
        )
        val assistantMessage = ChatMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            status = MessageStatus.RUNNING,
            createdAt = now + 1
        )
        val conversation = Conversation(
            id = UUID.randomUUID().toString(),
            title = "个人观察报告 · $stamp",
            mode = AssistantMode.CHAT,
            createdAt = now,
            updatedAt = now + 1,
            messages = listOf(userMessage, assistantMessage)
        )
        val run = ActiveChat(conversation.id, assistantMessage.id, now)
        activeChat = run
        activateModeAndConversation(AssistantMode.CHAT, conversation.id)
        _chatState.value = ChatUiState(
            generating = true,
            conversationId = conversation.id,
            activeMessageId = assistantMessage.id,
            statusText = "正在整理 ${stats.chatConversations} 段对话和 ${stats.workTasks} 次操控记录，撰写观察报告…"
        )
        val reportJob = scope.launch(Dispatchers.Main.immediate) {
            runCatching { chatStore.upsert(conversation) }
            runChatCompletion(
                run = run,
                conversationId = conversation.id,
                currentUserMessageId = userMessage.id,
                currentUserContent = ChatPromptBuilder.REPORT_REQUEST_TEXT,
                images = emptyList(),
                startSettings = currentSettings,
                reportMode = true
            )
        }
        run.job = reportJob
        if (run.stopReason != null) reportJob.cancel()
        return StartResult.Started
    }

    private fun validateChatApi(settings: AppSettings): StartResult.Blocked? {
        if (settings.apiKey.isBlank()) {
            return StartResult.Blocked(BlockKind.NOT_CONFIGURED, "请先在「设置」中填写 API Key。")
        }
        if (settings.model.isBlank()) {
            return StartResult.Blocked(BlockKind.NOT_CONFIGURED, "请先在「设置」中填写模型名称。")
        }
        val urlError = UrlNormalizer.validate(settings.baseUrl)
        if (urlError != null) {
            return StartResult.Blocked(BlockKind.INVALID_URL, "$urlError，请到「设置」中修改。")
        }
        return null
    }

    private suspend fun launchChatRun(
        trimmed: String,
        prep: PreparedOutgoing,
        currentSettings: AppSettings,
        reportMode: Boolean
    ): StartResult {
        val existing = activeChatConversationId?.let { id ->
            conversations.value.firstOrNull { it.id == id && it.mode == AssistantMode.CHAT }
        }
        val now = System.currentTimeMillis()
        val userMessage = ChatMessage(
            role = MessageRole.USER,
            content = trimmed,
            status = MessageStatus.DONE,
            attachments = prep.attachments,
            referencedAssets = prep.referenced,
            createdAt = now
        )
        val assistantMessage = ChatMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            status = MessageStatus.RUNNING,
            createdAt = now + 1
        )
        val titleSeed = trimmed.ifBlank { "图片对话" }
        val updatedConversation = if (existing != null) {
            existing.copy(
                title = existing.title.ifBlank { titleFrom(titleSeed) },
                messages = existing.messages + userMessage + assistantMessage,
                updatedAt = now + 1
            )
        } else {
            Conversation(
                id = UUID.randomUUID().toString(),
                title = titleFrom(titleSeed),
                mode = AssistantMode.CHAT,
                createdAt = now,
                updatedAt = now + 1,
                messages = listOf(userMessage, assistantMessage)
            )
        }
        // 图片准备阶段与任务共用准备锁；这里已确保上一轮没有在生成，避免两个会话同时写回复。
        val persisted = runCatching { chatStore.upsert(updatedConversation) }.getOrDefault(updatedConversation)
        val run = ActiveChat(persisted.id, assistantMessage.id, now)
        activeChat = run
        rememberActive(AssistantMode.CHAT, persisted.id)
        _activeConversationId.value = persisted.id
        _chatState.value = ChatUiState(
            generating = true,
            conversationId = persisted.id,
            activeMessageId = assistantMessage.id,
            statusText = if (prep.images.isNotEmpty()) "正在看图并思考…" else "正在思考…"
        )
        prep.attachments.forEach { ref -> if (ref.source == "user") unprotectPendingPath(ref.localPath) }
        val currentUserContent = ChatPromptBuilder.buildCurrentUserContent(
            userText = trimmed,
            assets = prep.assetsSnapshot,
            attachments = prep.attachments,
            referencedAssets = prep.referenced,
            missingImageNames = prep.missingNames
        )
        val chatJob = scope.launch(Dispatchers.Main.immediate) {
            runChatCompletion(
                run = run,
                conversationId = persisted.id,
                currentUserMessageId = userMessage.id,
                currentUserContent = currentUserContent,
                images = prep.images,
                startSettings = currentSettings,
                reportMode = reportMode
            )
        }
        run.job = chatJob
        if (run.stopReason != null) chatJob.cancel()
        return StartResult.Started
    }

    private suspend fun runChatCompletion(
        run: ActiveChat,
        conversationId: String,
        currentUserMessageId: String,
        currentUserContent: String,
        images: List<LlmImage>,
        startSettings: AppSettings,
        reportMode: Boolean
    ) {
        var finalStatus: MessageStatus
        var finalContent: String
        var finalUsage: TaskUsage? = null
        var finalSlot = startSettings.safeActiveSlot
        var latencyMs = 0L
        var tokenUsage = TokenUsage.ZERO

        if (run.stopReason != null) {
            finalizeChat(run, MessageStatus.STOPPED, run.stopReason ?: "已停止生成。", null, run.notice)
            return
        }

        try {
            val allConversations = chatStore.conversations.value
            val conversation = allConversations.firstOrNull { it.id == conversationId }
                ?: throw IllegalStateException("会话不存在")
            val apiMessages = ChatPromptBuilder.buildMessages(
                conversation = conversation,
                allConversations = allConversations,
                assets = assetStore.snapshot(),
                currentUserMessageId = currentUserMessageId,
                currentUserText = currentUserContent,
                currentImages = images,
                reportMode = reportMode
            )
            val base = llmFactory()
            val (completion, usedSettings) = completeWithFailover(
                base = base,
                initial = startSettings,
                messages = apiMessages,
                hasImages = images.isNotEmpty()
            ) { _, to, notice ->
                run.notice = notice
                finalSlot = to.safeActiveSlot
                _chatState.update { state ->
                    if (state.conversationId == conversationId) state.copy(notice = notice, statusText = "已切换接口，继续生成…")
                    else state
                }
            }
            finalSlot = usedSettings.safeActiveSlot
            latencyMs = completion.latencyMs.coerceAtLeast(0L)
            tokenUsage = completion.usage
            finalContent = completion.content.trim().ifBlank { "（模型返回了空内容，请稍后重试）" }
            finalStatus = MessageStatus.DONE
            finalUsage = TaskUsage(
                promptTokens = tokenUsage.promptTokens.coerceAtLeast(0L),
                completionTokens = tokenUsage.completionTokens.coerceAtLeast(0L),
                totalTokens = tokenUsage.effectiveTotal.coerceAtLeast(0L),
                apiCalls = 1,
                elapsedMs = latencyMs
            ).takeIf { !it.isEmpty }
        } catch (e: CancellationException) {
            finalStatus = MessageStatus.STOPPED
            finalContent = run.stopReason?.takeIf { it.isNotBlank() } ?: "已停止生成。"
        } catch (e: ApiException) {
            finalStatus = MessageStatus.ERROR
            finalContent = run.stopReason?.takeIf { it.isNotBlank() } ?: e.friendlyMessage()
        } catch (t: Throwable) {
            finalStatus = MessageStatus.ERROR
            finalContent = run.stopReason?.takeIf { it.isNotBlank() }
                ?: "生成回复出错：${t.message ?: t.javaClass.simpleName}"
        }

        withContext(NonCancellable) {
            if (finalStatus == MessageStatus.DONE && !tokenUsage.isEmpty) {
                runCatching { withContext(Dispatchers.IO) { usageStore.record(finalSlot, tokenUsage, latencyMs) } }
            }
            finalizeChat(run, finalStatus, finalContent, finalUsage, run.notice)
        }
    }

    private suspend fun finalizeChat(
        run: ActiveChat,
        status: MessageStatus,
        content: String,
        usage: TaskUsage?,
        notice: String?
    ) {
        if (run.finalized) return
        run.finalized = true
        val now = System.currentTimeMillis()
        runCatching {
            chatStore.mutate { list ->
                list.map { conversation ->
                    if (conversation.id != run.conversationId) {
                        conversation
                    } else {
                        conversation.copy(
                            messages = conversation.messages.map { message ->
                                if (message.id == run.assistantMessageId) {
                                    message.copy(
                                        content = content,
                                        status = status,
                                        meta = notice?.takeIf { it.isNotBlank() },
                                        usage = usage?.takeIf { !it.isEmpty }
                                    )
                                } else {
                                    message
                                }
                            },
                            updatedAt = now
                        )
                    }
                }
            }
        }
        if (activeChat === run) {
            activeChat = null
            _chatState.value = ChatUiState()
        }
    }

    fun stopChatGeneration() {
        val run = activeChat ?: return
        if (run.stopReason.isNullOrBlank()) run.stopReason = "已停止生成。"
        _chatState.update { it.copy(statusText = "正在停止…") }
        run.job?.cancel()
    }

    // endregion

    // region ---------- 工作模式：任务执行 ----------

    suspend fun sendMessage(text: String, pendingImages: List<AttachmentRef> = emptyList()): StartResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty() && pendingImages.isEmpty()) return StartResult.Empty
        if (isTaskBusy() || isChatBusy()) return StartResult.Busy

        val currentSettings = settingsStore.settings.value.sanitized()
        if (currentSettings.assistantMode != AssistantMode.WORK) {
            return StartResult.Blocked(BlockKind.MODE_MISMATCH, "当前是对话模式，不会操控手机；请先切到「工作模式」再下发任务。")
        }
        if (currentSettings.apiKey.isBlank()) {
            return StartResult.Blocked(BlockKind.NOT_CONFIGURED, "请先在「设置」中填写 API Key。")
        }
        if (currentSettings.model.isBlank()) {
            return StartResult.Blocked(BlockKind.NOT_CONFIGURED, "请先在「设置」中填写模型名称。")
        }
        val urlError = UrlNormalizer.validate(currentSettings.baseUrl)
        if (urlError != null) {
            return StartResult.Blocked(BlockKind.INVALID_URL, "$urlError，请到「设置」中修改。")
        }
        val currentDevice = device
        if (currentDevice == null || !_accessibilityConnected.value) {
            return StartResult.Blocked(
                BlockKind.ACCESSIBILITY_OFF,
                "请先在「操控中心」开启 NovaPilot 无障碍服务，然后重试。"
            )
        }
        if (!_sendPreparation.compareAndSet(null, SendPrepState("正在准备消息…"))) {
            return StartResult.Busy
        }
        return try {
            withContext(Dispatchers.IO) {
                val autoImportedFiles = ArrayList<File>()
                fun cleanupAutoImported() {
                    autoImportedFiles.forEach { file -> runCatching { file.delete() } }
                    autoImportedFiles.clear()
                }
                try {
                    when (val outcome = prepareOutgoing(trimmed, pendingImages, currentSettings, autoImportedFiles)) {
                        is PrepOutcome.Blocked -> {
                            cleanupAutoImported()
                            StartResult.Blocked(outcome.kind, outcome.message)
                        }
                        is PrepOutcome.Ready -> sendMessagePrepared(
                            trimmed = trimmed,
                            prep = outcome.value,
                            currentSettings = currentSettings,
                            currentDevice = currentDevice
                        )
                    }
                } catch (e: CancellationException) {
                    cleanupAutoImported()
                    throw e
                } catch (t: Throwable) {
                    cleanupAutoImported()
                    StartResult.Blocked(
                        BlockKind.IMAGE_ERROR,
                        "准备消息失败：${t.message ?: t.javaClass.simpleName}"
                    )
                }
            }
        } finally {
            _sendPreparation.value = null
        }
    }

    /** 工作模式与对话模式共用的发送前准备：图片校验、@图片资源、文件名自动识别、视觉开关检查与预加载。 */
    private suspend fun prepareOutgoing(
        trimmed: String,
        pendingImages: List<AttachmentRef>,
        currentSettings: AppSettings,
        autoImportedFiles: MutableList<File>
    ): PrepOutcome {
        _sendPreparation.value = SendPrepState("正在检查图片…")
        val assetsSnapshot = assetStore.snapshot()
        val referenced = resolveReferencedAssets(trimmed, assetsSnapshot)
        val attachments = ArrayList<AttachmentRef>()

        // 1) 用户在对话里选择的图片（已在导入时复制到应用私有 attachments/ 目录）
        for (ref in pendingImages) {
            val file = File(ref.localPath)
            val error = ImageSupport.validateImageFile(file)
            if (error != null) {
                return PrepOutcome.Blocked(BlockKind.IMAGE_ERROR, "$error 请移除这张图片后重新选择。")
            }
            attachments.add(
                AttachmentRef(
                    fileName = ImageSupport.sanitizeFileName(ref.fileName.ifBlank { file.name }),
                    localPath = file.absolutePath,
                    mimeType = ImageSupport.mimeForPath(file.name),
                    source = ref.source.ifBlank { "user" }
                )
            )
            if (attachments.size > ImageSupport.MAX_IMAGES_PER_MESSAGE) {
                return PrepOutcome.Blocked(
                    BlockKind.IMAGE_ERROR,
                    "每条消息最多附带 ${ImageSupport.MAX_IMAGES_PER_MESSAGE} 张图片，请移除部分图片后再发送。"
                )
            }
        }

        // 2) @图片资源：直接引用资源库中的图片文件
        for (ref in referenced) {
            if (ref.kind != AssetKind.IMAGE) continue
            val asset = assetsSnapshot.firstOrNull { it.id == ref.id }
                ?: assetsSnapshot.firstOrNull { it.name.equals(ref.name, ignoreCase = true) }
            if (asset == null) continue
            val imageFile = File(asset.imagePath)
            if (asset.imagePath.isBlank() || !imageFile.isFile) {
                return PrepOutcome.Blocked(
                    BlockKind.IMAGE_ERROR,
                    "引用的图片资源「${asset.name}」的文件不存在，请到「资源库」重新选择图片或移除该引用。"
                )
            }
            if (attachments.none { it.localPath == imageFile.absolutePath }) {
                val ext = ImageSupport.extensionForMime(ImageSupport.mimeForPath(imageFile.name))
                attachments.add(
                    AttachmentRef(
                        fileName = ImageSupport.sanitizeFileName("${asset.name}.$ext"),
                        localPath = imageFile.absolutePath,
                        mimeType = ImageSupport.mimeForPath(imageFile.name),
                        source = "asset"
                    )
                )
            }
            if (attachments.size > ImageSupport.MAX_IMAGES_PER_MESSAGE) {
                return PrepOutcome.Blocked(
                    BlockKind.IMAGE_ERROR,
                    "每条消息最多附带 ${ImageSupport.MAX_IMAGES_PER_MESSAGE} 张图片（所选图片与 @图片资源合计），请移除部分后再发送。"
                )
            }
        }

        // 3) 文字中的图片文件名自动识别（复制到 attachments/ 固定保存）
        _sendPreparation.value = SendPrepState("正在识别文字中的图片名…")
        val extraDirs = imageDirectories()
        val remainingSlots = (ImageSupport.MAX_IMAGES_PER_MESSAGE - attachments.size).coerceAtLeast(0)
        val autoFiles = ImageReferenceResolver.resolveFromText(
            text = trimmed,
            dataDirectory = appContext.filesDir.absolutePath,
            extraDirectories = extraDirs,
            assets = assetsSnapshot,
            maxCount = remainingSlots
        )
        val resolvedAutoNames = ArrayList<String>()
        for (file in autoFiles) {
            val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
            val already = attachments.any { ref ->
                val existing = runCatching { File(ref.localPath).canonicalPath }.getOrDefault(ref.localPath)
                existing == canonical || ref.fileName.equals(file.name, ignoreCase = true)
            }
            if (already) {
                resolvedAutoNames.add(file.name)
                continue
            }
            if (attachments.size >= ImageSupport.MAX_IMAGES_PER_MESSAGE) break
            when (val imported = AttachmentFiles.importExistingFile(appContext, file, "auto_ref")) {
                is ImageImportResult.Success -> {
                    attachments.add(imported.attachment)
                    autoImportedFiles.add(File(imported.attachment.localPath))
                    resolvedAutoNames.add(file.name)
                }
                is ImageImportResult.Error -> Unit
            }
        }
        val missingNames = ImageReferenceResolver.mentionedImageNames(trimmed).filterNot { mention ->
            val mentionName = mention.substringAfterLast('/').substringAfterLast('\\').lowercase()
            val mentionBase = mentionName.substringBeforeLast('.').lowercase()
            attachments.any {
                it.fileName.equals(mentionName, ignoreCase = true) ||
                    it.fileName.substringBeforeLast('.').equals(mentionBase, ignoreCase = true)
            } || resolvedAutoNames.any {
                it.equals(mentionName, ignoreCase = true) ||
                    it.substringBeforeLast('.').equals(mentionBase, ignoreCase = true)
            }
        }

        if (attachments.size > ImageSupport.MAX_IMAGES_PER_MESSAGE) {
            return PrepOutcome.Blocked(
                BlockKind.IMAGE_ERROR,
                "每条消息最多附带 ${ImageSupport.MAX_IMAGES_PER_MESSAGE} 张图片，请减少图片或引用后再发送。"
            )
        }

        // 4) 附带图片时必须有视觉模式，避免模型看不到图却装作处理
        if (attachments.isNotEmpty() && !currentSettings.visionEnabled) {
            return PrepOutcome.Blocked(
                BlockKind.VISION_OFF,
                "这条消息附带了 ${attachments.size} 张图片，但当前接口的「视觉模式」已关闭。" +
                    "请先在输入框上方打开「视觉」开关（或到「设置」开启视觉模式），再重新发送。"
            )
        }

        // 5) 预加载用户附图：失败则明确报错，不静默丢图；解码/压缩放在 IO 线程避免卡住界面
        val taskImages = ArrayList<LlmImage>()
        for ((index, ref) in attachments.withIndex()) {
            _sendPreparation.value = SendPrepState(
                message = "正在处理图片 ${index + 1}/${attachments.size}…",
                current = index + 1,
                total = attachments.size
            )
            val loaded = AndroidImageCodec.loadForModel(ref.localPath, ref.fileName)
            if (loaded == null) {
                return PrepOutcome.Blocked(
                    BlockKind.IMAGE_ERROR,
                    "图片「${ref.fileName}」无法读取（格式不支持、文件损坏或超过 12MB 限制），请移除后重试。"
                )
            }
            taskImages.add(loaded)
        }

        return PrepOutcome.Ready(
            PreparedOutgoing(
                assetsSnapshot = assetsSnapshot,
                attachments = attachments,
                images = taskImages,
                referenced = referenced,
                missingNames = missingNames,
                extraDirs = extraDirs
            )
        )
    }

    private suspend fun sendMessagePrepared(
        trimmed: String,
        prep: PreparedOutgoing,
        currentSettings: AppSettings,
        currentDevice: DeviceController
    ): StartResult {
        val assetsSnapshot = prep.assetsSnapshot
        val attachments = prep.attachments
        val referenced = prep.referenced
        val missingNames = prep.missingNames
        val taskImages = prep.images
        val extraDirs = prep.extraDirs

        val expandedTask = PromptBuilder.buildTaskText(
            userText = trimmed,
            assets = assetsSnapshot,
            attachments = attachments,
            referencedAssets = referenced,
            missingImageNames = missingNames
        )

        val existing = activeWorkConversationId?.let { id ->
            conversations.value.firstOrNull { it.id == id && it.mode == AssistantMode.WORK }
        }
        val history: List<ApiMessage> = existing?.messages?.let {
            PromptBuilder.historyFromMessages(it, assetsSnapshot)
        }.orEmpty()
        val lastAssistant = existing?.messages?.lastOrNull()
        val continuing = lastAssistant?.role == MessageRole.ASSISTANT && lastAssistant.status == MessageStatus.WAITING_USER

        val now = System.currentTimeMillis()
        val userMessage = ChatMessage(
            role = MessageRole.USER,
            content = trimmed,
            status = MessageStatus.DONE,
            isContinuation = continuing,
            attachments = attachments,
            referencedAssets = referenced,
            createdAt = now
        )
        val assistantMessage = ChatMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            status = MessageStatus.RUNNING,
            isContinuation = continuing,
            createdAt = now + 1
        )

        val titleSeed = trimmed.ifBlank { "图片任务" }
        val conversationId: String
        val initialConversation: Conversation
        if (existing != null) {
            conversationId = existing.id
            initialConversation = existing.copy(
                title = existing.title.ifBlank { titleFrom(titleSeed) },
                messages = existing.messages + userMessage + assistantMessage,
                updatedAt = now
            )
        } else {
            conversationId = UUID.randomUUID().toString()
            initialConversation = Conversation(
                id = conversationId,
                title = titleFrom(titleSeed),
                mode = AssistantMode.WORK,
                createdAt = now,
                updatedAt = now,
                messages = listOf(userMessage, assistantMessage)
            )
        }

        val run = ActiveRun(conversationId, assistantMessage.id, now)
        activeRun = run
        rememberActive(AssistantMode.WORK, conversationId)
        _activeConversationId.value = conversationId
        _taskState.value = TaskUiState(
            phase = TaskPhase.THINKING,
            conversationId = conversationId,
            activeMessageId = assistantMessage.id,
            currentStep = 0,
            maxSteps = currentSettings.maxSteps,
            statusText = if (taskImages.isNotEmpty()) "正在准备图片与手机屏幕…" else "正在准备手机屏幕…",
            steps = emptyList()
        )
        // 即使用户关闭了「后台常驻守护」，任务执行期间也要拉起前台服务与通知，任务结束后服务会自行退出
        KeepAliveManager.startGuardianService(appContext)

        val capturedHistory = history
        val capturedImages = taskImages.toList()
        val runContext = RunContext(
            assets = assetsSnapshot,
            dataDirectory = appContext.filesDir.absolutePath,
            extraImageDirectories = extraDirs,
            webTools = webTools,
            readClipboard = { AndroidClipboard.readText(appContext) },
            writeClipboard = { clipboardText -> AndroidClipboard.writeText(appContext, clipboardText) },
            imageLoader = { path -> AndroidImageCodec.loadForModel(path) }
        )
        // 挂到会话上的用户附图不再需要待发保护；启动任务后清理因 40 条上限被淘汰会话留下的孤立附件
        attachments.forEach { ref -> if (ref.source == "user") unprotectPendingPath(ref.localPath) }
        run.job = scope.launch(Dispatchers.Main.immediate) {
            // 先在内存中写入会话（StateFlow 立即更新，界面无闪烁），再持久化并执行任务
            try {
                chatStore.upsert(initialConversation)
            } catch (_: Throwable) {
                // 持久化失败不影响任务执行，内存中的会话仍然存在
            }
            withContext(Dispatchers.IO) {
                runCatching {
                    AttachmentCleanup.cleanupOrphans(
                        filesDir = appContext.filesDir,
                        conversations = chatStore.conversations.value,
                        protectedPaths = pendingPathsSnapshot(),
                        cleanupStaged = false
                    )
                }
                executeRun(
                    run = run,
                    task = expandedTask,
                    taskImages = capturedImages,
                    runContext = runContext,
                    runSettings = currentSettings,
                    history = capturedHistory,
                    runDevice = currentDevice,
                    continuing = continuing
                )
            }
        }
        return StartResult.Started
    }

    private suspend fun executeRun(
        run: ActiveRun,
        task: String,
        taskImages: List<LlmImage>,
        runContext: RunContext,
        runSettings: AppSettings,
        history: List<ApiMessage>,
        runDevice: DeviceController,
        continuing: Boolean
    ) {
        var finalStatus = MessageStatus.ERROR
        var finalContent = "任务执行失败。"

        try {
            val engineControl = object : EngineControl {
                override suspend fun awaitResume() {
                    val deferred = run.resumeDeferred
                    if (run.paused && deferred != null) deferred.await()
                }

                override suspend fun pauseForStagnation(streak: Int, stepNo: Int) {
                    synchronized(this@AppController) {
                        if (run.finalized || run.paused) return
                        run.paused = true
                        run.pauseReason = "连续 $streak 步界面没有变化，已自动暂停。请确认是否继续，或在输入框补充指令。"
                        run.resumeDeferred = CompletableDeferred()
                        _taskState.value = _taskState.value.copy(
                            phase = TaskPhase.PAUSED,
                            statusText = run.pauseReason ?: "任务已暂停",
                            pauseReason = run.pauseReason,
                            pendingConfirmation = null,
                            steps = run.steps.toList(),
                            usage = run.usageSnapshot()
                        )
                    }
                    scheduleCheckpoint(run, force = true)
                }

                override fun consumeSteeringInstruction(): String? = run.steeringQueue.poll()
            }

            val rawLlm = llmFactory()
            val engineLlm = if (runSettings.autoFailover) {
                createFailoverLlm(run, rawLlm, runSettings)
            } else {
                rawLlm
            }

            val listener = object : EngineListener {
                override fun onPhase(phase: TaskPhase, statusText: String, currentStep: Int, maxSteps: Int) {
                    if (activeRun !== run || run.paused) return
                    val previous = _taskState.value
                    val pending = if (phase == TaskPhase.WAITING_CONFIRM) previous.pendingConfirmation else null
                    _taskState.update { state ->
                        state.copy(
                            phase = phase,
                            conversationId = run.conversationId,
                            activeMessageId = run.assistantMessageId,
                            currentStep = currentStep.coerceAtLeast(0),
                            maxSteps = maxSteps.coerceAtLeast(0),
                            statusText = statusText,
                            pendingConfirmation = pending,
                            steps = run.steps.toList(),
                            usage = run.usageSnapshot(),
                            pauseReason = null,
                            notice = run.noticeText
                        )
                    }
                }

                override fun onStep(step: AgentStep) {
                    run.steps.add(step)
                    if (activeRun !== run) return
                    _taskState.update { state ->
                        if (state.conversationId != run.conversationId) state
                        else state.copy(steps = run.steps.toList(), usage = run.usageSnapshot())
                    }
                    scheduleCheckpoint(run)
                }

                override fun onUsage(usage: TokenUsage, latencyMs: Long) {
                    if (activeRun !== run) return
                    run.apiCalls += 1
                    run.promptTokens += usage.promptTokens.coerceAtLeast(0L)
                    run.completionTokens += usage.completionTokens.coerceAtLeast(0L)
                    run.totalTokens += usage.effectiveTotal.coerceAtLeast(0L)
                    run.modelElapsedMs += latencyMs.coerceAtLeast(0L)
                    _taskState.update { state ->
                        if (state.conversationId != run.conversationId) state
                        else state.copy(usage = run.usageSnapshot())
                    }
                    val slot = settingsStore.settings.value.safeActiveSlot
                    scope.launch {
                        runCatching { usageStore.record(slot, usage, latencyMs) }
                    }
                }

                override fun onNotice(text: String) {
                    if (text.isNotBlank()) run.notices.add(text)
                }

                override fun onVisionUnsupported() {
                    // 持久化关闭视觉模式：下次任务直接用纯控件树，不必再等一次 400 才降级
                    val current = settingsStore.settings.value
                    if (current.visionEnabled) {
                        runCatching {
                            settingsStore.update(current.withActiveProfile { it.copy(visionEnabled = false) })
                        }
                    }
                }

                override suspend fun requestConfirmation(request: PendingConfirmation): Boolean {
                    if (activeRun !== run) return false
                    val deferred = CompletableDeferred<Boolean>()
                    run.pendingConfirmation = deferred
                    _taskState.update { state ->
                        state.copy(
                            phase = TaskPhase.WAITING_CONFIRM,
                            pendingConfirmation = request,
                            statusText = "等待你的确认：${request.actionSummary}",
                            steps = run.steps.toList(),
                            usage = run.usageSnapshot()
                        )
                    }
                    scheduleCheckpoint(run, force = true)
                    NotificationHelper.cancelTaskAlert(appContext)
                    if (shouldAlertExternally()) {
                        NotificationHelper.showConfirmationAlert(appContext, request)
                    }
                    return try {
                        deferred.await()
                    } finally {
                        if (run.pendingConfirmation === deferred) run.pendingConfirmation = null
                        NotificationHelper.cancelTaskAlert(appContext)
                    }
                }
            }

            val engine = AgentEngine(
                llm = engineLlm,
                device = runDevice,
                sleeper = { delay(it) },
                control = engineControl
            )
            val outcome = engine.run(
                RunParams(
                    task = task,
                    settings = runSettings,
                    history = history,
                    pressHomeAtStart = !continuing && runSettings.returnHomeBeforeTask,
                    taskImages = taskImages,
                    context = runContext
                ),
                listener
            )
            when (outcome) {
                is RunResult.Finished -> {
                    finalStatus = MessageStatus.DONE
                    finalContent = outcome.message
                }
                is RunResult.AskUser -> {
                    finalStatus = MessageStatus.WAITING_USER
                    finalContent = outcome.question.ifBlank { "需要你补充信息后继续。" }
                }
                is RunResult.Stopped -> {
                    finalStatus = MessageStatus.STOPPED
                    finalContent = run.stopReason?.takeIf { it.isNotBlank() }
                        ?: outcome.reason.ifBlank { "任务已停止。" }
                }
                is RunResult.Failed -> {
                    finalStatus = MessageStatus.ERROR
                    finalContent = run.stopReason?.takeIf { it.isNotBlank() }
                        ?: outcome.message.ifBlank { "任务执行失败。" }
                }
            }
        } catch (e: CancellationException) {
            finalStatus = MessageStatus.STOPPED
            finalContent = run.stopReason?.takeIf { it.isNotBlank() } ?: "任务已停止。"
        } catch (t: Throwable) {
            finalStatus = MessageStatus.ERROR
            finalContent = run.stopReason?.takeIf { it.isNotBlank() }
                ?: "运行出错：${t.message ?: t.javaClass.simpleName}"
        }

        val meta = run.notices.joinToString("\n").trim().takeIf { it.isNotBlank() }
        withContext(NonCancellable) {
            finalizeRun(run, finalStatus, finalContent, meta)
        }
    }

    /**
     * 自动故障转移的公共实现（工作模式与对话模式共用）：
     * 当前接口 401/402/403/429 时按顺序尝试其它已配置接口，成功后把当前接口切过去并回调通知。
     */
    private suspend fun completeWithFailover(
        base: LlmClient,
        initial: AppSettings,
        messages: List<ApiMessage>,
        hasImages: Boolean,
        onSwitch: (from: AppSettings, to: AppSettings, notice: String) -> Unit
    ): Pair<LlmCompletion, AppSettings> {
        try {
            return base.completeDetailed(initial, messages) to initial
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (!initial.autoFailover || !ProfileFailover.isEligible(e)) throw e
            val candidates = ProfileFailover.candidateSlots(initial)
            if (candidates.isEmpty()) throw e
            val fromSlot = initial.safeActiveSlot
            val fromLabel = initial.profile(fromSlot).displayName(fromSlot)
            var lastError: ApiException = e
            for (slot in candidates) {
                val next = ProfileFailover.switchTo(initial, slot)
                if (hasImages && !next.visionEnabled) continue
                try {
                    val completion = base.completeDetailed(next, messages)
                    settingsStore.update(next)
                    val toLabel = next.profile(slot).displayName(slot)
                    val notice = "接口「$fromLabel」不可用（${e.friendlyMessage().take(70)}），已自动切换到「$toLabel」并继续当前请求。"
                    onSwitch(initial, next, notice)
                    return completion to next
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: ApiException) {
                    lastError = t
                    if (!ProfileFailover.isEligible(t)) throw t
                }
            }
            throw lastError
        }
    }

    /** 工作模式的故障转移包装：保持原 LlmClient 接口，把切换提醒写入任务通知与消息备注。 */
    private fun createFailoverLlm(run: ActiveRun, base: LlmClient, initial: AppSettings): LlmClient =
        object : LlmClient {
            private var current: AppSettings = initial

            override suspend fun complete(settings: AppSettings, messages: List<ApiMessage>): String =
                completeDetailed(settings, messages).content

            override suspend fun completeDetailed(
                settings: AppSettings,
                messages: List<ApiMessage>
            ): LlmCompletion {
                val hasImages = messages.any { msg ->
                    !msg.imageBase64.isNullOrBlank() || msg.images.isNotEmpty()
                }
                val (completion, _) = completeWithFailover(
                    base = base,
                    initial = current,
                    messages = messages,
                    hasImages = hasImages
                ) { _, to, notice ->
                    current = to
                    run.notices.add(notice)
                    run.noticeText = notice
                    _taskState.update { state ->
                        if (state.conversationId == run.conversationId) state.copy(notice = notice)
                        else state
                    }
                }
                return completion
            }
        }

    private suspend fun finalizeRun(
        run: ActiveRun,
        status: MessageStatus,
        content: String,
        meta: String?
    ) {
        run.finalized = true
        run.paused = false
        run.resumeDeferred?.complete(Unit)
        run.resumeDeferred = null
        NotificationHelper.cancelTaskAlert(appContext)
        val stepsSnapshot = run.steps.toList()
        val usageSnapshot = run.usageSnapshot()
        val now = System.currentTimeMillis()
        try {
            chatStore.mutate { list ->
                list.map { conversation ->
                    if (conversation.id != run.conversationId) {
                        conversation
                    } else {
                        var found = false
                        val updatedMessages = conversation.messages.map { message ->
                            if (message.id == run.assistantMessageId) {
                                found = true
                                message.copy(
                                    content = content,
                                    steps = stepsSnapshot,
                                    status = status,
                                    meta = meta,
                                    usage = usageSnapshot.takeIf { !it.isEmpty }
                                )
                            } else {
                                message
                            }
                        }
                        val finalMessages = if (found) {
                            updatedMessages
                        } else {
                            updatedMessages + ChatMessage(
                                id = run.assistantMessageId,
                                role = MessageRole.ASSISTANT,
                                content = content,
                                steps = stepsSnapshot,
                                status = status,
                                meta = meta,
                                usage = usageSnapshot.takeIf { !it.isEmpty },
                                createdAt = run.startedAt
                            )
                        }
                        conversation.copy(messages = finalMessages, updatedAt = now)
                    }
                }
            }
        } catch (_: Throwable) {
            // 持久化异常不应让任务收尾卡住
        }

        if (shouldAlertExternally()) {
            val title = when (status) {
                MessageStatus.DONE -> "任务已完成"
                MessageStatus.WAITING_USER -> "任务需要你补充信息"
                MessageStatus.STOPPED -> "任务已停止"
                else -> "任务执行失败"
            }
            val body = content.trim().ifBlank { meta ?: "点按回到 NovaPilot 查看详情" }
            NotificationHelper.showTaskResult(appContext, title, body.take(220), status == MessageStatus.DONE)
        }

        if (activeRun === run) {
            activeRun = null
            run.pendingConfirmation = null
            _taskState.value = TaskUiState()
        }
    }

    /** 每步 checkpoint 的节流间隔：最多丢失最近约 3 秒的步骤记录。 */
    private fun scheduleCheckpoint(run: ActiveRun, force: Boolean = false) {
        if (run.finalized) return
        val now = System.currentTimeMillis()
        if (!force && now - run.lastCheckpointAt < CHECKPOINT_INTERVAL_MS) return
        if (!run.checkpointRunning.compareAndSet(false, true)) return
        run.lastCheckpointAt = now
        scope.launch {
            try {
                if (run.finalized || activeRun !== run) return@launch
                val snapshot = run.steps.toList()
                chatStore.mutate { list ->
                    if (run.finalized) {
                        list
                    } else {
                        list.map { conversation ->
                            if (conversation.id != run.conversationId) {
                                conversation
                            } else {
                                conversation.copy(
                                    messages = conversation.messages.map { message ->
                                        if (message.id == run.assistantMessageId &&
                                            message.status == MessageStatus.RUNNING
                                        ) {
                                            message.copy(steps = snapshot)
                                        } else {
                                            message
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                // 检查点写入失败不影响任务继续；收尾时仍会完整保存
            } finally {
                run.checkpointRunning.set(false)
            }
        }
    }

    @Synchronized
    private fun pauseRun(run: ActiveRun, reason: String): Boolean {
        if (run.finalized || run.paused) return false
        if (run.pendingConfirmation != null || _taskState.value.phase == TaskPhase.WAITING_CONFIRM) return false
        run.paused = true
        run.pauseReason = reason
        run.resumeDeferred = CompletableDeferred()
        _taskState.value = _taskState.value.copy(
            phase = TaskPhase.PAUSED,
            statusText = reason,
            pauseReason = reason,
            pendingConfirmation = null,
            steps = run.steps.toList(),
            usage = run.usageSnapshot()
        )
        scheduleCheckpoint(run, force = true)
        return true
    }

    @Synchronized
    private fun resumeRun(run: ActiveRun, instruction: String?): Boolean {
        if (run.finalized || !run.paused) return false
        val extra = instruction?.trim()?.takeIf { it.isNotEmpty() }
        if (extra != null) run.steeringQueue.add(extra.take(1200))
        val deferred = run.resumeDeferred
        run.resumeDeferred = null
        run.paused = false
        run.pauseReason = null
        _taskState.value = _taskState.value.copy(
            phase = TaskPhase.THINKING,
            statusText = if (extra != null) "已继续执行，并带入你的补充指令…" else "已继续执行…",
            pauseReason = null,
            steps = run.steps.toList(),
            usage = run.usageSnapshot()
        )
        deferred?.complete(Unit)
        return true
    }

    /** 悬浮胶囊、通知栏或聊天页的暂停/继续按钮入口。 */
    fun togglePauseCurrentTask() {
        val run = activeRun ?: return
        if (run.paused) {
            resumeRun(run, null)
        } else {
            pauseRun(run, "已暂停，点「继续」接着执行；也可以在输入框补充指令后继续。")
        }
    }

    fun pauseCurrentTask(): Boolean {
        val run = activeRun ?: return false
        return pauseRun(run, "已暂停，点「继续」接着执行；也可以在输入框补充指令后继续。")
    }

    fun resumeCurrentTask(instruction: String? = null): Boolean {
        val run = activeRun ?: return false
        return resumeRun(run, instruction)
    }

    fun resetUsage(slot: Int) {
        scope.launch { runCatching { usageStore.reset(slot) } }
    }

    fun stopCurrentTask(reason: String = "你已停止当前任务。") {
        val run = activeRun ?: return
        if (run.stopReason.isNullOrBlank()) {
            run.stopReason = reason.ifBlank { "你已停止当前任务。" }
        }
        run.job?.cancel()
    }

    fun resolveConfirmation(approved: Boolean) {
        val run = activeRun ?: return
        val deferred = run.pendingConfirmation ?: return
        if (deferred.isCompleted) return
        run.pendingConfirmation = null
        _taskState.update { state ->
            if (state.conversationId != run.conversationId) {
                state
            } else {
                state.copy(
                    pendingConfirmation = null,
                    phase = if (approved) TaskPhase.ACTING else TaskPhase.THINKING,
                    statusText = if (approved) "已允许，正在执行…" else "已拒绝，正在停止…",
                    steps = run.steps.toList()
                )
            }
        }
        NotificationHelper.cancelTaskAlert(appContext)
        deferred.complete(approved)
    }

    // endregion

    /** 按资源库名称长度从长到短匹配 @名称，并遵守 @ 后的词边界，避免误匹配前缀。 */
    private fun resolveReferencedAssets(text: String, assets: List<AssetItem>): List<AssetReference> {
        if (text.isBlank() || assets.isEmpty()) return emptyList()
        val result = LinkedHashMap<String, AssetReference>()
        val sorted = assets.filter { it.name.isNotBlank() }.sortedByDescending { it.name.length }
        for (asset in sorted) {
            val needle = "@${asset.name}"
            var searchFrom = 0
            while (searchFrom < text.length) {
                val index = text.indexOf(needle, searchFrom, ignoreCase = true)
                if (index < 0) break
                val end = index + needle.length
                val beforeOk = index == 0 || text[index - 1].let { it.isWhitespace() || it in "，。、；：！？,.;:!?()（）[]【】{}<>《》「」『』\"“”'‘’" }
                val afterOk = end >= text.length || text[end].let { ch ->
                    ch.isWhitespace() || ch in "，。、；：！？,.;:!?()（）[]【】{}<>《》「」『』\"“”'‘’"
                }
                if (beforeOk && afterOk) {
                    result.putIfAbsent(asset.id, AssetReference(id = asset.id, name = asset.name, kind = asset.kind))
                    break
                }
                searchFrom = index + 1
            }
        }
        return result.values.toList()
    }

    private fun imageDirectories(): List<String> {
        val dirs = LinkedHashSet<String>()
        runCatching { appContext.getExternalFilesDir(null)?.absolutePath }.getOrNull()
            ?.takeIf { it.isNotBlank() }?.let { dirs.add(it) }
        @Suppress("DEPRECATION")
        val publicDirs = listOf(
            Environment.DIRECTORY_PICTURES,
            Environment.DIRECTORY_DOWNLOADS,
            Environment.DIRECTORY_DOCUMENTS,
            Environment.DIRECTORY_DCIM
        )
        for (name in publicDirs) {
            runCatching {
                val dir = Environment.getExternalStoragePublicDirectory(name)
                if (dir != null) dirs.add(dir.absolutePath)
            }
        }
        return dirs.toList()
    }

    private fun titleFrom(text: String): String {
        val flat = text.replace(Regex("\\s+"), " ").trim()
        if (flat.isEmpty()) return "图片任务"
        return if (flat.length <= 20) flat else flat.take(20) + "…"
    }
}