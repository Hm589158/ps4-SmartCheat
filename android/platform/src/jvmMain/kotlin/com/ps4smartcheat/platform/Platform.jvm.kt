package com.ps4smartcheat.platform

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import okio.FileSystem
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock

actual val ioDispatcher: CoroutineDispatcher get() = Dispatchers.IO
actual fun currentTimeMillis(): Long = System.currentTimeMillis()
actual fun nanoTime(): Long = System.nanoTime()
actual fun sleep(millis: Long) = Thread.sleep(millis)
actual fun randomId(): String = UUID.randomUUID().toString()
actual val fileSystem: FileSystem = FileSystem.SYSTEM

actual class Lock {
    private val lock = ReentrantLock()
    actual fun lock() = lock.lock()
    actual fun unlock() = lock.unlock()
}

actual val temporaryDirectory: okio.Path get() = FileSystem.SYSTEM_TEMPORARY_DIRECTORY

actual fun sleepNanos(nanos: Long) = java.util.concurrent.locks.LockSupport.parkNanos(nanos)

actual class BackgroundThread actual constructor(name: String, block: () -> Unit) {
    private val t = kotlin.concurrent.thread(name = name, isDaemon = true, block = block)
    actual val isAlive: Boolean get() = t.isAlive
    actual fun join(millis: Long) = t.join(millis)
}

actual class MappedLongs actual constructor(path: okio.Path) : Closeable {
    private val buffer = java.io.RandomAccessFile(path.toFile(), "r").use { f ->
        f.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, f.length()).order(java.nio.ByteOrder.LITTLE_ENDIAN).asLongBuffer()
    }
    actual operator fun get(index: Int): Long = buffer.get(index)
    actual override fun close() {} // unmapped by the garbage collector
}

actual fun formatLocalTime(millis: Long, style: TimeStyle): String = when (style) {
    TimeStyle.LOG -> java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
    TimeStyle.FULL -> java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
    TimeStyle.SHORT_TIME -> java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
    TimeStyle.SHORT_DATE_TIME -> java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
}.format(java.util.Date(millis))

actual fun onUncaughtError(report: (thread: String, error: Throwable) -> Unit) {
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
        runCatching { report(thread.name, error) }
        previous?.uncaughtException(thread, error)
    }
}
