package com.novapilot.agent.data

import android.content.Context
import android.util.Log
import com.novapilot.agent.core.AssetItem
import com.novapilot.agent.core.AssetKind
import com.novapilot.agent.core.ImageSupport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

sealed interface AssetSaveResult {
    data class Saved(val asset: AssetItem) : AssetSaveResult
    data class Error(val message: String) : AssetSaveResult
}

sealed interface AssetBackupResult {
    data class Exported(val count: Int, val skippedMissingImages: Int = 0) : AssetBackupResult
    data class Imported(
        val imported: Int,
        val skippedDuplicates: Int = 0,
        val skippedInvalid: Int = 0,
        val skippedLimit: Int = 0
    ) : AssetBackupResult
    data class Error(val message: String) : AssetBackupResult
}

/**
 * 个人资源库存储：assets.json（文本与元数据）+ assets/ 目录（图片素材副本）。
 * 纯本地文件读写，与 Windows v1.1.0 的 AssetStore 对齐（最多 200 项，名称/分类/正文长度限制）。
 */
class AssetStore(
    private val file: File,
    private val assetsDir: File,
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    private val _assets = MutableStateFlow(loadFromFile())
    val assets: StateFlow<List<AssetItem>> = _assets.asStateFlow()

    fun snapshot(): List<AssetItem> = _assets.value

    @Synchronized
    fun upsert(draft: AssetItem, imageSourceFile: File? = null): AssetSaveResult {
        val current = _assets.value
        val existing = current.firstOrNull { it.id == draft.id }
        val name = draft.name.trim()
        if (name.isBlank()) return AssetSaveResult.Error("请填写资源名称。")
        if (name.length > AssetItem.MAX_NAME_CHARS) {
            return AssetSaveResult.Error("资源名称最多 ${AssetItem.MAX_NAME_CHARS} 字。")
        }
        val category = draft.category.trim()
        if (category.length > AssetItem.MAX_CATEGORY_CHARS) {
            return AssetSaveResult.Error("分类最多 ${AssetItem.MAX_CATEGORY_CHARS} 字。")
        }
        val content = draft.content.trim()
        if (content.length > AssetItem.MAX_CONTENT_CHARS) {
            return AssetSaveResult.Error("正文内容最多 ${AssetItem.MAX_CONTENT_CHARS} 字（当前 ${content.length} 字）。")
        }
        val newId = draft.id.ifBlank { UUID.randomUUID().toString() }
        val isNew = existing == null
        if (isNew && current.size >= MAX_ASSETS) {
            return AssetSaveResult.Error("资源库最多保存 $MAX_ASSETS 项，请先删除不用的资源。")
        }
        if (current.any { it.id != newId && it.name.equals(name, ignoreCase = true) }) {
            return AssetSaveResult.Error("已存在同名资源「$name」，请换一个名称。")
        }

        val timestamp = now()
        val oldImagePath = existing?.imagePath.orEmpty()
        var importedImage: File? = null
        val finalKind = draft.kind
        var finalImagePath = ""
        val finalContent = content

        if (finalKind == AssetKind.IMAGE) {
            if (imageSourceFile != null) {
                val importOutcome = importImage(imageSourceFile)
                if (importOutcome.file == null) {
                    return AssetSaveResult.Error(importOutcome.error ?: "导入图片失败。")
                }
                importedImage = importOutcome.file
                finalImagePath = importOutcome.file.absolutePath
            } else {
                val candidate = draft.imagePath.trim().ifBlank { oldImagePath }
                if (candidate.isBlank()) {
                    return AssetSaveResult.Error("请为图片资源选择一张图片。")
                }
                if (!File(candidate).isFile) {
                    return AssetSaveResult.Error("原图片文件已不存在，请重新选择一张图片。")
                }
                finalImagePath = candidate
            }
        } else if (draft.content.trim().isEmpty()) {
            return AssetSaveResult.Error("请填写文本资源的正文内容。")
        }

        val saved = AssetItem(
            id = newId,
            name = name,
            category = category,
            kind = finalKind,
            content = finalContent,
            imagePath = finalImagePath,
            createdAt = existing?.createdAt ?: timestamp,
            updatedAt = timestamp
        )
        val next = (current.filterNot { it.id == newId } + saved).sortedByDescending { it.updatedAt }
        if (!persist(next)) {
            importedImage?.let { deleteOwnedFile(it) }
            return AssetSaveResult.Error("保存资源库失败，请检查存储空间后重试。")
        }
        _assets.value = next
        // 保存成功后再清理被替换的旧图片副本
        if (oldImagePath.isNotBlank() && oldImagePath != saved.imagePath) {
            val old = File(oldImagePath)
            if (old.absolutePath != importedImage?.absolutePath) deleteOwnedFile(old)
        }
        return AssetSaveResult.Saved(saved)
    }

    @Synchronized
    fun delete(assetId: String): Boolean {
        val current = _assets.value
        val target = current.firstOrNull { it.id == assetId } ?: return false
        val next = current.filterNot { it.id == assetId }
        if (!persist(next)) return false
        _assets.value = next
        if (target.imagePath.isNotBlank()) deleteOwnedFile(File(target.imagePath))
        return true
    }

    /** 把资源库及其图片导出为 ZIP（assets.json + images/），不含本机绝对路径。 */
    @Synchronized
    fun exportBackup(output: OutputStream): AssetBackupResult {
        val current = _assets.value.sortedByDescending { it.updatedAt }
        var exported = 0
        var skippedMissingImages = 0
        return try {
            ZipOutputStream(output).use { zip ->
                val assetsArray = JSONArray()
                current.forEach { asset ->
                    var imageEntry: String? = null
                    var imageBytes: ByteArray? = null
                    if (asset.kind == AssetKind.IMAGE) {
                        val source = asset.imagePath.takeIf { it.isNotBlank() }?.let { File(it) }
                        if (source == null || validateSource(source) != null) {
                            skippedMissingImages++
                            return@forEach
                        }
                        val ext = ImageSupport.extensionForMime(ImageSupport.mimeForPath(source.name)).ifBlank { "jpg" }
                        imageEntry = "images/img_${exported + 1}.$ext"
                        imageBytes = source.readBytes()
                    }
                    val obj = JSONObject()
                        .put("id", asset.id)
                        .put("name", asset.name)
                        .put("category", asset.category)
                        .put("kind", asset.kind.name)
                        .put("content", asset.content)
                        .put("createdAt", asset.createdAt)
                        .put("updatedAt", asset.updatedAt)
                    if (imageEntry != null) obj.put("imageEntry", imageEntry)
                    assetsArray.put(obj)
                    if (imageEntry != null && imageBytes != null) {
                        zip.putNextEntry(ZipEntry(imageEntry))
                        zip.write(imageBytes)
                        zip.closeEntry()
                    }
                    exported++
                }
                val root = JSONObject()
                    .put("version", BACKUP_VERSION)
                    .put("exportedAt", now())
                    .put("assets", assetsArray)
                zip.putNextEntry(ZipEntry(BACKUP_JSON_ENTRY))
                zip.write(root.toString().toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                zip.finish()
            }
            AssetBackupResult.Exported(exported, skippedMissingImages)
        } catch (t: Throwable) {
            AssetBackupResult.Error("导出资源库失败：${t.message ?: t.javaClass.simpleName}")
        }
    }

    /**
     * 从备份 ZIP 合并导入资源：重名资源跳过并计数，不覆盖现有资源；单次导入总量仍受 200 项上限约束。
     * 校验条目路径与大小，防止路径穿越与压缩炸弹。
     */
    @Synchronized
    fun importBackup(input: InputStream): AssetBackupResult {
        val tempDir = File(file.parentFile ?: File("."), "backup_import_${UUID.randomUUID().toString().replace("-", "")}")
        try {
            if (!tempDir.mkdirs()) return AssetBackupResult.Error("导入资源库失败：无法创建临时目录。")
            val imagesDir = File(tempDir, "images").apply { mkdirs() }
            var manifestJson: String? = null
            var totalImagesBytes = 0L
            var entriesSeen = 0
            val extracted = HashMap<String, File>()
            ZipInputStream(BufferedInputStream(input)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entriesSeen++
                    if (entriesSeen > MAX_BACKUP_ENTRIES) {
                        return AssetBackupResult.Error("备份文件条目过多，已停止导入。")
                    }
                    if (entry.isDirectory) continue
                    val rawName = entry.name
                    if (!isSafeBackupEntryName(rawName)) {
                        return AssetBackupResult.Error("备份文件包含不安全的路径，已拒绝导入。")
                    }
                    val normalized = rawName.replace('\\', '/')
                    if (normalized == BACKUP_JSON_ENTRY) {
                        val bytes = readLimited(zip, MAX_BACKUP_JSON_BYTES)
                            ?: return AssetBackupResult.Error("备份说明文件过大或读取失败。")
                        manifestJson = bytes.toString(Charsets.UTF_8)
                    } else if (normalized.startsWith("$BACKUP_IMAGES_DIR/")) {
                        val fileName = normalized.removePrefix("$BACKUP_IMAGES_DIR/")
                        if (fileName.contains('/') || fileName.isBlank() || fileName.startsWith(".")) {
                            return AssetBackupResult.Error("备份文件包含不安全的图片路径，已拒绝导入。")
                        }
                        val target = File(imagesDir, fileName)
                        val out = target.outputStream()
                        val buffer = ByteArray(16 * 1024)
                        var size = 0L
                        var overflow = false
                        try {
                            while (true) {
                                val read = zip.read(buffer)
                                if (read < 0) break
                                size += read
                                totalImagesBytes += read
                                if (size > ImageSupport.MAX_IMAGE_BYTES || totalImagesBytes > MAX_BACKUP_TOTAL_IMAGE_BYTES) {
                                    overflow = true
                                    break
                                }
                                out.write(buffer, 0, read)
                            }
                        } finally {
                            out.close()
                        }
                        if (overflow) {
                            target.delete()
                            return AssetBackupResult.Error("备份图片超过大小限制，已停止导入。")
                        }
                        extracted[normalized] = target
                    }
                    // 其他无关条目（如系统生成的说明文件）忽略
                }
            }
            val rawJson = manifestJson ?: return AssetBackupResult.Error("备份文件缺少 assets.json，可能不是有效的资源库备份。")
            val root = try {
                JSONObject(rawJson)
            } catch (_: JSONException) {
                return AssetBackupResult.Error("备份内容格式损坏，无法解析 assets.json。")
            }
            if (root.optInt("version", 0) != BACKUP_VERSION) {
                return AssetBackupResult.Error("不支持的备份版本，请使用当前版本导出的备份文件。")
            }
            val array = root.optJSONArray("assets")
                ?: return AssetBackupResult.Error("备份内容缺少 assets 列表。")

            val current = _assets.value.toMutableList()
            val usedIds = current.map { it.id }.toMutableSet()
            val usedNames = current.map { it.name.lowercase() }.toMutableSet()
            val newlyImportedImages = ArrayList<File>()
            val added = ArrayList<AssetItem>()
            var skippedDuplicates = 0
            var skippedInvalid = 0
            var skippedLimit = 0
            val timestamp = now()

            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i)
                if (obj == null) {
                    skippedInvalid++
                    continue
                }
                val rawName = obj.optString("name", "").trim()
                val rawCategory = obj.optString("category", "").trim()
                val rawKind = obj.optString("kind", "TEXT").uppercase()
                val rawContent = obj.optString("content", "").trim()
                val kind = runCatching { AssetKind.valueOf(rawKind) }.getOrNull()
                if (rawName.isEmpty() || rawName.length > AssetItem.MAX_NAME_CHARS ||
                    rawCategory.length > AssetItem.MAX_CATEGORY_CHARS ||
                    rawContent.length > AssetItem.MAX_CONTENT_CHARS || kind == null
                ) {
                    skippedInvalid++
                    continue
                }
                if (kind == AssetKind.TEXT && rawContent.isEmpty()) {
                    skippedInvalid++
                    continue
                }
                var sourceImage: File? = null
                if (kind == AssetKind.IMAGE) {
                    val entryName = obj.optString("imageEntry", "").trim()
                    val image = extracted[entryName]
                    if (entryName.isEmpty() || image == null || validateSource(image) != null) {
                        skippedInvalid++
                        continue
                    }
                    sourceImage = image
                }
                if (!usedNames.add(rawName.lowercase())) {
                    skippedDuplicates++
                    continue
                }
                if (current.size + added.size >= MAX_ASSETS) {
                    usedNames.remove(rawName.lowercase())
                    skippedLimit++
                    continue
                }
                var finalImagePath = ""
                if (kind == AssetKind.IMAGE && sourceImage != null) {
                    val outcome = importImage(sourceImage)
                    if (outcome.file == null) {
                        usedNames.remove(rawName.lowercase())
                        skippedInvalid++
                        continue
                    }
                    newlyImportedImages.add(outcome.file)
                    finalImagePath = outcome.file.absolutePath
                }
                var id = obj.optString("id", "").trim().take(80)
                if (id.isEmpty() || !usedIds.add(id)) {
                    var fresh: String
                    do {
                        fresh = UUID.randomUUID().toString()
                    } while (!usedIds.add(fresh))
                    id = fresh
                }
                val createdAt = obj.optLong("createdAt", 0L).takeIf { it > 0L } ?: timestamp
                val updatedAt = obj.optLong("updatedAt", createdAt).takeIf { it > 0L } ?: createdAt
                added.add(
                    AssetItem(
                        id = id,
                        name = rawName,
                        category = rawCategory,
                        kind = kind,
                        content = rawContent,
                        imagePath = finalImagePath,
                        createdAt = createdAt,
                        updatedAt = updatedAt
                    )
                )
            }

            if (added.isEmpty()) {
                return AssetBackupResult.Imported(0, skippedDuplicates, skippedInvalid, skippedLimit)
            }
            val next = (current + added).sortedByDescending { it.updatedAt }
            if (!persist(next)) {
                newlyImportedImages.forEach { deleteOwnedFile(it) }
                return AssetBackupResult.Error("保存资源库失败，请检查存储空间后重试。")
            }
            _assets.value = next
            return AssetBackupResult.Imported(added.size, skippedDuplicates, skippedInvalid, skippedLimit)
        } catch (t: Throwable) {
            return AssetBackupResult.Error("导入资源库失败：${t.message ?: t.javaClass.simpleName}")
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private fun readLimited(input: InputStream, limit: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (out.size() + read > limit) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun isSafeBackupEntryName(raw: String): Boolean {
        if (raw.isEmpty() || raw.length > 200) return false
        if (raw.contains('\u0000') || raw.contains(':')) return false
        val normalized = raw.replace('\\', '/')
        if (normalized.startsWith("/")) return false
        val parts = normalized.split('/')
        return parts.none { it.isEmpty() || it == ".." || it == "." }
    }

    /** 把校验过的源图片复制到 assets/ 目录，返回绝对路径；失败返回错误文案。 */
    private fun validateSource(source: File): String? = ImageSupport.validateImageFile(source)

    private data class ImportOutcome(val file: File? = null, val error: String? = null)

    private fun importImage(source: File): ImportOutcome {
        val validation = validateSource(source)
        if (validation != null) return ImportOutcome(error = validation)
        return try {
            assetsDir.mkdirs()
            val mime = ImageSupport.mimeForPath(source.name)
            val ext = ImageSupport.extensionForMime(mime).ifBlank { "jpg" }
            val dest = File(assetsDir, "${UUID.randomUUID().toString().replace("-", "")}.$ext")
            source.copyTo(dest, overwrite = true)
            if (validateSource(dest) != null) {
                dest.delete()
                ImportOutcome(error = "复制后的图片文件校验失败，请重新选择图片。")
            } else {
                ImportOutcome(file = dest)
            }
        } catch (t: Throwable) {
            ImportOutcome(error = "导入图片失败：${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun deleteOwnedFile(file: File) {
        runCatching {
            val dir = assetsDir.canonicalFile
            val target = file.canonicalFile
            if (target.parentFile == dir) {
                target.delete()
            }
        }
    }

    private fun persist(list: List<AssetItem>): Boolean {
        return try {
            file.parentFile?.mkdirs()
            val json = encodeAssets(list)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json, Charsets.UTF_8)
            try {
                Files.move(
                    tmp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Throwable) {
                try {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } catch (_: Throwable) {
                    if (file.exists()) file.delete()
                    if (!tmp.renameTo(file)) {
                        file.writeText(json, Charsets.UTF_8)
                        tmp.delete()
                    }
                }
            }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to persist assets", t)
            false
        }
    }

    private fun loadFromFile(): List<AssetItem> {
        if (!file.exists()) return emptyList()
        return try {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) return emptyList()
            val decoded = decodeAssets(raw)
            if (decoded.isEmpty() && raw.trim() != "[]") {
                backupCorrupt()
                emptyList()
            } else {
                decoded.sortedByDescending { it.updatedAt }.take(MAX_ASSETS)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to load assets", t)
            backupCorrupt()
            emptyList()
        }
    }

    private fun backupCorrupt() {
        runCatching {
            val backup = File(file.parentFile, "${file.name}.corrupt")
            file.copyTo(backup, overwrite = true)
            file.delete()
        }
    }

    companion object {
        private const val TAG = "NovaAssetStore"
        const val FILE_NAME = "assets.json"
        const val ASSETS_DIR_NAME = "assets"
        const val MAX_ASSETS = 200
        const val BACKUP_VERSION = 1
        const val BACKUP_JSON_ENTRY = "assets.json"
        const val BACKUP_IMAGES_DIR = "images"
        const val MAX_BACKUP_ENTRIES = 512
        const val MAX_BACKUP_JSON_BYTES = 8 * 1024 * 1024
        const val MAX_BACKUP_TOTAL_IMAGE_BYTES = 384L * 1024 * 1024

        fun create(context: Context): AssetStore {
            val dir = context.applicationContext.filesDir
            return AssetStore(File(dir, FILE_NAME), File(dir, ASSETS_DIR_NAME))
        }

        fun encodeAssets(list: List<AssetItem>): String {
            val array = JSONArray()
            list.forEach { asset ->
                array.put(
                    JSONObject()
                        .put("id", asset.id)
                        .put("name", asset.name)
                        .put("category", asset.category)
                        .put("kind", asset.kind.name)
                        .put("content", asset.content)
                        .put("imagePath", asset.imagePath)
                        .put("createdAt", asset.createdAt)
                        .put("updatedAt", asset.updatedAt)
                )
            }
            return array.toString()
        }

        fun decodeAssets(raw: String): List<AssetItem> {
            val array = try {
                JSONArray(raw)
            } catch (_: JSONException) {
                return emptyList()
            }
            val result = ArrayList<AssetItem>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").trim()
                if (id.isEmpty()) continue
                val name = obj.optString("name", "").trim().take(AssetItem.MAX_NAME_CHARS)
                if (name.isEmpty()) continue
                val kind = runCatching {
                    AssetKind.valueOf(obj.optString("kind", "TEXT").uppercase())
                }.getOrDefault(AssetKind.TEXT)
                val created = obj.optLong("createdAt", 0L).takeIf { it > 0 } ?: System.currentTimeMillis()
                val updated = obj.optLong("updatedAt", created).takeIf { it > 0 } ?: created
                result.add(
                    AssetItem(
                        id = id,
                        name = name,
                        category = obj.optString("category", "").trim().take(AssetItem.MAX_CATEGORY_CHARS),
                        kind = kind,
                        content = obj.optString("content", "").take(AssetItem.MAX_CONTENT_CHARS),
                        imagePath = obj.optString("imagePath", "").trim(),
                        createdAt = created,
                        updatedAt = updated
                    )
                )
            }
            return result
        }
    }
}