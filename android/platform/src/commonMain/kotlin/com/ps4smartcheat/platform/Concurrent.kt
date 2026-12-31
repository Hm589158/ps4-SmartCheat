@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package com.ps4smartcheat.platform

import kotlinx.coroutines.CoroutineDispatcher
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicLong as KAtomicLong
import kotlin.concurrent.atomics.AtomicBoolean as KAtomicBoolean

/** Dispatcher for blocking network and file work. */
expect val ioDispatcher: CoroutineDispatcher

expect fun currentTimeMillis(): Long

/** Monotonic; only differences are meaningful. */
expect fun nanoTime(): Long

expect fun sleep(millis: Long)

/** Random identifier in UUID form. */
expect fun randomId(): String

/** Re-entrant mutual exclusion between threads (not coroutines). */
expect class Lock() {
    fun lock()
    fun unlock()
}

inline fun <T> Lock.withLock(block: () -> T): T {
    lock()
    try { return block() } finally { unlock() }
}

class AtomicInteger(value: Int = 0) {
    private val v = AtomicInt(value)
    fun get(): Int = v.load()
    fun set(value: Int) = v.store(value)
    fun incrementAndGet(): Int = v.addAndFetch(1)
    fun decrementAndGet(): Int = v.addAndFetch(-1)
    fun getAndIncrement(): Int = v.fetchAndAdd(1)
    fun addAndGet(delta: Int): Int = v.addAndFetch(delta)
    fun getAndSet(value: Int): Int = v.exchange(value)
    override fun toString(): String = get().toString()
}

class AtomicLong(value: Long = 0) {
    private val v = KAtomicLong(value)
    fun get(): Long = v.load()
    fun set(value: Long) = v.store(value)
    fun incrementAndGet(): Long = v.addAndFetch(1)
    fun getAndIncrement(): Long = v.fetchAndAdd(1)
    fun addAndGet(delta: Long): Long = v.addAndFetch(delta)
    fun getAndSet(value: Long): Long = v.exchange(value)
    override fun toString(): String = get().toString()
}

class AtomicBoolean(value: Boolean = false) {
    private val v = KAtomicBoolean(value)
    fun get(): Boolean = v.load()
    fun set(value: Boolean) = v.store(value)
    fun getAndSet(value: Boolean): Boolean = v.exchange(value)
    fun compareAndSet(expected: Boolean, value: Boolean): Boolean = v.compareAndSet(expected, value)
}

/** Small thread-safe map; every read returns a consistent value and [values]/[keys] return copies. */
class ConcurrentMap<K, V> {
    private val lock = Lock()
    private val map = LinkedHashMap<K, V>()
    operator fun get(key: K): V? = lock.withLock { map[key] }
    operator fun set(key: K, value: V) { lock.withLock { map[key] = value } }
    fun remove(key: K): V? = lock.withLock { map.remove(key) }
    fun getOrPut(key: K, create: () -> V): V = lock.withLock { map.getOrPut(key, create) }
    operator fun contains(key: K): Boolean = lock.withLock { key in map }
    fun clear() = lock.withLock { map.clear() }
    val keys: List<K> get() = lock.withLock { map.keys.toList() }
    val values: List<V> get() = lock.withLock { map.values.toList() }
    val size: Int get() = lock.withLock { map.size }
}

/** Small thread-safe set. */
class ConcurrentSet<T> {
    private val map = ConcurrentMap<T, Unit>()
    operator fun plusAssign(value: T) { map[value] = Unit }
    operator fun minusAssign(value: T) { map.remove(value) }
    operator fun contains(value: T): Boolean = value in map
    fun isNotEmpty(): Boolean = map.size > 0
    fun toList(): List<T> = map.keys
}

/** List whose readers always see a complete snapshot; writers copy it. */
class CopyOnWriteList<E> private constructor(private val state: State<E>) : List<E> by SnapshotList(state) {
    constructor() : this(State())

    private class State<E> {
        val lock = Lock()
        @kotlin.concurrent.Volatile var items: List<E> = emptyList()
    }

    private class SnapshotList<E>(private val s: State<E>) : AbstractList<E>() {
        override val size: Int get() = s.items.size
        override fun get(index: Int): E = s.items[index]
        override fun iterator(): Iterator<E> = s.items.iterator()
    }

    fun add(e: E) { state.lock.withLock { state.items = state.items + e } }
    fun remove(e: E) { state.lock.withLock { state.items = state.items - e } }
    fun removeAll(predicate: (E) -> Boolean) { state.lock.withLock { state.items = state.items.filterNot(predicate) } }
    fun clear() { state.lock.withLock { state.items = emptyList() } }
    operator fun plusAssign(e: E) = add(e)
    operator fun minusAssign(e: E) = remove(e)
    /** The current content, unaffected by later changes. */
    fun snapshot(): List<E> = state.items
    override fun toString(): String = state.items.toString()
}

/** Suspends the thread for about [nanos]; finer than [sleep]. */
expect fun sleepNanos(nanos: Long)

/** A started background thread that does not keep the process alive. */
expect class BackgroundThread(name: String, block: () -> Unit) {
    val isAlive: Boolean
    /** Waits at most [millis] for the end of the thread (0 = as long as it takes). */
    fun join(millis: Long = 0)
}

fun thread(name: String = "smartcheat", block: () -> Unit): BackgroundThread = BackgroundThread(name, block)

/** LOG "21:05:09", FULL "2026-01-31 21:05:09"; the SHORT styles (no seconds) as the phone usually writes them. */
enum class TimeStyle { LOG, FULL, SHORT_TIME, SHORT_DATE_TIME }

/** [millis] since 1970 in the phone's time zone. */
expect fun formatLocalTime(millis: Long, style: TimeStyle): String

/** Calls [report] (thread name, error) for an error nothing handles, just before the app ends as usual. */
expect fun onUncaughtError(report: (thread: String, error: Throwable) -> Unit)
