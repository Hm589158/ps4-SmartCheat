@file:OptIn(ExperimentalForeignApi::class)

package com.ps4smartcheat.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import smartcheat.x86.smartcheat_x86_decode
import smartcheat.x86.smartcheat_x86_register_name
import smartcheat.x86.smartcheat_x86_relocate

/** Reads the array documented in `native/iced/src/lib.rs`. */
actual class X86Decoder {
    private val f = LongArray(100)
    private val text = ByteArray(256)
    private val names = HashMap<Int, String>()

    actual fun decode(bytes: ByteArray, offset: Int, length: Int, address: Long): RawInstruction {
        require(offset >= 0 && length > 0 && offset + length <= bytes.size) { "range outside the bytes" }
        val n = bytes.usePinned { b -> f.usePinned { o -> text.usePinned { t ->
            smartcheat_x86_decode(
                b.addressOf(offset).reinterpret(), length.convert(), address.toULong(), o.addressOf(0),
                t.addressOf(0).reinterpret(), text.size.convert(),
            ).toInt()
        } } }
        val ops = f[13].toInt()
        return RawInstruction(
            code = f[0].toInt(), length = f[1].toInt(), valid = f[2] != 0L, noMoreBytes = f[3] != 0L,
            text = text.decodeToString(0, n), flow = f[4].toInt(),
            branchTarget = if (f[5] != 0L) f[6] else null, ripTarget = if (f[7] != 0L) f[8] else null,
            displacementOffset = f[9].toInt(), displacementSize = f[10].toInt(),
            immediateOffset = f[11].toInt(), immediateSize = f[12].toInt(),
            operandKinds = IntArray(ops) { f[14 + it].toInt() }, operandRegisters = IntArray(ops) { f[19 + it].toInt() },
            memoryBase = f[24].toInt(), memoryIndex = f[25].toInt(), memoryDisplacement = f[26], immediate = f[27],
            usedMemory = if (f[28] == 0L) null else RawMemory(f[29].toInt(), f[30].toInt(), f[31].toInt(), f[32].toInt(), f[33], f[34].toInt()),
            usedRegisters = IntArray(f[35].toInt()) { f[36 + it].toInt() },
        )
    }

    actual fun registerName(register: Int): String = names.getOrPut(register) {
        val n = text.usePinned { smartcheat_x86_register_name(register.toUInt(), it.addressOf(0).reinterpret(), text.size.convert()).toInt() }
        text.decodeToString(0, n)
    }

    actual fun relocate(bytes: ByteArray, from: Long, to: Long): ByteArray {
        val out = ByteArray(256)
        val n = bytes.usePinned { b -> out.usePinned { o ->
            smartcheat_x86_relocate(b.addressOf(0).reinterpret(), bytes.size.convert(), from.toULong(), to.toULong(), o.addressOf(0).reinterpret(), out.size.convert()).toInt()
        } }
        if (n < 0) throw RelocationException(out.decodeToString(0, -n))
        return out.copyOf(n)
    }
}
