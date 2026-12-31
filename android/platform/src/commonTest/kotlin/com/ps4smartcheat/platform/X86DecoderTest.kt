package com.ps4smartcheat.platform

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Runs on both builds of iced (Java on the JVM, Rust on native), so equal expectations mean equal behaviour. */
class X86DecoderTest {
    private val x = X86Decoder()
    private fun bytes(hex: String) = hex.split(' ').map { it.toInt(16).toByte() }.toByteArray()
    private fun decode(hex: String, at: Long = 0x400000) = bytes(hex).let { x.decode(it, 0, it.size, at) }

    @Test
    fun operandsTargetsAndText() {
        val store = decode("89 43 1C")
        assertEquals("mov [rbx+0x1C], eax", store.text)
        assertEquals(listOf(RawInstruction.MEMORY, RawInstruction.REGISTER), store.operandKinds.toList())
        assertEquals("rbx", x.registerName(store.memoryBase))
        assertEquals("eax", x.registerName(store.operandRegisters[1]))
        assertEquals(0x1C, store.memoryDisplacement)
        assertEquals(Iced.ACCESS_WRITE, store.usedMemory!!.access)
        assertEquals(4, store.usedMemory.size)
        assertEquals(Iced.NO_REGISTER, store.memoryIndex)

        val rip = decode("83 2D 10 00 00 00 01")
        assertEquals(0x400017, rip.ripTarget)
        assertEquals("sub dword ptr [0x400017], 1", rip.text)
        assertEquals(2 to 4, rip.displacementOffset to rip.displacementSize)
        assertEquals(1, rip.immediate)
        assertEquals(Iced.ACCESS_READ_WRITE, rip.usedMemory!!.access)

        val flows = listOf("90" to Iced.FLOW_NEXT, "EB 05" to Iced.FLOW_JUMP, "FF E0" to Iced.FLOW_INDIRECT_JUMP, "74 05" to Iced.FLOW_CONDITIONAL,
            "C3" to Iced.FLOW_RETURN, "E8 00 00 00 00" to Iced.FLOW_CALL, "FF D0" to Iced.FLOW_INDIRECT_CALL, "CC" to Iced.FLOW_INTERRUPT)
        for ((hex, flow) in flows) assertEquals(flow, decode(hex).flow, hex)
        assertEquals(0x400007, decode("74 05").branchTarget)
        assertEquals(null, decode("FF E0").branchTarget)
        assertEquals(-2, decode("48 83 C0 FE").immediate)
    }

    @Test
    fun invalidAndTruncated() {
        assertFalse(decode("06 00 00").valid)
        assertFalse(decode("06 00 00").noMoreBytes)
        assertTrue(decode("E8 00 00").let { !it.valid && it.noMoreBytes })
    }

    @Test
    fun relocationKeepsTargets() {
        val call = x.relocate(bytes("E8 10 00 00 00"), 0x400000, 0x500000)
        assertEquals(0x400015, x.decode(call, 0, call.size, 0x500000).branchTarget)
        val lea = x.relocate(bytes("48 8D 05 10 00 00 00"), 0x400000, 0x900000)
        assertEquals(0x400017, x.decode(lea, 0, lea.size, 0x900000).ripTarget)
        assertFailsWith<RelocationException> { x.relocate(bytes("48 8D 05 10 00 00 00"), 0x7F_0000_0000, 0x10_0000_0000) }
    }

    /** Every field of 150,000 pseudo-random instructions, folded into one number. */
    @Test
    fun sameResultsOnEveryPlatform() {
        val data = Random(20260101).nextBytes(620_000)
        var hash = -0x340d631b7bdddcdbL // FNV-1a
        fun mix(v: Long) { var k = v; repeat(8) { hash = (hash xor (k and 0xFF)) * 0x100000001b3L; k = k ushr 8 } }
        fun mix(s: String) { for (c in s) mix(c.code.toLong()) }
        var pos = 0
        var count = 0
        var valid = 0
        while (count < 150_000) {
            val at = 0x400000L + pos
            val i = x.decode(data, pos, 15, at)
            count++
            mix(if (i.valid) 1 else 0); mix(if (i.noMoreBytes) 1 else 0)
            if (!i.valid) { pos++; continue }
            valid++
            for (v in intArrayOf(i.code, i.length, i.flow, i.displacementOffset, i.displacementSize, i.immediateOffset, i.immediateSize, i.memoryBase, i.memoryIndex)) mix(v.toLong())
            mix(i.text); mix(i.branchTarget ?: -7); mix(i.ripTarget ?: -7); mix(i.immediate)
            i.operandKinds.forEach { mix(it.toLong()) }; i.operandRegisters.forEach { mix(it.toLong()) }
            i.usedRegisters.forEach { mix(x.registerName(it)) }
            i.usedMemory?.let { m -> mix(m.access.toLong()); mix(m.base.toLong()); mix(m.index.toLong()); mix(m.scale.toLong()); mix(m.displacement); mix(m.size.toLong()) }
            // The Java build sign-extends the address of `addr32 mov [moffs]` and so cannot move it; the Rust one can.
            if (!i.text.startsWith("addr32")) {
                mix(i.memoryDisplacement)
                val moved = runCatching { x.relocate(data.copyOfRange(pos, pos + i.length), at, at + 0x123450) }.getOrNull()
                mix(moved?.size?.toLong() ?: -1); moved?.forEach { mix(it.toLong()) }
            }
            pos += i.length
        }
        assertEquals("$EXPECTED_VALID ${hexOf(EXPECTED_HASH)}", "$valid ${hexOf(hash)}")
    }

    /** The Java library keeps memory sizes above 127 in a signed byte and fails on its own value. */
    @Test fun largeMemorySizeCodesAreRead() {
        val i = X86Decoder().decode(byteArrayOf(98, 50, -11, 48, -73, 4, -48, -43, -73, 5, -126), 0, 11, 0x40b68d)
        assertTrue(i.valid)
        assertEquals("vfmsubadd231pd", i.text.substringBefore(' '))
        assertEquals(8, i.usedMemory!!.size) // broadcast of one double
    }

    private companion object {
        const val EXPECTED_VALID = 129182
        const val EXPECTED_HASH = -0x248343730e5c199L
    }
}
