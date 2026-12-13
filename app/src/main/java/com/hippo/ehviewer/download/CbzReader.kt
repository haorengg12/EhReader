/* Copyright 2026 haorengg12. Licensed under GPL-3.0-or-later. */
package com.hippo.ehviewer.download

import java.nio.ByteBuffer
import java.security.MessageDigest

internal interface CbzMapping : AutoCloseable {
    fun read(index: Int, name: String): ByteBuffer?
}

/** 每个 Spider 独占一个会话。首次请求才定位 SAF 文件和解析清单，预取只检查页名。 */
internal class CbzReader(
    private val gid: Long,
    private val files: GalleryFiles,
    private val open: (GalleryFile) -> CbzMapping?,
) : AutoCloseable {
    @Volatile
    private var pages: List<String>? = null
    private var mapping: CbzMapping? = null
    private var closed = false

    val isOpen get() = pages != null

    private fun page(index: Int): String {
        check(!closed) { "CBZ reader closed" }
        val entries = pages ?: checkNotNull(
            files.withArchive(gid) { location, _, archive ->
                val manifest = checkNotNull(location.manifest).lines()
                check(manifest.size == location.expectedPages) { "CBZ page count mismatch" }
                mapping = open(archive)
                pages = manifest
                manifest
            },
        )
        val item = entries[index]
        val name = item.substringBefore(':')
        check(DownloadLayout.pagePattern.matches(name) && name.substringBefore('.').toInt() == index + 1) { "Invalid CBZ manifest" }
        return item
    }

    @Synchronized
    fun name(index: Int): String = page(index).substringBefore(':')

    /** 返回 null 表示存储端或条目需要流式回退。校验失败不能把损坏的页面交给解码器。 */
    @Synchronized
    fun read(index: Int): ByteBuffer? {
        val item = page(index)
        val buffer = mapping?.read(index, item.substringBefore(':')) ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(buffer.duplicate())
        check(digest.digest().toHexString() == item.substringAfter(':')) { "CBZ page digest mismatch" }
        return buffer
    }

    private fun reset() {
        mapping?.close()
        mapping = null
        pages = null
    }

    /** 成功或回滚后都按主库重新打开，换包期间不能重新映射旧文件。 */
    @Synchronized
    fun refresh(replace: () -> Unit) {
        check(!closed)
        reset()
        replace()
    }

    @Synchronized
    override fun close() {
        closed = true
        reset()
    }
}
