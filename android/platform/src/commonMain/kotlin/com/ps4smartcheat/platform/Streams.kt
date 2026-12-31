package com.ps4smartcheat.platform

import okio.EOFException

interface Closeable {
    fun close()
}

inline fun <T : Closeable, R> T.use(block: (T) -> R): R {
    var failure: Throwable? = null
    try {
        return block(this)
    } catch (e: Throwable) {
        failure = e
        throw e
    } finally {
        if (failure == null) close() else try { close() } catch (e: Throwable) { failure.addSuppressed(e) }
    }
}

abstract class InputStream : Closeable {
    /** Bytes read (at least 1 unless [length] is 0), or -1 at the end. */
    abstract fun read(buffer: ByteArray, offset: Int, length: Int): Int

    fun read(buffer: ByteArray): Int = read(buffer, 0, buffer.size)

    open fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    fun readFully(buffer: ByteArray, offset: Int = 0, length: Int = buffer.size - offset) {
        var done = 0
        while (done < length) {
            val n = read(buffer, offset + done, length - done)
            if (n < 0) throw EOFException()
            done += n
        }
    }

    override fun close() {}

    fun buffered(size: Int = 8192): InputStream = BufferedInputStream(this, size)
}

private class BufferedInputStream(private val source: InputStream, size: Int) : InputStream() {
    private val buf = ByteArray(size)
    private var pos = 0
    private var end = 0

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (pos == end) {
            if (length >= buf.size) return source.read(buffer, offset, length)
            val n = source.read(buf, 0, buf.size)
            if (n < 0) return -1
            pos = 0
            end = n
        }
        val n = minOf(length, end - pos)
        arraycopy(buf, pos, buffer, offset, n)
        pos += n
        return n
    }

    override fun close() = source.close()
}

abstract class OutputStream : Closeable {
    abstract fun write(buffer: ByteArray, offset: Int, length: Int)
    fun write(buffer: ByteArray) = write(buffer, 0, buffer.size)
    open fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)
    open fun flush() {}
    override fun close() {}

    fun buffered(size: Int = 8192): OutputStream = BufferedOutputStream(this, size)
}

class BufferedOutputStream(private val target: OutputStream, size: Int = 8192) : OutputStream() {
    private val buf = ByteArray(size)
    private var count = 0

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (length > buf.size - count) drain()
        if (length >= buf.size) { target.write(buffer, offset, length); return }
        arraycopy(buffer, offset, buf, count, length)
        count += length
    }

    private fun drain() {
        if (count > 0) { val n = count; count = 0; target.write(buf, 0, n) }
    }

    override fun flush() { drain(); target.flush() }
    override fun close() = target.close()
}

class ByteArrayOutputStream(initial: Int = 32) : OutputStream() {
    private var buf = ByteArray(initial.coerceAtLeast(16))
    private var count = 0

    private fun room(n: Int) {
        if (buf.size - count >= n) return
        val wanted = maxOf(buf.size * 2L, count.toLong() + n).coerceAtMost(Int.MAX_VALUE - 8L)
        check(wanted >= count.toLong() + n) { "Too much data" }
        buf = buf.copyOf(wanted.toInt())
    }

    override fun write(byte: Int) { room(1); buf[count++] = byte.toByte() }
    override fun write(buffer: ByteArray, offset: Int, length: Int) { room(length); arraycopy(buffer, offset, buf, count, length); count += length }
    fun writeTo(out: OutputStream) = out.write(buf, 0, count)
    fun reset() { count = 0 }
    fun size(): Int = count
    fun toByteArray(): ByteArray = buf.copyOf(count)
}

/** Big-endian numbers and length-prefixed text: the layout of `java.io.DataOutputStream`, which wrote the older files. */
class DataOutputStream(private val target: OutputStream) : OutputStream() {
    override fun write(buffer: ByteArray, offset: Int, length: Int) = target.write(buffer, offset, length)
    fun writeBoolean(v: Boolean) = write(if (v) 1 else 0)
    fun writeInt(v: Int) = write(ByteArray(4) { (v shr (24 - 8 * it)).toByte() })
    fun writeLong(v: Long) = write(ByteArray(8) { (v shr (56 - 8 * it)).toByte() })
    fun writeUTF(v: String) {
        val b = v.encodeToByteArray()
        require(b.size <= 0xFFFF) { "Text too long" }
        write(byteArrayOf((b.size shr 8).toByte(), b.size.toByte()))
        write(b)
    }
    override fun flush() = target.flush()
    override fun close() = target.close()
}

/** Reads what [DataOutputStream] writes. */
class DataInputStream(private val source: InputStream) : InputStream() {
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = source.read(buffer, offset, length)
    private fun number(size: Int): Long {
        val b = ByteArray(size)
        readFully(b)
        return b.fold(0L) { v, x -> (v shl 8) or (x.toLong() and 0xFF) }
    }
    fun readBoolean(): Boolean = number(1) != 0L
    fun readInt(): Int = number(4).toInt()
    fun readLong(): Long = number(8)
    fun readUTF(): String = ByteArray(number(2).toInt()).also { readFully(it) }.decodeToString()
    override fun close() = source.close()
}

class ByteArrayInputStream(private val data: ByteArray) : InputStream() {
    private var pos = 0
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (pos == data.size) return -1
        val n = minOf(length, data.size - pos)
        arraycopy(data, pos, buffer, offset, n)
        pos += n
        return n
    }
}
