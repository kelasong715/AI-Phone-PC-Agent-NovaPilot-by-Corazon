package com.novapilot.agent.core

import java.io.File
import java.util.Base64

/**
 * 图片格式/大小校验与本地图片转 [LlmImage]。
 * 只依赖 JDK/Android 通用 API，可在本地 JVM 单元测试中直接验证。
 */
object ImageSupport {
    const val MAX_IMAGE_BYTES: Long = 12L * 1024 * 1024
    const val MAX_IMAGES_PER_MESSAGE = 4
    const val MAX_IMAGE_NAME_CHARS = 120

    val SUPPORTED_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "bmp", "gif")
    val HEIF_EXTENSIONS = setOf("heic", "heif")
    const val MIME_HEIC = "image/heic"
    const val MIME_HEIF = "image/heif"
    const val MIME_AVIF = "image/avif"

    private val HEIC_BRANDS = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs")
    private val HEIF_BRANDS = setOf("mif1", "msf1")
    private val AVIF_BRANDS = setOf("avif", "avis")

    fun extensionOf(pathOrName: String): String {
        val clean = pathOrName.substringBefore('?').substringBefore('#').trim()
        val dot = clean.lastIndexOf('.')
        if (dot < 0 || dot == clean.length - 1) return ""
        return clean.substring(dot + 1).lowercase()
    }

    /** 可保存/发送的图片格式（已转成通用格式）。 */
    fun isSupportedImagePath(pathOrName: String): Boolean = extensionOf(pathOrName) in SUPPORTED_EXTENSIONS

    /** 可被用户选择或按文件名识别的图片格式，额外包含会在导入时转成 JPEG 的 HEIC/HEIF。 */
    fun isSelectableImagePath(pathOrName: String): Boolean {
        val ext = extensionOf(pathOrName)
        return ext in SUPPORTED_EXTENSIONS || ext in HEIF_EXTENSIONS
    }

    fun isHeifPath(pathOrName: String): Boolean = extensionOf(pathOrName) in HEIF_EXTENSIONS

    fun mimeForPath(pathOrName: String): String = when (extensionOf(pathOrName)) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        "gif" -> "image/gif"
        "jpg", "jpeg" -> "image/jpeg"
        "heic", "heif" -> MIME_HEIC
        else -> "image/jpeg"
    }

    fun extensionForMime(mime: String?): String = when (mime?.lowercase()?.substringBefore(';')?.trim()) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/bmp", "image/x-ms-bmp" -> "bmp"
        "image/gif" -> "gif"
        MIME_HEIC -> "heic"
        MIME_HEIF -> "heif"
        else -> "jpg"
    }

    /** 通过文件头魔数识别真实图片格式，避免仅凭扩展名被伪装文件绕过。 */
    fun detectMime(bytes: ByteArray): String? {
        if (bytes.size < 4) return null
        fun at(i: Int): Int = bytes[i].toInt() and 0xFF
        if (at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47) return "image/png"
        if (at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF) return "image/jpeg"
        if (at(0) == 0x47 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x38) return "image/gif"
        if (at(0) == 0x42 && at(1) == 0x4D) return "image/bmp"
        if (bytes.size >= 12 &&
            at(0) == 0x52 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x46 &&
            at(8) == 0x57 && at(9) == 0x45 && at(10) == 0x42 && at(11) == 0x50
        ) {
            return "image/webp"
        }
        // ISO BMFF（HEIC/HEIF/AVIF）：ftyp box 从第 4 字节开始，major brand 在 8..11，兼容品牌从 16 起每 4 字节一个
        if (bytes.size >= 16 &&
            at(4) == 0x66 && at(5) == 0x74 && at(6) == 0x79 && at(7) == 0x70
        ) {
            val brands = ArrayList<String>(8)
            var offset = 8
            val end = minOf(bytes.size - 3, 68)
            while (offset < end) {
                val brand = buildString(4) {
                    for (i in offset until offset + 4) append((bytes[i].toInt() and 0xFF).toChar())
                }
                brands.add(brand.lowercase())
                offset += 4
            }
            if (brands.any { it in HEIC_BRANDS }) return MIME_HEIC
            if (brands.any { it in AVIF_BRANDS }) return MIME_AVIF
            if (brands.any { it in HEIF_BRANDS }) return MIME_HEIF
        }
        return null
    }

    fun validateImageFile(file: File): String? {
        if (!file.exists() || !file.isFile) return "图片文件不存在：${file.name}"
        if (file.length() <= 0L) return "图片文件为空：${file.name}"
        if (file.length() > MAX_IMAGE_BYTES) {
            return "图片「${file.name}」超过 ${MAX_IMAGE_BYTES / 1024 / 1024}MB 限制，请压缩后再试。"
        }
        if (!isSupportedImagePath(file.name)) {
            return "图片「${file.name}」格式不支持，仅支持 png/jpg/jpeg/webp/bmp/gif。"
        }
        val head = runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(72)
                val read = input.read(buf)
                if (read <= 0) ByteArray(0) else buf.copyOf(read)
            }
        }.getOrNull() ?: ByteArray(0)
        val mime = detectMime(head)
        if (mime == null || mime == MIME_HEIC || mime == MIME_HEIF || mime == MIME_AVIF) {
            return "图片「${file.name}」内容不是有效的图片文件（扩展名与实际格式不符或文件已损坏）。"
        }
        return null
    }

    fun loadFileAsLlmImage(path: String, label: String = ""): LlmImage? {
        val file = File(path)
        if (validateImageFile(file) != null) return null
        return runCatching {
            val bytes = file.readBytes()
            val mime = detectMime(bytes) ?: mimeForPath(file.name)
            LlmImage(
                base64 = Base64.getEncoder().encodeToString(bytes),
                mimeType = mime,
                label = label.ifBlank { file.name }
            )
        }.getOrNull()
    }

    fun sanitizeFileName(name: String, fallback: String = "image.jpg"): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = base.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_").trim('.')
        return when {
            cleaned.isEmpty() -> fallback
            cleaned.length > MAX_IMAGE_NAME_CHARS -> {
                val ext = extensionOf(cleaned)
                val cut = cleaned.take(MAX_IMAGE_NAME_CHARS - if (ext.isEmpty()) 0 else ext.length + 1)
                if (ext.isEmpty()) cut else "$cut.$ext"
            }
            else -> cleaned
        }
    }
}