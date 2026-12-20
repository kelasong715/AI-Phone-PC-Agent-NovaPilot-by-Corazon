package com.novapilot.agent

import com.novapilot.agent.core.AssetItem
import com.novapilot.agent.core.AssetKind
import com.novapilot.agent.data.AssetSaveResult
import com.novapilot.agent.data.AssetStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AssetStoreTest {

    private val pngBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
    )
    private val jpgBytes = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 0x4A, 0x46
    )

    private class Fixture {
        val root: File = Files.createTempDirectory("nova-asset-store").toFile()
        val file = File(root, "assets.json")
        val assetsDir = File(root, "assets")
        var clock = 1000L
        fun store() = AssetStore(file, assetsDir, now = { clock })
        fun cleanup() {
            root.deleteRecursively()
        }
    }

    private fun Fixture.writeFile(name: String, bytes: ByteArray): File {
        val out = File(root, name)
        out.writeBytes(bytes)
        return out
    }

    private fun saved(result: AssetSaveResult): AssetItem {
        assertTrue("Expected Saved but got $result", result is AssetSaveResult.Saved)
        return (result as AssetSaveResult.Saved).asset
    }

    private fun error(result: AssetSaveResult): String {
        assertTrue("Expected Error but got $result", result is AssetSaveResult.Error)
        return (result as AssetSaveResult.Error).message
    }

    @Test
    fun createsUpdatesAndPersistsTextAssets() {
        val f = Fixture()
        try {
            val store = f.store()
            val created = saved(
                store.upsert(
                    AssetItem(
                        id = "",
                        name = "  周报模板  ",
                        category = " 工作 ",
                        kind = AssetKind.TEXT,
                        content = "  本周完成：登录模块  "
                    )
                )
            )
            assertTrue(created.id.isNotBlank())
            assertEquals("周报模板", created.name)
            assertEquals("工作", created.category)
            assertEquals("本周完成：登录模块", created.content)
            assertEquals(AssetKind.TEXT, created.kind)
            assertEquals("", created.imagePath)
            assertEquals(1000L, created.createdAt)
            assertEquals(1000L, created.updatedAt)
            assertEquals(listOf(created), store.snapshot())
            assertTrue(f.file.exists())

            val reloaded = f.store()
            assertEquals(listOf(created), reloaded.snapshot())

            f.clock = 2000L
            val updated = saved(
                reloaded.upsert(created.copy(name = "周报模板V2", content = "新内容"))
            )
            assertEquals(created.id, updated.id)
            assertEquals("周报模板V2", updated.name)
            assertEquals("新内容", updated.content)
            assertEquals(1000L, updated.createdAt)
            assertEquals(2000L, updated.updatedAt)
            assertEquals(1, reloaded.snapshot().size)
            assertEquals(listOf(updated), f.store().snapshot())
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun validatesTextFieldsAndRejectsDuplicateNamesIgnoringCase() {
        val f = Fixture()
        try {
            val store = f.store()
            assertTrue(error(store.upsert(AssetItem(name = " ", content = "x"))).contains("名称"))
            assertTrue(error(store.upsert(AssetItem(name = "字".repeat(41), content = "x"))).contains("40"))
            assertTrue(error(store.upsert(AssetItem(name = "ok", category = "类".repeat(21), content = "x"))).contains("20"))
            assertTrue(error(store.upsert(AssetItem(name = "ok", content = "字".repeat(20001)))).contains("20000"))
            assertTrue(error(store.upsert(AssetItem(name = "ok", content = "   "))).contains("正文"))
            assertTrue(store.snapshot().isEmpty())
            assertFalse(f.file.exists())

            val first = saved(store.upsert(AssetItem(name = "MyNote", content = "第一份")))
            assertTrue(error(store.upsert(AssetItem(name = "mynote", content = "第二份"))).contains("同名"))
            assertEquals(1, store.snapshot().size)

            // 同一 id 更新（即便改名/大小写不同）不受重名限制
            val same = saved(store.upsert(first.copy(name = "MYNOTE", content = "更新同一条")))
            assertEquals(first.id, same.id)
            assertEquals("MYNOTE", same.name)
            assertEquals("更新同一条", same.content)
            assertEquals(1, store.snapshot().size)

            val second = saved(store.upsert(AssetItem(name = "其他", content = "内容")))
            assertTrue(error(store.upsert(first.copy(id = second.id, name = "mynote"))).contains("同名"))
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun enforcesMaxAssetsButStillAllowsUpdatingExisting() {
        val f = Fixture()
        try {
            val items = (0 until AssetStore.MAX_ASSETS).map { i ->
                AssetItem(
                    id = "id-$i",
                    name = "资源$i",
                    kind = AssetKind.TEXT,
                    content = "内容$i",
                    createdAt = 1000L + i,
                    updatedAt = 1000L + i
                )
            }
            f.file.writeText(AssetStore.encodeAssets(items), Charsets.UTF_8)
            f.clock = 5000L
            val store = f.store()
            assertEquals(AssetStore.MAX_ASSETS, store.snapshot().size)

            val rejected = error(store.upsert(AssetItem(name = "第201项", content = "超限")))
            assertTrue(rejected.contains("最多保存 ${AssetStore.MAX_ASSETS} 项"))

            val target = store.snapshot().first { it.id == "id-0" }
            val updated = saved(store.upsert(target.copy(content = "已更新")))
            assertEquals("id-0", updated.id)
            assertEquals(AssetStore.MAX_ASSETS, store.snapshot().size)
            assertEquals(5000L, updated.updatedAt)
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun imageAssets_importCopyReplaceRetainAndDeleteOwnedFiles() {
        val f = Fixture()
        try {
            val store = f.store()
            val pick1 = f.writeFile("pick.png", pngBytes)
            val created = saved(
                store.upsert(
                    AssetItem(name = "设计稿", category = "界面", kind = AssetKind.IMAGE, content = "首页按钮在右下角"),
                    imageSourceFile = pick1
                )
            )
            assertEquals(AssetKind.IMAGE, created.kind)
            assertEquals("首页按钮在右下角", created.content)
            assertTrue(created.hasImage)
            val img1 = File(created.imagePath)
            assertTrue(img1.isFile)
            assertEquals(f.assetsDir.canonicalFile, img1.canonicalFile.parentFile)
            assertEquals(pngBytes.toList(), img1.readBytes().toList())
            assertTrue(created.imagePath.endsWith(".png"))

            // 不换图只改名称/备注：保留原图片路径
            f.clock = 2500L
            val renamed = saved(store.upsert(created.copy(name = "设计稿V2", content = "新说明"), null))
            assertEquals(img1.canonicalPath, File(renamed.imagePath).canonicalPath)
            assertTrue(img1.isFile)
            assertEquals(created.createdAt, renamed.createdAt)
            assertEquals(2500L, renamed.updatedAt)

            // 换图：复制新图并删除旧副本
            f.clock = 3000L
            val pick2 = f.writeFile("pick2.jpg", jpgBytes)
            val replaced = saved(store.upsert(renamed.copy(name = "设计稿V2", content = ""), pick2))
            val img2 = File(replaced.imagePath)
            assertTrue(img2.isFile)
            assertNotEquals(img1.canonicalPath, img2.canonicalPath)
            assertTrue(img2.name.endsWith(".jpg"))
            assertFalse("旧图片副本应在保存成功后清理", img1.exists())
            assertEquals(1, store.snapshot().size)
            assertEquals("", replaced.content)
            assertEquals(created.createdAt, replaced.createdAt)

            // 删除资源同时删除图片副本
            assertTrue(store.delete(replaced.id))
            assertFalse(img2.exists())
            assertFalse(store.delete(replaced.id))
            assertTrue(store.snapshot().isEmpty())
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun imageAssets_rejectMissingOrInvalidSources() {
        val f = Fixture()
        try {
            val store = f.store()
            assertTrue(error(store.upsert(AssetItem(name = "无图", kind = AssetKind.IMAGE))).contains("选择一张图片"))

            val fake = f.writeFile("fake.png", "this is not an image".toByteArray())
            assertTrue(error(store.upsert(AssetItem(name = "假图", kind = AssetKind.IMAGE), fake)).contains("不是有效的图片"))
            assertTrue(store.snapshot().isEmpty())

            val badExt = f.writeFile("image.heic", pngBytes)
            assertTrue(error(store.upsert(AssetItem(name = "HEIC", kind = AssetKind.IMAGE), badExt)).contains("格式不支持"))

            val missing = AssetItem(name = "丢失的图", kind = AssetKind.IMAGE, imagePath = File(f.root, "nope.png").absolutePath)
            assertTrue(error(store.upsert(missing)).contains("原图片文件已不存在"))

            // 已保存图片后来被外部删除：编辑时要求重选，不能保存成坏路径
            val good = f.writeFile("good.png", pngBytes)
            val savedImage = saved(store.upsert(AssetItem(name = "好图", kind = AssetKind.IMAGE), good))
            val stored = File(savedImage.imagePath)
            assertTrue(stored.delete())
            assertTrue(error(store.upsert(savedImage.copy(name = "好图2"), null)).contains("原图片文件已不存在"))
            assertEquals(1, store.snapshot().size)
            assertEquals("好图", store.snapshot().first().name)
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun corruptFileIsBackedUpAndDecodedWithSanitization() {
        val f = Fixture()
        try {
            f.file.writeText("{broken json", Charsets.UTF_8)
            val store = f.store()
            assertTrue(store.snapshot().isEmpty())
            val backup = File(f.root, "assets.json.corrupt")
            assertTrue(backup.isFile)
            assertEquals("{broken json", backup.readText(Charsets.UTF_8))
            assertFalse(f.file.exists())

            // 解码时过滤缺 id/名称的条目，截断超长字段，未知类型回退为文本
            val raw = JSONArray()
                .put(JSONObject().put("name", "无id").put("content", "x"))
                .put(JSONObject().put("id", "no-name").put("name", "   "))
                .put(
                    JSONObject()
                        .put("id", "ok")
                        .put("name", "名".repeat(60))
                        .put("category", "类".repeat(30))
                        .put("kind", "UNKNOWN")
                        .put("content", "文".repeat(20050))
                        .put("imagePath", "  /tmp/a.png  ")
                        .put("createdAt", 100L)
                        .put("updatedAt", 0L)
                )
                .toString()
            val decoded = AssetStore.decodeAssets(raw)
            assertEquals(1, decoded.size)
            val item = decoded.first()
            assertEquals("ok", item.id)
            assertEquals(AssetItem.MAX_NAME_CHARS, item.name.length)
            assertEquals(AssetItem.MAX_CATEGORY_CHARS, item.category.length)
            assertEquals(AssetKind.TEXT, item.kind)
            assertEquals(AssetItem.MAX_CONTENT_CHARS, item.content.length)
            assertEquals("/tmp/a.png", item.imagePath)
            assertEquals(100L, item.createdAt)
            assertEquals(100L, item.updatedAt)
            assertTrue(AssetStore.decodeAssets("not json").isEmpty())
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun encodeDecodeAssets_roundTripsAllFields() {
        val items = listOf(
            AssetItem(
                id = "t1",
                name = "模板",
                category = "工作",
                kind = AssetKind.TEXT,
                content = "内容",
                imagePath = "",
                createdAt = 10L,
                updatedAt = 20L
            ),
            AssetItem(
                id = "i1",
                name = "图",
                category = "",
                kind = AssetKind.IMAGE,
                content = "说明",
                imagePath = "/tmp/a.png",
                createdAt = 30L,
                updatedAt = 40L
            )
        )
        val encoded = AssetStore.encodeAssets(items)
        val decoded = AssetStore.decodeAssets(encoded)
        assertEquals(items, decoded)
        assertNotNull(decoded[1].imagePath)
        assertNull(AssetStore.decodeAssets("[]").firstOrNull())
    }
}