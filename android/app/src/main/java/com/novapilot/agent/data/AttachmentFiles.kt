package com.novapilot.agent.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.novapilot.agent.core.AttachmentRef
import com.novapilot.agent.core.ImageSupport
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

sealed interface ImageImportResult {
    data class Success(val attachment: AttachmentRef) : ImageImportResult
    data class Error(val message: String) : ImageImportResult
}

data class StagedImage(
    val path: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long
)

sealed interface StageImageResult {
    data class Success(val image: StagedImage) : StageImageResult
    data class Error(val message: String) : StageImageResult
}

/**
 * 相册/文件选择器 Uri 导入：按魔数校验格式与 12MB 限制后复制到应用私有目录，
 * 避免重启或权限回收后图片失效。
 */
object AttachmentFiles {
    const val ATTACHMENTS_DIR = "attachments"
    const val STAGED_DIR = "staged_assets"

    fun importPendingImage(context: Context, uri: Uri): ImageImportResult {
        val copied = copyUriToPrivate(context, uri, ATTACHMENTS_DIR, "att_")
        return when (copied) {
            is CopyResult.Success -> ImageImportResult.Success(
                AttachmentRef(
                    fileName = copied.displayName,
                    localPath = copied.file.absolutePath,
                    mimeType = copied.mimeType,
                    source = "user"
                )
            )
            is CopyResult.Error -> ImageImportResult.Error(copied.message)
        }
    }

    fun stageAssetImage(context: Context, uri: Uri): StageImageResult {
        val copied = copyUriToPrivate(context, uri, STAGED_DIR, "stage_")
        return when (copied) {
            is CopyResult.Success -> StageImageResult.Success(
                StagedImage(
                    path = copied.file.absolutePath,
                    fileName = copied.displayName,
                    mimeType = copied.mimeType,
                    sizeBytes = copied.sizeBytes
                )
            )
            is CopyResult.Error -> StageImageResult.Error(copied.message)
        }
    }

    fun importExistingFile(context: Context, source: File, sourceTag: String, displayNameOverride: String? = null): ImageImportResult {
        val display = ImageSupport.sanitizeFileName(displayNameOverride ?: source.name)
        val isHeifName = ImageSupport.isHeifPath(source.name)
        if (isHeifName) {
            if (!source.isFile) return ImageImportResult.Error("图片文件不存在：${source.name}")
            if (source.length() <= 0L) return ImageImportResult.Error("图片文件为空：${source.name}")
            if (source.length() > ImageSupport.MAX_IMAGE_BYTES) {
                return ImageImportResult.Error("图片「${source.name}」超过 ${ImageSupport.MAX_IMAGE_BYTES / 1024 / 1024}MB 限制，请压缩后再试。")
            }
            val bytes = runCatching { source.readBytes() }.getOrNull()
                ?: return ImageImportResult.Error("读取图片失败：${source.name}")
            val mime = ImageSupport.detectMime(bytes)
            if (mime != ImageSupport.MIME_HEIC && mime != ImageSupport.MIME_HEIF) {
                // 扩展名是 HEIC 但内容其实是普通图片：走常规流程由校验给出准确提示或直接接受
                if (mime == null) return ImageImportResult.Error("图片「${source.name}」内容不是有效的图片文件（文件损坏或扩展名与实际格式不符）。")
            } else {
                val jpeg = AndroidImageCodec.heicBytesToJpeg(bytes, AndroidImageCodec.IMPORT_MAX_DIMENSION, 92)
                    ?: return ImageImportResult.Error(heicConvertErrorMessage(source.name))
                return try {
                    val dir = File(context.applicationContext.filesDir, ATTACHMENTS_DIR).apply { mkdirs() }
                    val dest = File(dir, "${sourceTag}_${UUID.randomUUID().toString().replace("-", "")}.jpg")
                    dest.writeBytes(jpeg)
                    if (ImageSupport.validateImageFile(dest) != null) {
                        dest.delete()
                        return ImageImportResult.Error("复制图片失败：${source.name}")
                    }
                    ImageImportResult.Success(
                        AttachmentRef(
                            fileName = display,
                            localPath = dest.absolutePath,
                            mimeType = "image/jpeg",
                            source = sourceTag
                        )
                    )
                } catch (t: Throwable) {
                    ImageImportResult.Error("导入图片失败：${t.message ?: t.javaClass.simpleName}")
                }
            }
        }
        val validation = ImageSupport.validateImageFile(source)
        if (validation != null) return ImageImportResult.Error(validation)
        return try {
            val dir = File(context.applicationContext.filesDir, ATTACHMENTS_DIR).apply { mkdirs() }
            val mime = ImageSupport.mimeForPath(source.name)
            val ext = ImageSupport.extensionForMime(mime).ifBlank { "jpg" }
            val dest = File(dir, "${sourceTag}_${UUID.randomUUID().toString().replace("-", "")}.$ext")
            source.copyTo(dest, overwrite = true)
            if (ImageSupport.validateImageFile(dest) != null) {
                dest.delete()
                return ImageImportResult.Error("复制图片失败：${source.name}")
            }
            ImageImportResult.Success(
                AttachmentRef(
                    fileName = display,
                    localPath = dest.absolutePath,
                    mimeType = mime,
                    source = sourceTag
                )
            )
        } catch (t: Throwable) {
            ImageImportResult.Error("导入图片失败：${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun heicConvertErrorMessage(sourceName: String): String {
        return if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P) {
            "当前系统（Android 8.x）暂不支持 HEIC/HEIF「$sourceName」，请在相册中转为 JPG/PNG 后再选择。"
        } else {
            "HEIC/HEIF 图片「$sourceName」解码失败（可能文件损坏或编码不受系统支持），请转为 JPG/PNG 后重试。"
        }
    }

    private sealed interface CopyResult {
        data class Success(
            val file: File,
            val displayName: String,
            val mimeType: String,
            val sizeBytes: Long
        ) : CopyResult

        data class Error(val message: String) : CopyResult
    }

    private fun copyUriToPrivate(context: Context, uri: Uri, dirName: String, prefix: String): CopyResult {
        val resolver = context.applicationContext.contentResolver
        val rawName = queryDisplayName(context, uri)
        val fallbackExt = ImageSupport.extensionForMime(resolver.getType(uri))
        val initialName = ImageSupport.sanitizeFileName(rawName ?: "image.$fallbackExt", "image.$fallbackExt")
        val lowerName = initialName.lowercase()
        if (!ImageSupport.isSelectableImagePath(lowerName)) {
            return CopyResult.Error("「$initialName」不是支持的图片格式，支持 png/jpg/jpeg/webp/bmp/gif/heic/heif。")
        }
        val bytes = try {
            resolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    total += read
                    if (total > ImageSupport.MAX_IMAGE_BYTES) {
                        return CopyResult.Error("图片「$initialName」超过 12MB 限制，请压缩后再试。")
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            } ?: return CopyResult.Error("无法打开所选图片。")
        } catch (se: SecurityException) {
            return CopyResult.Error("没有权限读取所选图片，请重新选择。")
        } catch (se: OutOfMemoryError) {
            return CopyResult.Error("图片过大，内存不足，请压缩后再试。")
        } catch (t: Throwable) {
            return CopyResult.Error("读取图片失败：${t.message ?: t.javaClass.simpleName}")
        }
        if (bytes.isEmpty()) return CopyResult.Error("所选图片是空文件。")
        val detectedMime = ImageSupport.detectMime(bytes)
            ?: return CopyResult.Error("「$initialName」内容不是有效的图片（文件损坏或扩展名与实际格式不符）。")
        if (detectedMime == ImageSupport.MIME_AVIF) {
            return CopyResult.Error("「$initialName」是 AVIF 格式，暂不支持；请转为 JPG/PNG 后再选择。")
        }
        val isHeif = detectedMime == ImageSupport.MIME_HEIC || detectedMime == ImageSupport.MIME_HEIF
        val mime: String
        val storedBytes: ByteArray
        val ext: String
        if (isHeif) {
            val jpeg = AndroidImageCodec.heicBytesToJpeg(bytes, AndroidImageCodec.IMPORT_MAX_DIMENSION, 92)
                ?: return CopyResult.Error(heicConvertErrorMessage(initialName))
            storedBytes = jpeg
            mime = "image/jpeg"
            ext = "jpg"
        } else {
            storedBytes = bytes
            mime = detectedMime
            ext = ImageSupport.extensionForMime(mime)
        }
        val baseName = when {
            !rawName.isNullOrBlank() -> rawName.substringBeforeLast('.').ifBlank { "image" }
            ImageSupport.isSelectableImagePath(initialName) -> initialName.substringBeforeLast('.').ifBlank { "image" }
            else -> initialName
        }
        val finalDisplay = ImageSupport.sanitizeFileName("$baseName.$ext")
        return try {
            val dir = File(context.applicationContext.filesDir, dirName).apply { mkdirs() }
            val dest = File(dir, "$prefix${UUID.randomUUID().toString().replace("-", "")}.$ext")
            FileOutputStream(dest).use { it.write(storedBytes) }
            CopyResult.Success(dest, finalDisplay, mime, storedBytes.size.toLong())
        } catch (t: Throwable) {
            CopyResult.Error("保存图片副本失败：${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.applicationContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
                } else null
            }
        }.getOrNull()
    }
}