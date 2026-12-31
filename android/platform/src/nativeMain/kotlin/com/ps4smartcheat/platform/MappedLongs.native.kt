@file:OptIn(ExperimentalForeignApi::class)

package com.ps4smartcheat.platform

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toLong
import okio.IOException
import okio.Path
import platform.posix.MAP_PRIVATE
import platform.posix.O_RDONLY
import platform.posix.PROT_READ
import platform.posix.mmap
import platform.posix.munmap
import platform.posix.open

actual class MappedLongs actual constructor(path: Path) : Closeable {
    private val bytes = path.fileSize()
    private var data: CPointer<LongVar>? = if (bytes < 8) null else {
        val fd = open(path.toString(), O_RDONLY)
        if (fd < 0) throw IOException("Cannot open ${path.name}")
        val p = mmap(null, bytes.convert(), PROT_READ, MAP_PRIVATE, fd, 0)
        platform.posix.close(fd)
        if (p == null || p.toLong() == -1L) throw IOException("Cannot map ${path.name}")
        p.reinterpret()
    }

    actual operator fun get(index: Int): Long {
        if (index < 0 || index >= bytes / 8) throw IndexOutOfBoundsException("$index")
        return (data ?: throw IllegalStateException("closed"))[index]
    }

    actual override fun close() {
        data?.let { munmap(it, bytes.convert()) }
        data = null
    }
}
