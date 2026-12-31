@file:OptIn(ExperimentalForeignApi::class)

package com.ps4smartcheat.platform

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.posix.localtime_r
import platform.posix.strftime
import platform.posix.tm

actual fun formatLocalTime(millis: Long, style: TimeStyle): String = memScoped {
    val pattern = when (style) {
        TimeStyle.LOG -> "%H:%M:%S"
        TimeStyle.FULL -> "%Y-%m-%d %H:%M:%S"
        TimeStyle.SHORT_TIME -> "%H:%M"
        TimeStyle.SHORT_DATE_TIME -> "%Y-%m-%d %H:%M"
    }
    val seconds = alloc<LongVar>().apply { value = millis.floorDiv(1000L) }
    val time = alloc<tm>()
    localtime_r(seconds.ptr, time.ptr)
    val text = allocArray<ByteVar>(64)
    strftime(text, 64u, pattern, time.ptr)
    text.toKString()
}
