// 平台自带 android.media.ExifInterface（API 24+）已覆盖读取方向标签的需求，
// 避免为一个方法额外引入 AndroidX exifinterface 依赖；文件级抑制该替换建议。
@file:Suppress("ExifInterface")

package com.novapilot.agent.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import android.util.Base64
import com.novapilot.agent.core.ImageSupport
import com.novapilot.agent.core.ImageTransforms
import com.novapilot.agent.core.LlmImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

/**
 * Android 端图片读取：把本地图片缩放/压缩成适合模型请求的 JPEG（最长边 <= 1600px），
 * 同时提供界面预览缩略图解码。支持按 EXIF 纠正方向；Android 9+ 可把 HEIC/HEIF 转成 JPEG。
 */
object AndroidImageCodec {
    private const val MAX_DIMENSION = 1600
    private const val JPEG_QUALITY = 84
    const val IMPORT_MAX_DIMENSION = 4096
    private const val IMPORT_JPEG_QUALITY = 92

    private fun isHeicBytes(bytes: ByteArray): Boolean {
        val mime = ImageSupport.detectMime(bytes)
        return mime == ImageSupport.MIME_HEIC || mime == ImageSupport.MIME_HEIF
    }

    /**
     * 把 HEIC/HEIF 字节解码并转成 JPEG；Android 8.x（API < 28）没有 ImageDecoder，返回 null。
     */
    fun heicBytesToJpeg(
        bytes: ByteArray,
        maxDimension: Int = IMPORT_MAX_DIMENSION,
        quality: Int = IMPORT_JPEG_QUALITY
    ): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        if (!isHeicBytes(bytes)) return null
        return try {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val width = info.size.width
                val height = info.size.height
                val maxSide = maxOf(width, height)
                if (maxSide > 0 && maxSide > maxDimension) {
                    val ratio = maxDimension.toFloat() / maxSide.toFloat()
                    decoder.setTargetSize(
                        (width * ratio).toInt().coerceAtLeast(1),
                        (height * ratio).toInt().coerceAtLeast(1)
                    )
                }
            }
            val scaled = scaleDownTo(decoded, maxDimension)
            val jpeg = compressToJpeg(scaled, quality)
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
            if (jpeg.isEmpty()) null else jpeg
        } catch (_: Throwable) {
            null
        }
    }

    /** 给模型发送的图片：优先缩放压缩，避免手机原图 12MB 直接 base64 导致请求过大。 */
    fun loadForModel(path: String, label: String = ""): LlmImage? {
        val file = File(path)
        val resolvedLabel = label.ifBlank { file.name }
        return try {
            if (ImageSupport.isHeifPath(file.name)) {
                if (!file.isFile || file.length() <= 0L || file.length() > ImageSupport.MAX_IMAGE_BYTES) return null
                val bytes = file.readBytes()
                val jpeg = heicBytesToJpeg(bytes, MAX_DIMENSION, JPEG_QUALITY) ?: return null
                return LlmImage(
                    base64 = Base64.encodeToString(jpeg, Base64.NO_WRAP),
                    mimeType = "image/jpeg",
                    label = resolvedLabel
                )
            }
            if (ImageSupport.validateImageFile(file) != null) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= MAX_DIMENSION || bounds.outHeight / (sample * 2) >= MAX_DIMENSION) {
                sample *= 2
            }
            val decoded = BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
            ) ?: return null
            val oriented = applyExifOrientation(decoded, readExifOrientation(file)) { decoded.recycle() }
            val scaled = scaleDownTo(oriented, MAX_DIMENSION)
            val jpegBytes = compressToJpeg(scaled, JPEG_QUALITY)
            if (scaled !== oriented) scaled.recycle()
            oriented.recycle()
            if (jpegBytes.isEmpty()) return null
            LlmImage(
                base64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP),
                mimeType = "image/jpeg",
                label = resolvedLabel
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun readExifOrientation(file: File): Int {
        return runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int, recycleSource: () -> Unit = {}): Bitmap {
        val transform = ImageTransforms.fromExifOrientation(orientation)
        if (transform.rotationDegrees == 0 && !transform.flipHorizontal) {
            return bitmap
        }
        return try {
            val matrix = Matrix()
            if (transform.rotationDegrees != 0) matrix.postRotate(transform.rotationDegrees.toFloat())
            if (transform.flipHorizontal) matrix.postScale(-1f, 1f)
            val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (transformed !== bitmap) recycleSource()
            transformed
        } catch (_: Throwable) {
            bitmap
        }
    }

    private fun scaleDownTo(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val maxSide = maxOf(bitmap.width, bitmap.height)
        if (maxSide <= maxDimension) return bitmap
        val ratio = maxDimension.toFloat() / maxSide.toFloat()
        val width = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val height = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, width, height, true)
    }

    private fun compressToJpeg(bitmap: Bitmap, quality: Int = JPEG_QUALITY): ByteArray {
        // 转成不透明白底，避免带透明通道的 PNG 转 JPEG 后透明区域发黑
        val opaque = if (bitmap.hasAlpha()) {
            Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).also { canvasBitmap ->
                val canvas = Canvas(canvasBitmap)
                canvas.drawColor(Color.WHITE)
                canvas.drawBitmap(bitmap, 0f, 0f, null)
            }
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        opaque.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (opaque !== bitmap) opaque.recycle()
        return out.toByteArray()
    }

    /** 解码 UI 缩略图；失败返回 null。会按 EXIF 纠正方向并缩到 maxDimension 以内。 */
    fun decodeThumbnail(path: String, maxDimension: Int = 240): Bitmap? {
        return try {
            val file = File(path)
            if (!file.isFile) return null
            if (ImageSupport.isHeifPath(file.name)) {
                if (file.length() > ImageSupport.MAX_IMAGE_BYTES) return null
                val jpeg = heicBytesToJpeg(file.readBytes(), maxDimension, 80) ?: return null
                return decodeThumbnailBytes(jpeg, maxDimension)
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxDimension || bounds.outHeight / (sample * 2) >= maxDimension) {
                sample *= 2
            }
            val decoded = BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
            ) ?: return null
            val oriented = applyExifOrientation(decoded, readExifOrientation(file)) { decoded.recycle() }
            val scaled = scaleDownTo(oriented, maxDimension)
            if (scaled !== oriented) oriented.recycle()
            scaled
        } catch (_: Throwable) {
            null
        }
    }

    fun decodeThumbnailBytes(bytes: ByteArray, maxDimension: Int = 240): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxDimension || bounds.outHeight / (sample * 2) >= maxDimension) {
                sample *= 2
            }
            val decoded = BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample }
            ) ?: return null
            val scaled = scaleDownTo(decoded, maxDimension)
            if (scaled !== decoded) decoded.recycle()
            scaled
        } catch (_: Throwable) {
            null
        }
    }
}