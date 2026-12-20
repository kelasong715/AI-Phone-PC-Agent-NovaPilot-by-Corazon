package com.novapilot.agent

import com.novapilot.agent.core.AssetItem
import com.novapilot.agent.core.AssetKind
import com.novapilot.agent.data.AssetBackupResult
import com.novapilot.agent.data.AssetSaveResult
import com.novapilot.agent.data.AssetStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AssetStoreBackupTest {

    private val pngBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
    )

    private fun tempDir(): File = Files.createTempDirectory("nova-backup-test").toFile()

    private fun newStore(dir: File, now: () -> Long = { 1_700_000_000_000L }): AssetStore =
        AssetStore(File(dir, "assets.json"), File(dir, "assets"), now)

    private fun zipBytes(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun manifest(vararg assets: JSONObject): ByteArray =
        JSONObject().put("version", 1).put("assets", JSONArray(assets.toList())).toString().toByteArray()

    private fun textJson(name: String, content: String = "内容", id: String = "") = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("category", "测试")
        .put("kind", "TEXT")
        .put("content", content)
        .put("createdAt", 1000L)
        .put("updatedAt", 2000L)

    @Test
    fun exportAndImport_roundTripsTextAndImagesWithoutLocalPaths() {
        val root = tempDir()
        try {
            val srcDir = File(root, "src").apply { mkdirs() }
            val store1 = newStore(srcDir)
            assertTrue(store1.upsert(AssetItem(name = "周报模板", category = "工作", kind = AssetKind.TEXT, content = "本周完成")) is AssetSaveResult.Saved)
            val sourceImage = File(root, "photo.png").apply { writeBytes(pngBytes) }
            assertTrue(store1.upsert(AssetItem(name = "封面图", category = "设计", kind = AssetKind.IMAGE, content = "首页草图"), sourceImage) is AssetSaveResult.Saved)

            val exportedBytes = ByteArrayOutputStream().also { out ->
                val result = store1.exportBackup(out)
                assertEquals(AssetBackupResult.Exported(2, 0), result)
            }.toByteArray()

            val zipText = runCatching {
                java.util.zip.ZipInputStream(ByteArrayInputStream(exportedBytes)).use { zip ->
                    val texts = HashMap<String, String>()
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (!entry.isDirectory) texts[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
                    }
                    texts
                }
            }.getOrThrow()
            assertTrue(zipText.containsKey("assets.json"))
            assertTrue(zipText.keys.any { it.startsWith("images/") && it.endsWith(".png") })
            val manifestText = zipText.getValue("assets.json")
            assertFalse("备份不应写入本机绝对路径", manifestText.contains(srcDir.absolutePath))
            assertFalse("备份不应写入源图片绝对路径", manifestText.contains(sourceImage.absolutePath))

            val dstDir = File(root, "dst").apply { mkdirs() }
            val store2 = newStore(dstDir)
            val imported = store2.importBackup(ByteArrayInputStream(exportedBytes))
            assertEquals(AssetBackupResult.Imported(2, 0, 0, 0), imported)
            val restored = store2.snapshot()
            assertEquals(setOf("周报模板", "封面图"), restored.map { it.name }.toSet())
            assertEquals("本周完成", restored.first { it.name == "周报模板" }.content)
            val restoredImage = restored.first { it.name == "封面图" }
            val originalImage = store1.snapshot().first { it.name == "封面图" }
            assertEquals(AssetKind.IMAGE, restoredImage.kind)
            assertEquals("首页草图", restoredImage.content)
            assertEquals("设计", restoredImage.category)
            assertEquals(originalImage.createdAt, restoredImage.createdAt)
            assertEquals(originalImage.updatedAt, restoredImage.updatedAt)
            assertTrue(File(restoredImage.imagePath).isFile)
            assertTrue(File(restoredImage.imagePath).readBytes().contentEquals(pngBytes))
            assertTrue(File(restoredImage.imagePath).canonicalFile.parentFile == File(dstDir, "assets").canonicalFile)

            // 再次导入同一份备份：重名全部跳过，不覆盖、不产生重复文件
            val filesBefore = File(dstDir, "assets").listFiles()!!.size
            val again = store2.importBackup(ByteArrayInputStream(exportedBytes))
            assertEquals(AssetBackupResult.Imported(0, skippedDuplicates = 2), again)
            assertEquals(2, store2.snapshot().size)
            assertEquals(filesBefore, File(dstDir, "assets").listFiles()!!.size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun importBackup_skipsInvalidAndDuplicateEntriesAndReportsCounts() {
        val root = tempDir()
        try {
            val dir = File(root, "store").apply { mkdirs() }
            val store = newStore(dir)
            val missingImage = JSONObject()
                .put("name", "坏图")
                .put("category", "")
                .put("kind", "IMAGE")
                .put("content", "说明")
                .put("imageEntry", "images/not_found.png")
            val badText = textJson("空文本", "   ")
            val tooLong = textJson("名".repeat(AssetItem.MAX_NAME_CHARS + 1))
            val manifest = manifest(
                textJson("有效文本", "正文"),
                textJson("有效文本", "重复项"),
                badText,
                missingImage,
                tooLong
            )
            val zip = zipBytes(mapOf("assets.json" to manifest))
            val result = store.importBackup(ByteArrayInputStream(zip))
            assertEquals(AssetBackupResult.Imported(1, skippedDuplicates = 1, skippedInvalid = 3), result)
            assertEquals(listOf("有效文本"), store.snapshot().map { it.name })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun importBackup_respectsMaxAssetLimit() {
        val root = tempDir()
        try {
            val dir = File(root, "full").apply { mkdirs() }
            val existing = (1..AssetStore.MAX_ASSETS).map { index ->
                AssetItem(
                    id = "id-$index",
                    name = "已有$index",
                    kind = AssetKind.TEXT,
                    content = "内容$index",
                    createdAt = index.toLong(),
                    updatedAt = index.toLong()
                )
            }
            File(dir, "assets.json").writeText(AssetStore.encodeAssets(existing), Charsets.UTF_8)
            val store = newStore(dir)
            assertEquals(AssetStore.MAX_ASSETS, store.snapshot().size)

            val manifest = manifest(textJson("新增A"), textJson("新增B"), textJson("新增C"))
            val result = store.importBackup(ByteArrayInputStream(zipBytes(mapOf("assets.json" to manifest))))
            assertEquals(AssetBackupResult.Imported(0, skippedLimit = 3), result)
            assertEquals(AssetStore.MAX_ASSETS, store.snapshot().size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun importBackup_rejectsUnsafePathsAndMalformedArchives() {
        val root = tempDir()
        try {
            val store = newStore(File(root, "store").apply { mkdirs() })
            val traversal = zipBytes(
                mapOf(
                    "../evil.txt" to "bad".toByteArray(),
                    "assets.json" to manifest()
                )
            )
            val r1 = store.importBackup(ByteArrayInputStream(traversal))
            assertTrue(r1 is AssetBackupResult.Error)
            assertTrue((r1 as AssetBackupResult.Error).message.contains("不安全"))

            val missingManifest = store.importBackup(ByteArrayInputStream(zipBytes(mapOf("images/a.png" to pngBytes))))
            assertTrue(missingManifest is AssetBackupResult.Error)
            assertTrue((missingManifest as AssetBackupResult.Error).message.contains("assets.json"))

            val badJson = store.importBackup(ByteArrayInputStream(zipBytes(mapOf("assets.json" to "{not-json".toByteArray()))))
            assertTrue(badJson is AssetBackupResult.Error)
            assertTrue((badJson as AssetBackupResult.Error).message.contains("损坏"))

            val badVersion = store.importBackup(
                ByteArrayInputStream(zipBytes(mapOf("assets.json" to JSONObject().put("version", 99).toString().toByteArray())))
            )
            assertTrue(badVersion is AssetBackupResult.Error)
            assertTrue((badVersion as AssetBackupResult.Error).message.contains("版本"))

            val notZip = store.importBackup(ByteArrayInputStream("plain text".toByteArray()))
            assertTrue(notZip is AssetBackupResult.Error)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun exportBackup_skipsImageAssetWhoseFileIsMissing() {
        val root = tempDir()
        try {
            val dir = File(root, "store").apply { mkdirs() }
            val store = newStore(dir)
            val source = File(root, "a.png").apply { writeBytes(pngBytes) }
            assertTrue(store.upsert(AssetItem(name = "图片", kind = AssetKind.IMAGE), source) is AssetSaveResult.Saved)
            assertTrue(store.upsert(AssetItem(name = "文本", kind = AssetKind.TEXT, content = "文字")) is AssetSaveResult.Saved)
            val image = store.snapshot().first { it.kind == AssetKind.IMAGE }
            assertTrue(File(image.imagePath).delete())

            val out = ByteArrayOutputStream()
            val result = store.exportBackup(out)
            assertEquals(AssetBackupResult.Exported(1, skippedMissingImages = 1), result)
        } finally {
            root.deleteRecursively()
        }
    }
}