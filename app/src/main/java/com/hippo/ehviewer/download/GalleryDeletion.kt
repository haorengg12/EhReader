// Copyright (C) 2026 haorengg12. SPDX-License-Identifier: GPL-3.0-only
package com.hippo.ehviewer.download

import com.hippo.ehviewer.dao.DownloadDirname
import java.io.IOException

internal enum class DeletionStatus { DELETED, SKIPPED, FAILED }

internal data class GalleryDeletionResult(
    val gid: Long,
    val status: DeletionStatus,
    val filesDeleted: Boolean = false,
    val filesMayBePartial: Boolean = false,
    val error: Exception? = null,
)

/** 保存已定位的目录身份，删除前复核；整目录交给存储后端处理。 */
internal class GalleryDirectory(private val file: GalleryFile) {
    private val identity = file.identity

    init {
        check(!file.isSymbolicLink && file.isDirectory) { "Invalid gallery directory" }
    }

    fun delete(): Boolean = !file.isSymbolicLink && file.identity == identity && file.isDirectory && file.deleteDirectory()
}

/** 仅定位对应 GID 的缓存目录与画廊目录；缺失视为已清理，列举父目录失败不能视为缺失。 */
internal class GalleryDeletionPlan private constructor(private val directories: List<GalleryDirectory>) {
    fun delete() {
        for (directory in directories) {
            check(directory.delete()) { "Cannot delete gallery directory" }
        }
    }

    companion object {
        fun capture(location: DownloadDirname, openRoot: (String) -> GalleryFile?): GalleryDeletionPlan {
            require(location.gid > 0)
            val path = DownloadLayout.segments(location.dirname ?: throw IOException("Missing gallery path"))
            check(path.size == 2 && path[0] in DownloadLayout.categories + "unknown" && path[1] == location.gid.toString()) { "Invalid gallery path" }
            val root = openRoot(location.rootUri ?: throw IOException("Missing authorized root")) ?: throw IOException("Download root unavailable")
            check(!root.isSymbolicLink && root.isDirectory && root.canWrite()) { "Download root permission lost" }
            fun child(parent: GalleryFile, name: String): GalleryFile? {
                check(!parent.isSymbolicLink && parent.isDirectory) { "Invalid parent directory" }
                val children = parent.listFiles() ?: throw IOException("Cannot enumerate gallery path")
                val matches = children.filter { it.name == name }
                check(matches.size <= 1) { "Ambiguous gallery path" }
                return matches.singleOrNull()?.also { check(!it.isSymbolicLink && it.isDirectory) { "Invalid gallery directory" } }
            }
            val gallery = child(root, path[0])?.let { child(it, path[1]) }
            val cache = child(root, GalleryReadCache.DIRECTORY)?.let { child(it, path[1]) }
            return GalleryDeletionPlan(listOfNotNull(cache, gallery).map(::GalleryDirectory))
        }
    }
}

/** 文件与数据库不能共同回滚；把部分清理和文件已删但事务失败分别返回，供逐项报告和幂等重试。 */
internal fun deleteGallery(
    gid: Long,
    location: DownloadDirname?,
    deleteFiles: Boolean,
    capture: (DownloadDirname) -> GalleryDeletionPlan,
    commit: () -> Boolean,
): GalleryDeletionResult {
    var filesDeleted = false
    var attempted = false
    return try {
        if (deleteFiles && location != null) {
            val plan = capture(location.copy())
            attempted = true
            plan.delete()
            filesDeleted = true
        }
        GalleryDeletionResult(gid, if (commit()) DeletionStatus.DELETED else DeletionStatus.SKIPPED, filesDeleted)
    } catch (error: Exception) {
        if (error is java.util.concurrent.CancellationException) throw error
        GalleryDeletionResult(gid, DeletionStatus.FAILED, filesDeleted, attempted && !filesDeleted, error)
    }
}
