package com.novapilot.agent.core

import java.io.File

/**
 * 从用户输入文字中识别图片名（或图片资源名），以及按名称定位本地图片。
 * 搜索范围：应用数据目录（attachments/assets）、额外目录（相册/下载/文档等）与资源库图片。
 */
object ImageReferenceResolver {
    private const val MAX_SCAN_FILES = 600
    private const val MIN_BARE_NAME_CHARS = 3

    private val quotedImageRegex = Regex(
        "[\"“”'‘’《》「」『』\\[\\]]([^\"“”'‘’《》「」『』\\[\\]\\n]{1,200}\\.(?:png|jpe?g|webp|bmp|gif))[\"“”'‘’《》「」『』\\[\\]]",
        RegexOption.IGNORE_CASE
    )
    private val plainImageRegex = Regex(
        "(?<![A-Za-z0-9_\\-])([^\\s，。；、,;:：\"“”'‘’《》「」『』()（）\\[\\]{}<>]+\\.(?:png|jpe?g|webp|bmp|gif))(?![A-Za-z0-9_])",
        RegexOption.IGNORE_CASE
    )

    private fun searchDirs(dataDirectory: String?, extraDirectories: List<String>, assets: List<AssetItem>): List<File> {
        val result = LinkedHashSet<File>()
        fun add(path: String?) {
            if (path.isNullOrBlank()) return
            val dir = File(path)
            if (dir.isDirectory) result.add(dir)
        }
        if (!dataDirectory.isNullOrBlank()) {
            val root = File(dataDirectory)
            add(root.absolutePath)
            add(File(root, "attachments").absolutePath)
            add(File(root, "assets").absolutePath)
            add(File(root, "images").absolutePath)
        }
        extraDirectories.forEach { add(it) }
        assets.forEach { asset ->
            if (asset.kind == AssetKind.IMAGE && asset.imagePath.isNotBlank()) {
                add(File(asset.imagePath).parentFile?.absolutePath)
            }
        }
        return result.toList()
    }

    fun scanImageFiles(
        dataDirectory: String?,
        extraDirectories: List<String> = emptyList(),
        assets: List<AssetItem> = emptyList()
    ): List<File> {
        val files = LinkedHashMap<String, File>()
        for (dir in searchDirs(dataDirectory, extraDirectories, assets)) {
            runCatching {
                dir.walkTopDown()
                    .maxDepth(2)
                    .onEnter { current -> current == dir || !current.name.startsWith(".") }
                    .filter { it.isFile && ImageSupport.isSelectableImagePath(it.name) }
                    .take(MAX_SCAN_FILES)
                    .forEach { file ->
                        val key = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                        files.putIfAbsent(key, file)
                    }
            }
        }
        return files.values.sortedByDescending { it.lastModified() }
    }

    /** 按图片文件名/路径/资源名定位一张图片，供 view_image 工具使用。 */
    fun tryResolveImagePath(
        reference: String,
        dataDirectory: String?,
        extraDirectories: List<String> = emptyList(),
        assets: List<AssetItem> = emptyList()
    ): File? {
        val raw = reference.trim().trim('"', '“', '”', '\'', '‘', '’', '「', '」', '《', '》', '『', '』').removePrefix("@").trim()
        if (raw.isEmpty()) return null

        // 1) 直接绝对/相对路径
        val direct = File(raw)
        if (direct.isFile && ImageSupport.isSelectableImagePath(direct.name)) return direct
        if (!dataDirectory.isNullOrBlank()) {
            val relative = File(dataDirectory, raw)
            if (relative.isFile && ImageSupport.isSelectableImagePath(relative.name)) return relative
        }

        // 2) 资源库图片名
        val assetName = raw.removeSuffix("@").trim()
        assets.firstOrNull {
            it.kind == AssetKind.IMAGE && it.imagePath.isNotBlank() &&
                (it.name.equals(assetName, ignoreCase = true) || it.name.equals(raw, ignoreCase = true))
        }?.let { asset ->
            val file = File(asset.imagePath)
            if (file.isFile) return file
        }

        // 3) 在已知目录中按文件名（或去扩展名）匹配
        val targetName = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val hasExt = ImageSupport.isSelectableImagePath(targetName)
        val normalizedTarget = targetName.lowercase()
        val scanned = scanImageFiles(dataDirectory, extraDirectories, assets)
        scanned.firstOrNull { it.name.equals(targetName, ignoreCase = true) }?.let { return it }
        if (!hasExt && normalizedTarget.length >= MIN_BARE_NAME_CHARS) {
            scanned.firstOrNull { it.nameWithoutExtension.equals(normalizedTarget, ignoreCase = true) }?.let { return it }
        }
        if (hasExt) {
            val withoutExt = normalizedTarget.substringBeforeLast('.').substringAfterLast('/')
            if (withoutExt.length >= MIN_BARE_NAME_CHARS) {
                scanned.firstOrNull { it.nameWithoutExtension.equals(withoutExt, ignoreCase = true) }?.let { return it }
            }
        }
        return null
    }

    /**
     * 从用户消息里找出被提到的图片：图片资源名、已有文件名、带引号/不带引号的图片文件名。
     * 返回按文字出现顺序去重后的文件，最多 [maxCount] 张。
     */
    fun resolveFromText(
        text: String,
        dataDirectory: String?,
        extraDirectories: List<String> = emptyList(),
        assets: List<AssetItem> = emptyList(),
        maxCount: Int = ImageSupport.MAX_IMAGES_PER_MESSAGE
    ): List<File> {
        if (text.isBlank() || maxCount <= 0) return emptyList()
        val lowerText = text.lowercase()
        val scanned = scanImageFiles(dataDirectory, extraDirectories, assets)
        val candidates = LinkedHashMap<String, Pair<Int, File>>()

        fun keyOf(file: File): String = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        fun add(file: File?, position: Int) {
            if (file == null || !file.isFile) return
            val key = keyOf(file)
            val existing = candidates[key]
            if (existing == null) {
                candidates[key] = position to file
            } else if (position < existing.first) {
                candidates[key] = position to file
            }
        }

        // 1) 资源库图片名称被 @名称 提到
        for (asset in assets) {
            if (asset.kind != AssetKind.IMAGE || asset.imagePath.isBlank()) continue
            val name = asset.name.trim()
            if (name.isEmpty()) continue
            val index = lowerText.indexOf("@${name.lowercase()}")
            if (index >= 0 && isReferenceBoundary(text, index + 1 + name.length)) {
                add(File(asset.imagePath).takeIf { it.isFile }, index)
            }
        }

        // 2) 已扫描到的图片文件名（完整文件名）
        for (file in scanned) {
            val name = file.name
            if (name.length < MIN_BARE_NAME_CHARS) continue
            val index = lowerText.indexOf(name.lowercase())
            if (index >= 0 && isMentionBoundary(text, index, index + name.length)) {
                add(file, index)
            }
        }

        // 3) 文字中直接写出的图片文件名（即使该文件不在搜索目录，也可能在已知目录中通过 basename 匹配）
        val regexes = listOf(quotedImageRegex, plainImageRegex)
        for (regex in regexes) {
            regex.findAll(text).forEach { match ->
                val candidate = match.groupValues.getOrNull(1)?.trim().orEmpty()
                if (candidate.isEmpty()) return@forEach
                val resolved = tryResolveImagePath(candidate, dataDirectory, extraDirectories, assets)
                add(resolved, match.range.first)
            }
        }

        return candidates.values
            .sortedBy { it.first }
            .map { it.second }
            .take(maxCount)
    }

    /** 从文字中提取明确带扩展名的图片文件名，用于提示“提到了但本地没找到”。 */
    fun mentionedImageNames(text: String): List<String> {
        val names = LinkedHashSet<String>()
        for (regex in listOf(quotedImageRegex, plainImageRegex)) {
            regex.findAll(text).forEach { match ->
                val candidate = match.groupValues.getOrNull(1)?.trim().orEmpty()
                if (candidate.isNotEmpty() && candidate.length <= 200) names.add(candidate)
            }
        }
        return names.toList()
    }

    private fun isReferenceBoundary(text: String, endIndex: Int): Boolean {
        if (endIndex >= text.length) return true
        val next = text[endIndex]
        return next.isWhitespace() || isPunctuation(next)
    }

    private fun isMentionBoundary(text: String, start: Int, end: Int): Boolean {
        val beforeOk = start == 0 || run {
            val prev = text[start - 1]
            !(prev.isLetterOrDigit() || prev == '_' || prev == '-')
        }
        val afterOk = end >= text.length || run {
            val next = text[end]
            !(next.isLetterOrDigit() || next == '_' || next == '-')
        }
        return beforeOk && afterOk
    }

    private fun isPunctuation(ch: Char): Boolean =
        ch in "，。、；：！？,.;:!?()（）[]【】{}<>《》「」『』\"“”'‘’"
}