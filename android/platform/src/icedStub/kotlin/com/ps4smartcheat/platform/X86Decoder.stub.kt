package com.ps4smartcheat.platform

/** Lets a machine without Xcode type-check the iOS code (`compileKotlinIosArm64`). Never part of an app. */
actual class X86Decoder {
    actual fun decode(bytes: ByteArray, offset: Int, length: Int, address: Long): RawInstruction = error("stub")
    actual fun registerName(register: Int): String = error("stub")
    actual fun relocate(bytes: ByteArray, from: Long, to: Long): ByteArray = error("stub")
}
