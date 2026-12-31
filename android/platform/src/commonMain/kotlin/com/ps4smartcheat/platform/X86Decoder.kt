package com.ps4smartcheat.platform

/** One instruction as reported by iced-x86. Register and code numbers are iced's own. */
class RawInstruction(
    val code: Int,
    val length: Int,
    val valid: Boolean,
    /** The bytes ended in the middle of an instruction. */
    val noMoreBytes: Boolean,
    val text: String,
    val flow: Int,
    val branchTarget: Long?,
    val ripTarget: Long?,
    val displacementOffset: Int,
    val displacementSize: Int,
    val immediateOffset: Int,
    val immediateSize: Int,
    /** [REGISTER], [MEMORY] or [OTHER] per operand. */
    val operandKinds: IntArray,
    val operandRegisters: IntArray,
    val memoryBase: Int,
    val memoryIndex: Int,
    val memoryDisplacement: Long,
    /** Last immediate operand, sign-extended when the encoding says so. */
    val immediate: Long,
    val usedMemory: RawMemory?,
    val usedRegisters: IntArray,
) {
    companion object {
        const val REGISTER = 0
        const val MEMORY = 1
        const val OTHER = 2
    }
}

class RawMemory(val access: Int, val base: Int, val index: Int, val scale: Int, val displacement: Long, val size: Int)

/** iced's numbers for the values used outside the decoder (checked against the library in `X86DecoderTest`). */
object Iced {
    const val NO_REGISTER = 0

    const val FLOW_NEXT = 0
    const val FLOW_JUMP = 1
    const val FLOW_INDIRECT_JUMP = 2
    const val FLOW_CONDITIONAL = 3
    const val FLOW_RETURN = 4
    const val FLOW_CALL = 5
    const val FLOW_INDIRECT_CALL = 6
    const val FLOW_INTERRUPT = 7

    const val ACCESS_READ = 1
    const val ACCESS_COND_READ = 2
    const val ACCESS_WRITE = 3
    const val ACCESS_COND_WRITE = 4
    const val ACCESS_READ_WRITE = 5
    const val ACCESS_READ_COND_WRITE = 6
}

class RelocationException(message: String) : Exception(message)

/**
 * x86-64 decoder and Intel formatter: the Java build of iced-x86 on Android, the Rust build of the same version on iOS.
 * An instance is not thread-safe.
 */
expect class X86Decoder() {
    /** Decodes the instruction in `bytes[offset until offset + length]`, located at [address]. */
    fun decode(bytes: ByteArray, offset: Int, length: Int, address: Long): RawInstruction
    fun registerName(register: Int): String

    /** [bytes] (one instruction at [from]) re-encoded for [to] with the same targets. Throws [RelocationException]. */
    fun relocate(bytes: ByteArray, from: Long, to: Long): ByteArray
}
