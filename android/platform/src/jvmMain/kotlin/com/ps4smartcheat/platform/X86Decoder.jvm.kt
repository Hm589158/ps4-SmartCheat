package com.ps4smartcheat.platform

import com.github.icedland.iced.x86.Code
import com.github.icedland.iced.x86.CodeWriter
import com.github.icedland.iced.x86.Instruction
import com.github.icedland.iced.x86.MemorySize
import com.github.icedland.iced.x86.OpKind
import com.github.icedland.iced.x86.Register
import com.github.icedland.iced.x86.dec.Decoder
import com.github.icedland.iced.x86.dec.DecoderError
import com.github.icedland.iced.x86.enc.BlockEncoder
import com.github.icedland.iced.x86.enc.InstructionBlock
import com.github.icedland.iced.x86.fmt.StringOutput
import com.github.icedland.iced.x86.fmt.intel.IntelFormatter
import com.github.icedland.iced.x86.info.InstructionInfoFactory

actual class X86Decoder {
    private val formatter = IntelFormatter().apply {
        options.hexPrefix = "0x"
        options.hexSuffix = null
        options.uppercaseHex = true
        options.spaceAfterOperandSeparator = true
        options.ripRelativeAddresses = false // show the resolved address, which is what users search for
        options.showBranchSize = false
        options.branchLeadingZeros = false
    }
    private val infoFactory = InstructionInfoFactory()

    actual fun decode(bytes: ByteArray, offset: Int, length: Int, address: Long): RawInstruction {
        val decoder = Decoder(64, bytes.copyOfRange(offset, offset + length), address, 0)
        val ins = Instruction()
        decoder.decode(ins)
        val valid = ins.code != Code.INVALID && ins.length in 1..length
        val noMoreBytes = decoder.lastError == DecoderError.NO_MORE_BYTES
        if (!valid) {
            return RawInstruction(
                ins.code, ins.length, false, noMoreBytes, "", 0, null, null, 0, 0, 0, 0,
                EMPTY, EMPTY, 0, 0, 0, 0, null, EMPTY,
            )
        }
        val ops = ins.opCount
        val kinds = IntArray(ops)
        val registers = IntArray(ops)
        var immediate = 0L
        for (i in 0 until ops) {
            when (val k = ins.getOpKind(i)) {
                OpKind.REGISTER -> registers[i] = ins.getOpRegister(i)
                OpKind.MEMORY -> kinds[i] = RawInstruction.MEMORY
                else -> { kinds[i] = RawInstruction.OTHER; if (k in IMMEDIATES) immediate = ins.getImmediate(i) }
            }
        }
        val info = infoFactory.getInfo(ins)
        val memory = info.usedMemory.firstOrNull { it.base != Register.NONE || it.index != Register.NONE || it.displacement != 0L }
        val constants = decoder.getConstantOffsets(ins)
        val branch = ins.isCallNear || ins.isJmpNear || ins.isJmpShort || ins.isJccShortOrNear || ins.isJmpShortOrNear
        return RawInstruction(
            code = ins.code, length = ins.length, valid = true, noMoreBytes = noMoreBytes,
            text = StringOutput().also { formatter.format(ins, it) }.toStringAndReset(),
            flow = ins.flowControl,
            branchTarget = if (branch) ins.nearBranchTarget else null,
            ripTarget = if (ins.isIPRelativeMemoryOperand) ins.ipRelativeMemoryAddress() else null,
            displacementOffset = constants.displacementOffset.toInt(), displacementSize = constants.displacementSize.toInt(),
            immediateOffset = constants.immediateOffset.toInt(), immediateSize = constants.immediateSize.toInt(),
            operandKinds = kinds, operandRegisters = registers,
            memoryBase = ins.memoryBase, memoryIndex = ins.memoryIndex, memoryDisplacement = ins.memoryDisplacement64,
            immediate = immediate,
            usedMemory = memory?.let { RawMemory(it.access, it.base, it.index, it.scale, it.displacement, MemorySize.getSize(it.memorySize and 0xFF)) }, // the library keeps the size in a signed byte
            usedRegisters = info.usedRegisters.map { it.register }.toIntArray(),
        )
    }

    actual fun registerName(register: Int): String = formatter.formatRegister(register)

    actual fun relocate(bytes: ByteArray, from: Long, to: Long): ByteArray {
        val list = arrayListOf<Instruction>(Decoder(64, bytes, from, 0).decode())
        val out = ByteArrayOutputStream()
        val r = BlockEncoder.tryEncode(64, InstructionBlock(CodeWriter { b -> out.write(b.toInt()) }, list, to))
        if (r is String) throw RelocationException(r)
        return out.toByteArray()
    }

    private companion object {
        val EMPTY = IntArray(0)
        val IMMEDIATES = setOf(
            OpKind.IMMEDIATE8, OpKind.IMMEDIATE8_2ND, OpKind.IMMEDIATE16, OpKind.IMMEDIATE32, OpKind.IMMEDIATE64,
            OpKind.IMMEDIATE8TO16, OpKind.IMMEDIATE8TO32, OpKind.IMMEDIATE8TO64, OpKind.IMMEDIATE32TO64,
        )
    }
}
