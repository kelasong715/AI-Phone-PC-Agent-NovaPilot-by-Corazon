package com.novapilot.agent

import com.novapilot.agent.core.AssetItem
import com.novapilot.agent.core.AssetKind
import com.novapilot.agent.core.ImageReferenceResolver
import com.novapilot.agent.core.ImageSupport
import com.novapilot.agent.core.ImageTransforms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64

class ImageSupportAndResolverTest {

    private val pngBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
    )
    private val jpgBytes = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 0x4A, 0x46
    )
    private val gifBytes = "GIF89a".toByteArray() + ByteArray(8)
    private val bmpBytes = byteArrayOf(0x42, 0x4D, 0x36, 0x00, 0x00, 0x00, 0x00, 0x00)
    private val webpBytes = byteArrayOf(
        0x52, 0x49, 0x46, 0x46, 0x24, 0x00, 0x00, 0x00,
        0x57, 0x45, 0x42, 0x50, 0x56, 0x50, 0x38
    )

    private fun tempDir(): File = Files.createTempDirectory("nova-img-test").toFile()

    private fun file(dir: File, relative: String, bytes: ByteArray): File {
        val out = File(dir, relative)
        out.parentFile?.mkdirs()
        out.writeBytes(bytes)
        return out
    }

    @Test
    fun detectMime_recognizesSupportedImageSignatures() {
        assertEquals("image/png", ImageSupport.detectMime(pngBytes))
        assertEquals("image/jpeg", ImageSupport.detectMime(jpgBytes))
        assertEquals("image/gif", ImageSupport.detectMime(gifBytes))
        assertEquals("image/bmp", ImageSupport.detectMime(bmpBytes))
        assertEquals("image/webp", ImageSupport.detectMime(webpBytes))
        assertNull(ImageSupport.detectMime("hello world".toByteArray()))
        assertNull(ImageSupport.detectMime(byteArrayOf(1, 2)))
        // 仅有 RIFF 但类型不是 WEBP 时不应误判
        val notWebp = webpBytes.copyOf().also { it[8] = 0x41 }
        assertNull(ImageSupport.detectMime(notWebp))
    }

    @Test
    fun validateImageFile_checksExistenceSizeExtensionAndMagicBytes() {
        val dir = tempDir()
        try {
            assertTrue(ImageSupport.validateImageFile(File(dir, "none.png"))!!.contains("不存在"))
            val empty = file(dir, "empty.png", ByteArray(0))
            assertTrue(ImageSupport.validateImageFile(empty)!!.contains("为空"))
            val txt = file(dir, "notes.png", "this is plain text".toByteArray())
            assertTrue(ImageSupport.validateImageFile(txt)!!.contains("不是有效的图片"))
            val unsupported = file(dir, "image.heic", pngBytes)
            assertTrue(ImageSupport.validateImageFile(unsupported)!!.contains("格式不支持"))
            val good = file(dir, "ok.png", pngBytes)
            assertNull(ImageSupport.validateImageFile(good))
            val jpg = file(dir, "ok.JPG", jpgBytes)
            assertNull(ImageSupport.validateImageFile(jpg))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun loadFileAsLlmImage_encodesBase64AndUsesMagicMime() {
        val dir = tempDir()
        try {
            // 扩展名写 png，实际内容为 jpg：应以魔数为准
            val disguised = file(dir, "look.png", jpgBytes)
            val image = ImageSupport.loadFileAsLlmImage(disguised.absolutePath, "我的截图")
            assertNotNull(image)
            assertEquals("image/jpeg", image!!.mimeType)
            assertEquals("我的截图", image.label)
            assertEquals(Base64.getEncoder().encodeToString(jpgBytes), image.base64)

            val unnamed = ImageSupport.loadFileAsLlmImage(disguised.absolutePath)
            assertEquals("look.png", unnamed!!.label)

            val bad = file(dir, "fake.png", "not an image".toByteArray())
            assertNull(ImageSupport.loadFileAsLlmImage(bad.absolutePath))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sanitizeFileName_stripsPathsControlsAndKeepsExtensionWhenTruncating() {
        assertEquals("photo.jpg", ImageSupport.sanitizeFileName("C:\\Users\\a\\photo.jpg"))
        assertEquals("photo.jpg", ImageSupport.sanitizeFileName("/storage/emulated/0/photo.jpg"))
        assertEquals("a_b_c_.png", ImageSupport.sanitizeFileName("a:b*c?.png"))
        assertEquals("image.jpg", ImageSupport.sanitizeFileName("   "))
        assertEquals("image.jpg", ImageSupport.sanitizeFileName("..."))
        val longName = "长".repeat(200) + ".png"
        val sanitized = ImageSupport.sanitizeFileName(longName)
        assertTrue(sanitized.length <= ImageSupport.MAX_IMAGE_NAME_CHARS)
        assertTrue(sanitized.endsWith(".png"))
    }

    @Test
    fun tryResolveImagePath_matchesPathResourceNameAndScannedFile() {
        val dir = tempDir()
        val extra = tempDir()
        try {
            val scanned = file(dir, "attachments/photo_list.png", pngBytes)
            val namedNoExt = file(extra, "camera_roll.jpg", jpgBytes)
            val assetFile = file(extra, "asset-ref.webp", webpBytes)
            val assets = listOf(
                AssetItem(
                    name = "参考图",
                    kind = AssetKind.IMAGE,
                    imagePath = assetFile.absolutePath
                )
            )

            assertEquals(
                scanned.canonicalPath,
                ImageReferenceResolver.tryResolveImagePath("photo_list.png", dir.absolutePath)!!.canonicalPath
            )
            assertEquals(
                scanned.canonicalPath,
                ImageReferenceResolver.tryResolveImagePath("photo_list", dir.absolutePath)!!.canonicalPath
            )
            assertEquals(
                namedNoExt.canonicalPath,
                ImageReferenceResolver.tryResolveImagePath(
                    "camera_roll.jpg", dir.absolutePath, listOf(extra.absolutePath)
                )!!.canonicalPath
            )
            assertEquals(
                assetFile.canonicalPath,
                ImageReferenceResolver.tryResolveImagePath(
                    "@参考图", dir.absolutePath, listOf(extra.absolutePath), assets
                )!!.canonicalPath
            )
            assertEquals(
                scanned.canonicalPath,
                ImageReferenceResolver.tryResolveImagePath(scanned.absolutePath, null)!!.canonicalPath
            )
            assertNull(ImageReferenceResolver.tryResolveImagePath("missing.png", dir.absolutePath))
            assertNull(ImageReferenceResolver.tryResolveImagePath("   ", dir.absolutePath))
        } finally {
            dir.deleteRecursively()
            extra.deleteRecursively()
        }
    }

    @Test
    fun resolveFromText_findsAssetMentionFileNamesAndReportsMissingNames() {
        val dir = tempDir()
        val extra = tempDir()
        try {
            val assetFile = file(extra, "ref.png", pngBytes)
            val second = file(dir, "attachments/second.png", pngBytes)
            val third = file(extra, "third.jpg", jpgBytes)
            val assets = listOf(
                AssetItem(name = "参考图", kind = AssetKind.IMAGE, imagePath = assetFile.absolutePath)
            )
            val text = "请打开 @参考图 和 second.png，再看看 third.jpg 以及 missing.png"

            val found = ImageReferenceResolver.resolveFromText(
                text = text,
                dataDirectory = dir.absolutePath,
                extraDirectories = listOf(extra.absolutePath),
                assets = assets
            )
            assertEquals(
                listOf(assetFile.canonicalPath, second.canonicalPath, third.canonicalPath),
                found.map { it.canonicalPath }
            )

            val limited = ImageReferenceResolver.resolveFromText(
                text = text,
                dataDirectory = dir.absolutePath,
                extraDirectories = listOf(extra.absolutePath),
                assets = assets,
                maxCount = 2
            )
            assertEquals(2, limited.size)
            assertEquals(assetFile.canonicalPath, limited[0].canonicalPath)

            val mentioned = ImageReferenceResolver.mentionedImageNames(text)
            assertTrue(mentioned.contains("second.png"))
            assertTrue(mentioned.contains("third.jpg"))
            assertTrue(mentioned.contains("missing.png"))
            assertFalse(mentioned.contains("@参考图"))
            assertTrue(ImageReferenceResolver.mentionedImageNames("没有图片名").isEmpty())
            assertTrue(ImageReferenceResolver.resolveFromText("普通文字", dir.absolutePath).isEmpty())
        } finally {
            dir.deleteRecursively()
            extra.deleteRecursively()
        }
    }

    private fun isoBmff(majorBrand: String, vararg compatibleBrands: String): ByteArray {
        val size = 16 + compatibleBrands.size * 4
        val out = ByteArray(size)
        out[0] = ((size shr 24) and 0xFF).toByte()
        out[1] = ((size shr 16) and 0xFF).toByte()
        out[2] = ((size shr 8) and 0xFF).toByte()
        out[3] = (size and 0xFF).toByte()
        "ftyp".toByteArray(Charsets.US_ASCII).copyInto(out, 4)
        majorBrand.toByteArray(Charsets.US_ASCII).copyInto(out, 8)
        // 12..15 为 minor_version（全 0）
        compatibleBrands.forEachIndexed { index, brand ->
            brand.toByteArray(Charsets.US_ASCII).copyInto(out, 16 + index * 4)
        }
        return out
    }

    @Test
    fun detectMime_recognizesHeicHeifAndAvifFromIsoBmffBrands() {
        assertEquals("image/heic", ImageSupport.detectMime(isoBmff("heic", "mif1", "heic")))
        assertEquals("image/heic", ImageSupport.detectMime(isoBmff("heix")))
        assertEquals("image/heic", ImageSupport.detectMime(isoBmff("mif1", "heic")))
        assertEquals("image/heif", ImageSupport.detectMime(isoBmff("mif1", "miaf")))
        assertEquals("image/avif", ImageSupport.detectMime(isoBmff("avif", "mif1")))
        assertNull(ImageSupport.detectMime(isoBmff("isom", "mp41")))
        assertTrue(ImageSupport.isSelectableImagePath("IMG_0001.HEIC"))
        assertTrue(ImageSupport.isSelectableImagePath("photo.heif"))
        assertFalse(ImageSupport.isSupportedImagePath("photo.heic"))
        assertTrue(ImageSupport.isHeifPath("photo.heic"))
        assertFalse(ImageSupport.isHeifPath("photo.jpg"))
        assertNull(ImageSupport.detectMime(byteArrayOf(0, 0, 0, 0, 0x66, 0x74, 0x79, 0x70)))
    }

    @Test
    fun exifOrientationTransform_mapsAllEightOrientations() {
        val expected = mapOf(
            1 to (0 to false),
            2 to (0 to true),
            3 to (180 to false),
            4 to (180 to true),
            5 to (90 to true),
            6 to (90 to false),
            7 to (270 to true),
            8 to (270 to false),
            0 to (0 to false),
            99 to (0 to false)
        )
        for ((orientation, pair) in expected) {
            val transform = ImageTransforms.fromExifOrientation(orientation)
            assertEquals("orientation=$orientation 角度", pair.first, transform.rotationDegrees)
            assertEquals("orientation=$orientation 镜像", pair.second, transform.flipHorizontal)
        }
    }
}