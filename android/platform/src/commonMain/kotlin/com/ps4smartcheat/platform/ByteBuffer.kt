package com.ps4smartcheat.platform

/** Little-endian view of a byte array with a position, for protocol packets and files. */
class ByteBuffer private constructor(private val data: ByteArray) {
    private var pos = 0
    private var lim = data.size

    fun array(): ByteArray = data
    fun capacity(): Int = data.size
    fun position(): Int = pos
    fun position(p: Int): ByteBuffer { require(p in 0..lim); pos = p; return this }
    fun limit(): Int = lim
    fun remaining(): Int = lim - pos
    fun hasRemaining(): Boolean = pos < lim
    fun clear(): ByteBuffer { pos = 0; lim = data.size; return this }
    fun flip(): ByteBuffer { lim = pos; pos = 0; return this }

    private fun next(n: Int, writing: Boolean): Int {
        if (lim - pos < n) throw if (writing) IllegalStateException("Buffer overflow") else IndexOutOfBoundsException("Buffer underflow")
        return pos.also { pos += n }
    }

    fun put(v: Byte): ByteBuffer { data[next(1, true)] = v; return this }
    fun put(v: ByteArray): ByteBuffer = put(v, 0, v.size)
    fun put(v: ByteArray, offset: Int, length: Int): ByteBuffer { arraycopy(v, offset, data, next(length, true), length); return this }
    fun putShort(v: Short): ByteBuffer { val p = next(2, true); data[p] = v.toByte(); data[p + 1] = (v.toInt() shr 8).toByte(); return this }
    fun putInt(v: Int): ByteBuffer { putInt(next(4, true), v); return this }
    fun putLong(v: Long): ByteBuffer { putLong(next(8, true), v); return this }
    fun putFloat(v: Float): ByteBuffer = putInt(v.toRawBits())
    fun putDouble(v: Double): ByteBuffer = putLong(v.toRawBits())

    fun put(at: Int, v: Byte): ByteBuffer { data[at] = v; return this }
    fun putInt(at: Int, v: Int): ByteBuffer { for (i in 0 until 4) data[at + i] = (v shr (8 * i)).toByte(); return this }
    fun putLong(at: Int, v: Long): ByteBuffer { for (i in 0 until 8) data[at + i] = (v shr (8 * i)).toByte(); return this }

    fun get(): Byte = data[next(1, false)]
    fun get(at: Int): Byte = data[at]
    fun get(dst: ByteArray): ByteBuffer = get(dst, 0, dst.size)
    fun get(dst: ByteArray, offset: Int, length: Int): ByteBuffer { arraycopy(data, next(length, false), dst, offset, length); return this }

    fun getShort(at: Int): Short = ((data[at].toInt() and 0xFF) or (data[at + 1].toInt() shl 8)).toShort()
    fun getInt(at: Int): Int =
        (data[at].toInt() and 0xFF) or ((data[at + 1].toInt() and 0xFF) shl 8) or
            ((data[at + 2].toInt() and 0xFF) shl 16) or (data[at + 3].toInt() shl 24)
    fun getLong(at: Int): Long = (getInt(at).toLong() and 0xFFFF_FFFFL) or (getInt(at + 4).toLong() shl 32)
    fun getFloat(at: Int): Float = Float.fromBits(getInt(at))
    fun getDouble(at: Int): Double = Double.fromBits(getLong(at))

    /** Read at the position and advance. */
    val short: Short get() = getShort(next(2, false))
    val int: Int get() = getInt(next(4, false))
    val long: Long get() = getLong(next(8, false))
    val float: Float get() = Float.fromBits(int)
    val double: Double get() = Double.fromBits(long)

    companion object {
        fun allocate(size: Int): ByteBuffer = ByteBuffer(ByteArray(size))
        fun wrap(bytes: ByteArray): ByteBuffer = ByteBuffer(bytes)
    }
}
