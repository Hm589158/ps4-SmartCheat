package com.ps4smartcheat.platform

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TextTest {
    @Test
    fun formats() {
        assertEquals("db 0x0A", "db 0x%02X".fmt(10))
        assertEquals("FFFFFFFF ff", "%X %x".fmt(-1, (-1).toByte()))
        assertEquals("ffffffffffffffff", "%x".fmt(-1L))
        assertEquals("11.05", "%d.%02d".fmt(11, 5))
        assertEquals("-05|   7|100%", "%03d|%4d|%d%%".fmt(-5, 7, 100))
        assertEquals("1.3 0.0 -2.5 10.0", "%.1f %.1f %.1f %.1f".fmt(1.25, 0.04, -2.45, 9.96f))
        assertEquals("a null", "%s %s".fmt("a", null))
        assertFailsWith<IllegalArgumentException> { "%d".fmt() }
        assertFailsWith<IllegalArgumentException> { "%q".fmt(1) }
    }

    @Test
    fun fixedPoint() {
        assertEquals("123456789012.0", fixed(1.23456789012e11, 1))
        assertEquals("0.000012", fixed(0.0000123, 6))
        assertEquals("1", fixed(0.5, 0))
        assertEquals("1000.00", fixed(999.999, 2))
        assertEquals("12345678900000000000.0", fixed(1.23456789e19, 1))
        assertEquals("NaN", fixed(Double.NaN, 1))
    }

    @Test
    fun numbers() {
        assertEquals("ffffffffffffffff", hexOf(-1))
        assertEquals(-1, parseUnsignedLong("FFFFFFFFFFFFFFFF", 16))
        assertFailsWith<NumberFormatException> { parseUnsignedLong("1FFFFFFFFFFFFFFFF", 16) }
        assertEquals(1, compareUnsigned(-1, 1))
        val a = longArrayOf(-5, 0, 7, 9)
        assertEquals(2, binarySearch(a, 7))
        assertEquals(-4, binarySearch(a, 8))
        assertEquals(-5, binarySearch(a, 10))
        assertEquals("a\uFFFD", asciiString(byteArrayOf(0x61, -1)))
        assertContentEquals(byteArrayOf(0x61, 0x3F), "aé".asciiBytes())
    }

    @Test
    fun byteBuffer() {
        val b = ByteBuffer.allocate(31).put(1).putInt(-2).putLong(0x1122334455667788).putFloat(1.5f).putDouble(-0.25).putShort(-3).putInt(9)
        assertEquals(0, b.remaining())
        b.position(0)
        assertEquals(1, b.get())
        assertEquals(-2, b.int)
        assertEquals(0x1122334455667788, b.long)
        assertEquals(1.5f, b.float)
        assertEquals(-0.25, b.double)
        assertEquals(-3, b.short)
        assertEquals(9, b.getInt(27))
        assertEquals(0x88.toByte(), b.get(5))
        assertFailsWith<IndexOutOfBoundsException> { b.position(28).int }
        assertFailsWith<IllegalStateException> { b.position(28).putInt(1) }
    }

    @Test
    fun streams() {
        val sink = ByteArrayOutputStream(1)
        val out = sink.buffered(4)
        out.write(byteArrayOf(1, 2, 3)); out.write(byteArrayOf(4, 5)); out.write(6)
        out.write(ByteArray(10) { 7 }); out.write(8)
        assertEquals(16, sink.size())
        out.flush()
        assertContentEquals(byteArrayOf(1, 2, 3, 4, 5, 6) + ByteArray(10) { 7 } + 8, sink.toByteArray())
    }
}
