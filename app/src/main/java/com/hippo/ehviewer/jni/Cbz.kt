/* Copyright 2026 haorengg12. Licensed under GPL-3.0-or-later. */
package com.hippo.ehviewer.jni

import com.hippo.ehviewer.download.CbzMapping
import com.hippo.unifile.UniFile
import java.nio.ByteBuffer

private external fun openCbz(fd: Int): Long
private external fun seekCbzPage(handle: Long, index: Int, name: String): Int
private external fun readCbzPage(handle: Long, buffer: ByteBuffer): Boolean
private external fun closeCbz(handle: Long)

/** fd 只在建立只读映射时使用，游标由所属画廊的 CbzReader 串行访问。 */
internal fun mapCbz(file: UniFile): CbzMapping? {
    val handle = file.openFileDescriptor("r").use { openCbz(it.fd) }
    if (handle == 0L) return null
    return object : CbzMapping {
        override fun read(index: Int, name: String): ByteBuffer? {
            val size = seekCbzPage(handle, index, name)
            // 来源可能是导入的归档，异常或超大条目交给原有流式校验路径。
            if (size !in 1..(128 * 1024 * 1024)) return null
            return ByteBuffer.allocateDirect(size).takeIf { readCbzPage(handle, it) }
        }

        override fun close() = closeCbz(handle)
    }
}
