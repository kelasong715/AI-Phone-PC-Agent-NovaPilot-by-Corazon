package com.novapilot.agent

import com.novapilot.agent.core.AttachmentRef
import com.novapilot.agent.core.ChatMessage
import com.novapilot.agent.core.Conversation
import com.novapilot.agent.core.MessageRole
import com.novapilot.agent.core.MessageStatus
import com.novapilot.agent.data.AttachmentCleanup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AttachmentCleanupTest {

    private fun file(dir: File, name: String, content: String = "x"): File {
        dir.mkdirs()
        return File(dir, name).apply { writeText(content) }
    }

    @Test
    fun cleanupOrphans_keepsReferencedAndProtectedAttachmentsAndDeletesOrphans() {
        val root = Files.createTempDirectory("nova-cleanup").toFile()
        try {
            val attachments = File(root, "attachments")
            val assets = File(root, "assets")
            val live = file(attachments, "att_live.jpg", "live")
            val pending = file(attachments, "att_pending.jpg", "pending")
            val orphan = file(attachments, "att_orphan.jpg", "orphan")
            val autoOrphan = file(attachments, "auto_ref_old.jpg", "auto")
            val assetFile = file(assets, "asset_1.jpg", "asset")

            val conversation = Conversation(
                id = "c1",
                title = "测试",
                createdAt = 1L,
                updatedAt = 2L,
                messages = listOf(
                    ChatMessage(
                        role = MessageRole.USER,
                        content = "看图",
                        status = MessageStatus.DONE,
                        attachments = listOf(
                            AttachmentRef(
                                fileName = "live.jpg",
                                localPath = live.absolutePath,
                                mimeType = "image/jpeg",
                                source = "user"
                            ),
                            AttachmentRef(
                                fileName = "asset.jpg",
                                localPath = assetFile.absolutePath,
                                mimeType = "image/jpeg",
                                source = "asset"
                            )
                        )
                    )
                )
            )

            val stats = AttachmentCleanup.cleanupOrphans(
                filesDir = root,
                conversations = listOf(conversation),
                protectedPaths = setOf(pending.absolutePath),
                cleanupStaged = false
            )

            assertEquals(2, stats.deletedAttachments)
            assertTrue(stats.bytesFreed > 0)
            assertTrue("被会话引用的附件必须保留", live.exists())
            assertTrue("待发图片受保护必须保留", pending.exists())
            assertFalse("孤立附件应删除", orphan.exists())
            assertFalse("旧自动识别附件应删除", autoOrphan.exists())
            assertTrue("assets 目录不在清理范围", assetFile.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun cleanupStaged_onlyRemovesExpiredTemporaryImagesWhenEnabled() {
        val root = Files.createTempDirectory("nova-cleanup-staged").toFile()
        try {
            val attachments = File(root, "attachments")
            val staged = File(root, "staged_assets")
            val liveAtt = file(attachments, "att_live.jpg", "live")
            val oldStaged = file(staged, "stage_old.jpg", "old")
            val freshStaged = file(staged, "stage_new.jpg", "new")
            val now = System.currentTimeMillis()
            oldStaged.setLastModified(now - 25L * 60L * 60L * 1000L)
            freshStaged.setLastModified(now - 60L * 1000L)

            val conversation = Conversation(
                id = "c1",
                title = "测试",
                createdAt = 1L,
                updatedAt = 2L,
                messages = listOf(
                    ChatMessage(
                        role = MessageRole.USER,
                        content = "",
                        status = MessageStatus.DONE,
                        attachments = listOf(
                            AttachmentRef("live.jpg", liveAtt.absolutePath, "image/jpeg", "user")
                        )
                    )
                )
            )

            val keepStats = AttachmentCleanup.cleanupOrphans(
                filesDir = root,
                conversations = listOf(conversation),
                cleanupStaged = false,
                now = now
            )
            assertEquals(0, keepStats.deletedAttachments)
            assertEquals(0, keepStats.deletedStaged)
            assertTrue(oldStaged.exists())

            val cleanupStats = AttachmentCleanup.cleanupOrphans(
                filesDir = root,
                conversations = listOf(conversation),
                cleanupStaged = true,
                now = now
            )
            assertEquals(0, cleanupStats.deletedAttachments)
            assertEquals(1, cleanupStats.deletedStaged)
            assertFalse("超过 24 小时的临时图片应删除", oldStaged.exists())
            assertTrue("24 小时内的临时图片应保留", freshStaged.exists())
            assertTrue(liveAtt.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}