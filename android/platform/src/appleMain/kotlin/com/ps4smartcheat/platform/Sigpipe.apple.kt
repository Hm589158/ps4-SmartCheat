@file:OptIn(ExperimentalForeignApi::class)

package com.ps4smartcheat.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.setsockopt

internal actual fun quietSigpipe(fd: Int): Unit = memScoped {
    val on = alloc<IntVar>().apply { value = 1 }
    setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, on.ptr, sizeOf<IntVar>().convert())
}
internal actual val sendFlags: Int = 0
