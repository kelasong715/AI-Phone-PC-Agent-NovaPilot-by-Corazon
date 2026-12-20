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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.novapilot.agent.app.AppController
import com.novapilot.agent.core.AssetItem
import com.novapilot.agent.core.AssetKind
import com.novapilot.agent.data.AssetBackupResult
import com.novapilot.agent.data.AssetSaveResult
import com.novapilot.agent.data.AssetStore
import com.novapilot.agent.data.StageImageResult
import com.novapilot.agent.data.rememberThumbnailBitmap
import com.novapilot.agent.ui.components.GradientButton
import com.novapilot.agent.ui.components.GradientTitle
import com.novapilot.agent.ui.components.NovaCard
import com.novapilot.agent.ui.components.NovaTextField
import com.novapilot.agent.ui.components.OutlineButton
import com.novapilot.agent.ui.components.StatusPill
import com.novapilot.agent.ui.theme.NovaColors
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AssetsScreen(
    controller: AppController,
    assets: List<AssetItem>,
    taskActive: Boolean,
    showSnackbar: (String) -> Unit
) {
    var search by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("") }
    var backupBusy by remember { mutableStateOf(false) }
    val busy = taskActive || backupBusy
    var editorOpen by remember { mutableStateOf(false) }
    var editingAsset by remember { mutableStateOf<AssetItem?>(null) }
    var editorKind by remember { mutableStateOf(AssetKind.TEXT) }
    var draftName by remember { mutableStateOf("") }
    var draftCategory by remember { mutableStateOf("") }
    var draftContent by remember { mutableStateOf("") }
    var originalImagePath by remember { mutableStateOf("") }
    var stagedImagePath by remember { mutableStateOf<String?>(null) }
    var editorError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<AssetItem?>(null) }
    val scope = rememberCoroutineScope()

    fun closeEditor() {
        if (saving) return
        controller.discardStagedImage(stagedImagePath)
        stagedImagePath = null
        editorOpen = false
        editorError = null
    }

    fun blockedByTask(): Boolean {
        if (backupBusy) {
            showSnackbar("正在处理资源库备份导入导出，请稍候…")
            return true
        }
        if (!taskActive) return false
        showSnackbar("任务执行中，暂不能修改资源库；请先停止或等任务结束。")
        return true
    }

    fun openNew(kind: AssetKind) {
        if (blockedByTask()) return
        editingAsset = null
        editorKind = kind
        draftName = ""
        draftCategory = ""
        draftContent = ""
        originalImagePath = ""
        stagedImagePath = null
        editorError = null
        editorOpen = true
    }

    fun openEdit(asset: AssetItem) {
        if (blockedByTask()) return
        editingAsset = asset
        editorKind = asset.kind
        draftName = asset.name
        draftCategory = asset.category
        draftContent = asset.content
        originalImagePath = asset.imagePath
        stagedImagePath = null
        editorError = null
        editorOpen = true
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        picking = false
        if (uri == null) return@rememberLauncherForActivityResult
        if (busy) {
            editorError = "任务执行或备份处理中，暂不能修改资源库；请稍候。"
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            when (val result = controller.stageAssetImage(uri)) {
                is StageImageResult.Success -> {
                    controller.discardStagedImage(stagedImagePath)
                    stagedImagePath = result.image.path
                    editorError = null
                }
                is StageImageResult.Error -> editorError = result.message
            }
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            backupBusy = true
            try {
                when (val result = controller.exportAssetsBackup(uri)) {
                    is AssetBackupResult.Exported -> {
                        val extra = if (result.skippedMissingImages > 0) {
                            "，跳过 ${result.skippedMissingImages} 项图片丢失的资源"
                        } else ""
                        showSnackbar("已导出 ${result.count} 项资源$extra")
                    }
                    is AssetBackupResult.Error -> showSnackbar(result.message)
                    else -> Unit
                }
            } finally {
                backupBusy = false
            }
        }
    }
    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            backupBusy = true
            try {
                when (val result = controller.importAssetsBackup(uri)) {
                    is AssetBackupResult.Imported -> {
                        val details = buildList {
                            if (result.skippedDuplicates > 0) add("跳过重名 ${result.skippedDuplicates} 项")
                            if (result.skippedInvalid > 0) add("跳过无效 ${result.skippedInvalid} 项")
                            if (result.skippedLimit > 0) add("超出 ${AssetStore.MAX_ASSETS} 项上限 ${result.skippedLimit} 项")
                        }.joinToString("，")
                        val suffix = if (details.isBlank()) "" else "（$details）"
                        showSnackbar(
                            if (result.imported > 0) "已导入 ${result.imported} 项资源$suffix"
                            else "没有导入新资源$suffix"
                        )
                    }
                    is AssetBackupResult.Error -> showSnackbar(result.message)
                    else -> Unit
                }
            } finally {
                backupBusy = false
            }
        }
    }

    val categories = remember(assets) {
        assets.map { it.category.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
    }
    LaunchedEffect(categories, selectedCategory) {
        if (selectedCategory.isNotEmpty() && selectedCategory !in categories) selectedCategory = ""
    }

    val filtered = remember(assets, search, selectedCategory) {
        val q = search.trim()
        assets.filter { asset ->
            (selectedCategory.isEmpty() || asset.category.trim() == selectedCategory) && (
                q.isEmpty() || asset.name.contains(q, ignoreCase = true) ||
                    asset.category.contains(q, ignoreCase = true) ||
                    asset.content.contains(q, ignoreCase = true)
                )
        }.sortedByDescending { it.updatedAt }
    }

    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GradientTitle("资源库", fontSize = 25)
                Spacer(Modifier.width(10.dp))
                StatusPill("${assets.size} 项", NovaColors.Cyan)
                Spacer(Modifier.weight(1f))
                Text(
                    text = "个人资产",
                    color = NovaColors.TextMuted,
                    fontSize = 11.5.sp
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "保存常用文本资料和图片素材。在对话输入框点书签按钮或输入 @名称 引用，发送时文本自动展开、图片随消息附带；模型也可以自己调用 use_asset 读取。",
                color = NovaColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
            Spacer(Modifier.height(10.dp))
            NovaTextField(
                value = search,
                onValueChange = { search = it },
                label = "搜索资源库",
                placeholder = "按名称、分类或正文内容搜索",
                singleLine = true
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlineButton(
                    text = "新建文本资源",
                    onClick = { openNew(AssetKind.TEXT) },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                    icon = Icons.Rounded.Add,
                    tint = NovaColors.Cyan,
                    borderColor = NovaColors.Cyan.copy(alpha = 0.45f),
                    height = 42.dp
                )
                OutlineButton(
                    text = "新建图片资源",
                    onClick = { openNew(AssetKind.IMAGE) },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                    icon = Icons.Rounded.AddPhotoAlternate,
                    tint = NovaColors.Violet,
                    borderColor = NovaColors.Violet.copy(alpha = 0.5f),
                    height = 42.dp
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlineButton(
                    text = if (backupBusy) "备份处理中…" else "导出备份 ZIP",
                    onClick = {
                        if (blockedByTask()) return@OutlineButton
                        if (assets.isEmpty()) {
                            showSnackbar("资源库还是空的，没有可导出的资源。")
                        } else if (!backupBusy) {
                            exportBackupLauncher.launch(backupFileName())
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !busy && assets.isNotEmpty(),
                    icon = Icons.Rounded.Download,
                    tint = NovaColors.TextSecondary,
                    borderColor = Color(0x33FFFFFF),
                    height = 36.dp
                )
                OutlineButton(
                    text = "导入备份 ZIP",
                    onClick = {
                        if (blockedByTask()) return@OutlineButton
                        if (!backupBusy) {
                            importBackupLauncher.launch(
                                arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
                            )
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                    icon = Icons.Rounded.Upload,
                    tint = NovaColors.Cyan,
                    borderColor = NovaColors.Cyan.copy(alpha = 0.35f),
                    height = 36.dp
                )
            }
            if (categories.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CategoryChip(
                        label = "全部 ${assets.size}",
                        selected = selectedCategory.isEmpty(),
                        onClick = { selectedCategory = "" }
                    )
                    categories.forEach { category ->
                        val count = assets.count { it.category.trim() == category }
                        CategoryChip(
                            label = "$category $count",
                            selected = selectedCategory == category,
                            onClick = { selectedCategory = if (selectedCategory == category) "" else category }
                        )
                    }
                }
            }
        }

        if (assets.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                NovaCard(contentPadding = PaddingValues(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Folder,
                            contentDescription = null,
                            tint = NovaColors.Cyan,
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("资源库还是空的", color = NovaColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "点上方「新建文本资源」或「新建图片资源」添加第一项。添加后在对话里输入 @名称 就能引用，例如：@周报模板 帮我补全本周内容。",
                                color = NovaColors.TextSecondary,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp
                            )
                        }
                    }
                }
            }
        } else if (filtered.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(20.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = when {
                            selectedCategory.isNotEmpty() && search.trim().isEmpty() ->
                                "分类「$selectedCategory」下还没有资源"
                            selectedCategory.isNotEmpty() ->
                                "分类「$selectedCategory」下没有匹配「${search.trim()}」的资源"
                            else -> "没有匹配「${search.trim()}」的资源"
                        },
                        color = NovaColors.TextSecondary,
                        fontSize = 13.5.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = {
                        search = ""
                        selectedCategory = ""
                    }) {
                        Text("清除筛选", color = NovaColors.Cyan, fontSize = 12.5.sp)
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                items(filtered, key = { it.id }) { asset ->
                    AssetCard(
                        asset = asset,
                        taskActive = busy,
                        onClick = { openEdit(asset) },
                        onDelete = {
                            if (!blockedByTask()) deleteTarget = asset
                        }
                    )
                }
            }
        }
    }

    if (editorOpen) {
        val previewPath = stagedImagePath ?: originalImagePath.takeIf { editorKind == AssetKind.IMAGE && it.isNotBlank() }
        Dialog(onDismissRequest = { closeEditor() }) {
            val shape = RoundedCornerShape(22.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth(0.95f)
                    .heightIn(max = 700.dp)
                    .clip(shape)
                    .background(Color(0xFF0F192E))
                    .border(
                        1.dp,
                        Brush.linearGradient(listOf(Color(0x665FE8FF), Color(0x338B7CFF))),
                        shape
                    )
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GradientTitle(
                        text = if (editingAsset == null) "新建${editorKind.label}资源" else "编辑${editorKind.label}资源",
                        fontSize = 20
                    )
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { closeEditor() }, enabled = !saving, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = NovaColors.TextSecondary)
                    }
                }
                Spacer(Modifier.height(4.dp))
                NovaTextField(
                    value = draftName,
                    onValueChange = { draftName = it.take(AssetItem.MAX_NAME_CHARS) },
                    label = "资源名称 *",
                    placeholder = "例如：周报模板",
                    supportingText = "${draftName.length}/${AssetItem.MAX_NAME_CHARS} · 对话中用 @${draftName.trim().ifBlank { "名称" }} 引用",
                    enabled = !saving,
                    isError = editorError != null && draftName.isBlank()
                )
                Spacer(Modifier.height(8.dp))
                NovaTextField(
                    value = draftCategory,
                    onValueChange = { draftCategory = it.take(AssetItem.MAX_CATEGORY_CHARS) },
                    label = "分类（可选）",
                    placeholder = "例如：工作、学习、提示词",
                    supportingText = "${draftCategory.length}/${AssetItem.MAX_CATEGORY_CHARS}",
                    enabled = !saving
                )
                Spacer(Modifier.height(10.dp))

                if (editorKind == AssetKind.TEXT) {
                    Text(
                        text = "正文内容 *（最多 ${AssetItem.MAX_CONTENT_CHARS} 字）",
                        color = NovaColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(5.dp))
                    val textShape = RoundedCornerShape(14.dp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 168.dp, max = 280.dp)
                            .clip(textShape)
                            .background(NovaColors.InputBg)
                            .border(1.dp, Color(0x33FFFFFF), textShape)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        BasicTextField(
                            value = draftContent,
                            onValueChange = { draftContent = it.take(AssetItem.MAX_CONTENT_CHARS) },
                            enabled = !saving,
                            textStyle = TextStyle(color = NovaColors.TextPrimary, fontSize = 14.sp, lineHeight = 20.sp),
                            cursorBrush = SolidColor(NovaColors.Cyan),
                            modifier = Modifier.fillMaxWidth(),
                            decorationBox = { inner ->
                                Box {
                                    if (draftContent.isEmpty()) {
                                        Text(
                                            text = "把常用资料、模板、提示词或背景说明写在这里；对话引用时会把内容展开给模型。",
                                            color = NovaColors.TextMuted,
                                            fontSize = 13.sp,
                                            lineHeight = 19.sp
                                        )
                                    }
                                    inner()
                                }
                            }
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${draftContent.length}/${AssetItem.MAX_CONTENT_CHARS}",
                        color = NovaColors.TextMuted,
                        fontSize = 10.5.sp,
                        modifier = Modifier.align(Alignment.End)
                    )
                } else {
                    Text(
                        text = "图片素材 *（支持 png/jpg/webp/bmp/gif，以及 Android 9+ 的 heic/heif，最大 12MB）",
                        color = NovaColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(5.dp))
                    val imageShape = RoundedCornerShape(14.dp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(158.dp)
                            .clip(imageShape)
                            .background(NovaColors.InputBg)
                            .border(1.dp, Color(0x335FE8FF), imageShape)
                            .padding(6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val previewBitmap by rememberThumbnailBitmap(previewPath?.takeIf { it.isNotBlank() }, 640)
                        if (previewBitmap != null) {
                            Image(
                                bitmap = previewBitmap!!.asImageBitmap(),
                                contentDescription = "图片资源预览",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    imageVector = Icons.Rounded.Image,
                                    contentDescription = null,
                                    tint = NovaColors.TextMuted,
                                    modifier = Modifier.size(34.dp)
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = if (previewPath.isNullOrBlank()) "还没有选择图片" else "图片加载中或无法预览",
                                    color = NovaColors.TextMuted,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(7.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlineButton(
                            text = if (previewPath.isNullOrBlank()) "选择图片…" else "更换图片…",
                            onClick = {
                                if (busy) {
                                    editorError = "任务执行或备份处理中，暂不能修改资源库；请稍候。"
                                } else if (!picking && !saving) {
                                    picking = true
                                    imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                }
                            },
                            enabled = !saving && !picking,
                            icon = Icons.Rounded.AddPhotoAlternate,
                            tint = NovaColors.Cyan,
                            borderColor = NovaColors.Cyan.copy(alpha = 0.45f),
                            height = 40.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = when {
                                picking -> "正在打开相册…"
                                stagedImagePath != null -> "已选择新图片，保存后生效"
                                previewPath.isNullOrBlank() -> "点击从相册选择一张图片"
                                else -> "可重新选择替换原图片"
                            },
                            color = NovaColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 2,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    NovaTextField(
                        value = draftContent,
                        onValueChange = { draftContent = it.take(AssetItem.MAX_CONTENT_CHARS) },
                        label = "图片说明 / 备注（可选）",
                        placeholder = "例如：这张图是首页设计稿，按钮在右下角",
                        singleLine = false,
                        maxLines = 3,
                        supportingText = "说明会随图片目录一起给模型参考，方便它理解图片用途",
                        enabled = !saving,
                        minHeight = 78.dp
                    )
                }

                editorError?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = message,
                        color = NovaColors.Danger,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlineButton(
                        text = "取消",
                        onClick = { closeEditor() },
                        modifier = Modifier.weight(1f),
                        enabled = !saving,
                        height = 46.dp
                    )
                    GradientButton(
                        text = if (saving) "保存中…" else "保存资源",
                        onClick = {
                            if (saving) return@GradientButton
                            if (busy) {
                                editorError = "任务执行或备份处理中，暂不能修改资源库；请稍候。"
                                return@GradientButton
                            }
                            val base = editingAsset
                            val draft = AssetItem(
                                id = base?.id ?: AssetItem().id,
                                name = draftName,
                                category = draftCategory,
                                kind = editorKind,
                                content = draftContent,
                                imagePath = originalImagePath,
                                createdAt = base?.createdAt ?: 0L,
                                updatedAt = 0L
                            )
                            scope.launch {
                                saving = true
                                editorError = null
                                val result = controller.saveAsset(draft, stagedImagePath)
                                saving = false
                                when (result) {
                                    is AssetSaveResult.Saved -> {
                                        stagedImagePath = null
                                        editorOpen = false
                                        showSnackbar("已保存资源「${result.asset.name}」")
                                    }
                                    is AssetSaveResult.Error -> editorError = result.message
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                        enabled = !saving,
                        height = 46.dp
                    )
                }
            }
        }
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = Color(0xFF111B30),
            title = {
                Text("删除资源「${target.name}」？", color = NovaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            },
            text = {
                Text(
                    text = if (target.kind == AssetKind.IMAGE) {
                        "这项资源及其图片副本会被永久删除，无法恢复。已经发送过的对话附件不受影响。"
                    } else {
                        "删除后，对话里再输入 @${target.name} 将找不到该资源，且无法恢复。"
                    },
                    color = NovaColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val id = target.id
                    deleteTarget = null
                    scope.launch {
                        val ok = controller.deleteAsset(id)
                        showSnackbar(if (ok) "已删除资源「${target.name}」" else "删除失败，或任务执行中暂时不能修改资源库。")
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
}

private fun backupFileName(): String =
    "NovaPilot-资源库备份-${SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())}.zip"

@Composable
private fun CategoryChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(999.dp)
    Text(
        text = label,
        color = if (selected) NovaColors.Cyan else NovaColors.TextSecondary,
        fontSize = 11.5.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        modifier = Modifier
            .clip(shape)
            .background(if (selected) NovaColors.Cyan.copy(alpha = 0.16f) else Color(0x12FFFFFF))
            .border(
                1.dp,
                if (selected) NovaColors.Cyan.copy(alpha = 0.55f) else Color(0x22FFFFFF),
                shape
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.dp)
    )
}

@Composable
private fun AssetCard(
    asset: AssetItem,
    taskActive: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    NovaCard(
        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 11.dp),
        onClick = onClick
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusPill(
                text = asset.kind.label,
                color = if (asset.kind == AssetKind.IMAGE) NovaColors.Cyan else NovaColors.Violet,
                showDot = false
            )
            if (asset.category.isNotBlank()) {
                Spacer(Modifier.width(6.dp))
                Text(
                    text = asset.category,
                    color = NovaColors.TextMuted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = formatTime(asset.updatedAt),
                color = NovaColors.TextMuted,
                fontSize = 10.sp
            )
            Spacer(Modifier.width(2.dp))
            IconButton(
                onClick = onDelete,
                enabled = !taskActive,
                modifier = Modifier
                    .size(30.dp)
                    .alpha(if (taskActive) 0.4f else 1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "删除资源 ${asset.name}",
                    tint = NovaColors.Danger.copy(alpha = 0.86f),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        Spacer(Modifier.height(5.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (asset.kind == AssetKind.IMAGE) {
                Box(
                    modifier = Modifier
                        .size(66.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(Color(0xFF14213D))
                        .border(1.dp, Color(0x335FE8FF), RoundedCornerShape(11.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    val thumbnail by rememberThumbnailBitmap(
                        asset.imagePath.takeIf { it.isNotBlank() },
                        180
                    )
                    if (thumbnail != null) {
                        Image(
                            bitmap = thumbnail!!.asImageBitmap(),
                            contentDescription = "资源图片 ${asset.name}",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Image,
                            contentDescription = null,
                            tint = NovaColors.TextMuted,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
                Spacer(Modifier.width(11.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = asset.name,
                    color = NovaColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = asset.preview(asset.previewLength()),
                    color = NovaColors.TextSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    maxLines = if (asset.kind == AssetKind.IMAGE) 2 else 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun AssetItem.previewLength(): Int = if (kind == AssetKind.IMAGE) 80 else 150

private fun formatTime(timestamp: Long): String {
    if (timestamp <= 0L) return ""
    return runCatching {
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))
    }.getOrDefault("")
}