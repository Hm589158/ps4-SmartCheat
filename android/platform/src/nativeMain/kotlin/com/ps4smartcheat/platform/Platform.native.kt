@file:OptIn(ExperimentalForeignApi::class, ExperimentalTime::class, ExperimentalUuidApi::class, ExperimentalNativeApi::class, ObsoleteWorkersApi::class)

package com.ps4smartcheat.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.free
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import okio.FileSystem
import okio.SYSTEM
import platform.posix.PTHREAD_MUTEX_RECURSIVE
import platform.posix.pthread_mutex_destroy
import platform.posix.pthread_mutex_init
import platform.posix.pthread_mutex_lock
import platform.posix.pthread_mutex_t
import platform.posix.pthread_mutex_unlock
import platform.posix.pthread_mutexattr_destroy
import platform.posix.pthread_mutexattr_init
import platform.posix.pthread_mutexattr_settype
import platform.posix.pthread_mutexattr_t
import platform.posix.sched_yield
import platform.posix.usleep
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.createCleaner
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.TimeSource
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

actual val ioDispatcher: CoroutineDispatcher get() = Dispatchers.IO
actual fun currentTimeMillis(): Long = Clock.System.now().toEpochMilliseconds()

private val origin = TimeSource.Monotonic.markNow()
actual fun nanoTime(): Long = origin.elapsedNow().inWholeNanoseconds

actual fun sleep(millis: Long) {
    val until = nanoTime() + millis * 1_000_000
    while (true) {
        val left = (until - nanoTime()) / 1000
        if (left <= 0) return
        usleep(left.coerceAtMost(500_000).toUInt())
    }
}

actual fun randomId(): String = Uuid.random().toString()
actual val fileSystem: FileSystem = FileSystem.SYSTEM

actual class Lock {
    private val mutex = nativeHeap.alloc<pthread_mutex_t>()

    init {
        memScoped {
            val attr = alloc<pthread_mutexattr_t>()
            pthread_mutexattr_init(attr.ptr)
            pthread_mutexattr_settype(attr.ptr, PTHREAD_MUTEX_RECURSIVE.toInt())
            pthread_mutex_init(mutex.ptr, attr.ptr)
            pthread_mutexattr_destroy(attr.ptr)
        }
    }

    @Suppress("unused")
    private val cleaner = createCleaner(mutex) { pthread_mutex_destroy(it.ptr); nativeHeap.free(it) }

    actual fun lock() { pthread_mutex_lock(mutex.ptr) }
    actual fun unlock() { pthread_mutex_unlock(mutex.ptr) }
}

actual val temporaryDirectory: okio.Path get() = FileSystem.SYSTEM_TEMPORARY_DIRECTORY

/** Apple systems stretch short sleeps several times over (20 ms became 82 ms on a CI Mac), so the wait is active there. */
actual fun sleepNanos(nanos: Long) {
    if (nanos <= 0) return
    if (!darwin) { usleep((nanos / 1000).coerceIn(1, 500_000).toUInt()); return }
    val until = nanoTime() + nanos
    while (nanoTime() < until) sched_yield()
}

actual class BackgroundThread actual constructor(name: String, block: () -> Unit) {
    private val done = AtomicBoolean(false)
    private val worker = Worker.start(name = name)

    init {
        worker.executeAfter(0) {
            try { block() } catch (e: Throwable) { println("$name: ${e.stackTraceToString()}") } finally { done.set(true) }
        }
        worker.requestTermination(processScheduledJobs = true)
    }

    actual val isAlive: Boolean get() = !done.get()
    actual fun join(millis: Long) {
        val until = nanoTime() + millis * 1_000_000
        while (isAlive && (millis == 0L || nanoTime() < until)) sleep(2)
    }
}

actual fun onUncaughtError(report: (thread: String, error: Throwable) -> Unit) {
    setUnhandledExceptionHook { error ->
        runCatching { report("native", error) }
        terminateWithUnhandledException(error)
    }
}
