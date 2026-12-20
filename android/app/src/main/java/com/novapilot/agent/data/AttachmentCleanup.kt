package com.novapilot.agent.data

import com.novapilot.agent.core.Conversation
import java.io.File

data class AttachmentCleanupStats(
    val deletedAttachments: Int = 0,
    val deletedStaged: Int = 0,
    val bytesFreed: Long = 0L
)

/**
 * 引用式清理应用私有目录里的孤立图片：
 * - attachments/：只删除不再被任何会话附件或当前待发列表引用的文件；
 * - staged_assets/：仅在应用启动清理时删除超过 24 小时的遗留临时文件。
 * 纯 java.io 实现，便于 JVM 单测；调用方负责在 IO 线程执行，且不要传入 files/assets/ 目录。
 */
object AttachmentCleanup {
    const val STAGED_MAX_AGE_MS: Long = 24L * 60L * 60L * 1000L

    fun cleanupOrphans(
        filesDir: File,
        conversations: List<Conversation>,
        protectedPaths: Set<String> = emptySet(),
        cleanupStaged: Boolean = false,
        now: Long = System.currentTimeMillis(),
        stagedMaxAgeMs: Long = STAGED_MAX_AGE_MS
    ): AttachmentCleanupStats {
        val referenced = HashSet<String>()
        for (conversation in conversations) {
            for (message in conversation.messages) {
                for (attachment in message.attachments) {
                    val path = attachment.localPath
                    if (path.isNotBlank()) referenced.add(canonicalPath(File(path)))
                }
            }
        }
        protectedPaths.forEach { path ->
            if (path.isNotBlank()) referenced.add(canonicalPath(File(path)))
        }

        var deletedAttachments = 0
        var deletedStaged = 0
        var bytesFreed = 0L

        val attachmentsDir = File(filesDir, AttachmentFiles.ATTACHMENTS_DIR)
        if (attachmentsDir.isDirectory) {
            val dirCanonical = canonicalPath(attachmentsDir)
            attachmentsDir.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                if (fileCanonicalParent(file, dirCanonical) && canonicalPath(file) !in referenced) {
                    val size = file.length()
                    if (file.delete()) {
                        deletedAttachments++
                        bytesFreed += size
                    }
                }
            }
        }

        if (cleanupStaged) {
            val stagedDir = File(filesDir, AttachmentFiles.STAGED_DIR)
            if (stagedDir.isDirectory) {
                val dirCanonical = canonicalPath(stagedDir)
                val cutoff = now - stagedMaxAgeMs.coerceAtLeast(0L)
                stagedDir.listFiles()?.forEach { file ->
                    if (!file.isFile) return@forEach
                    val modified = file.lastModified()
                    if (fileCanonicalParent(file, dirCanonical) && (modified <= 0L || modified < cutoff)) {
                        val size = file.length()
                        if (file.delete()) {
                            deletedStaged++
                            bytesFreed += size
                        }
                    }
                }
            }
        }

        return AttachmentCleanupStats(deletedAttachments, deletedStaged, bytesFreed)
    }

    private fun canonicalPath(file: File): String =
        runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)

    private fun fileCanonicalParent(file: File, dirCanonical: String): Boolean =
        runCatching { file.canonicalFile.parentFile?.path == dirCanonical }.getOrDefault(false)
}