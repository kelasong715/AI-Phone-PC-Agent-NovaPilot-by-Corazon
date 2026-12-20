package com.novapilot.agent.data

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 缩略图内存 LRU 缓存 + 后台解码，避免 Compose 重组时在主线程同步解码大图。
 * 缓存 key 含路径、文件大小、修改时间与目标尺寸，图片被替换后自动失效。
 */
object ThumbnailLoader {
    private const val CACHE_SIZE_KB = 16 * 1024

    private val cache = object : LruCache<String, Bitmap>(CACHE_SIZE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    private fun keyFor(path: String, maxDimension: Int): String? {
        val file = File(path)
        if (!file.isFile) return null
        return "${file.absolutePath}|${file.length()}|${file.lastModified()}|$maxDimension"
    }

    fun peek(path: String, maxDimension: Int): Bitmap? {
        val key = keyFor(path, maxDimension) ?: return null
        return runCatching { cache.get(key) }.getOrNull()
    }

    fun loadBlocking(path: String, maxDimension: Int): Bitmap? {
        val key = keyFor(path, maxDimension) ?: return null
        cache.get(key)?.let { return it }
        val bitmap = runCatching { AndroidImageCodec.decodeThumbnail(path, maxDimension) }.getOrNull() ?: return null
        runCatching { cache.put(key, bitmap) }
        return bitmap
    }

    fun clear() {
        runCatching { cache.evictAll() }
    }
}

/** Compose 中异步加载缩略图：缓存在主线程快速命中，未命中时在 IO 线程解码。 */
@Composable
fun rememberThumbnailBitmap(path: String?, maxDimension: Int): State<Bitmap?> {
    return produceState<Bitmap?>(
        initialValue = path?.takeIf { it.isNotBlank() }?.let { ThumbnailLoader.peek(it, maxDimension) },
        key1 = path,
        key2 = maxDimension
    ) {
        if (value == null && !path.isNullOrBlank()) {
            value = withContext(Dispatchers.IO) {
                ThumbnailLoader.loadBlocking(path, maxDimension)
            }
        }
    }
}