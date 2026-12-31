package com.ps4smartcheat.mockserver

/** iced-x86 1.21.0 instruction codes ([com.ps4smartcheat.platform.RawInstruction.code]) the mock CPU can run. */
internal object Code {
    const val ADD_EAX_IMM32 = 15
    const val ADD_RM32_IMM32 = 216
    const val ADD_RM32_IMM8 = 248
    const val CALL_REL32_64 = 693
    const val CALL_RM64 = 759
    const val CMP_EAX_IMM32 = 117
    const val CMP_RM32_IMM32 = 237
    const val CMP_RM32_IMM8 = 269
    const val CMP_RM8_IMM8 = 214
    const val DEC_RM32 = 755
    const val INC_RM32 = 752
    const val INVALID = 0
    const val JAE_REL32_64 = 1865
    const val JAE_REL8_64 = 170
    const val JA_REL32_64 = 1877
    const val JA_REL8_64 = 182
    const val JBE_REL32_64 = 1874
    const val JBE_REL8_64 = 179
    const val JB_REL32_64 = 1862
    const val JB_REL8_64 = 167
    const val JE_REL32_64 = 1868
    const val JE_REL8_64 = 173
    const val JGE_REL32_64 = 1895
    const val JGE_REL8_64 = 200
    const val JG_REL32_64 = 1901
    const val JG_REL8_64 = 206
    const val JLE_REL32_64 = 1898
    const val JLE_REL8_64 = 203
    const val JL_REL32_64 = 1892
    const val JL_REL8_64 = 197
    const val JMP_REL32_64 = 696
    const val JMP_REL8_64 = 701
    const val JMP_RM64 = 765
    const val JNE_REL32_64 = 1871
    const val JNE_REL8_64 = 176
    const val MOV_R32_IMM32 = 357
    const val MOV_R32_RM32 = 285
    const val MOV_R64_RM64 = 286
    const val MOV_RM32_IMM32 = 404
    const val MOV_RM32_R32 = 281
    const val MOV_RM64_R64 = 282
    const val MOV_RM8_IMM8 = 401
    const val NOPD = 300
    const val NOPQ = 301
    const val NOPW = 299
    const val NOP_RM16 = 1056
    const val NOP_RM32 = 1057
    const val NOP_RM64 = 1058
    const val POP_R64 = 129
    const val PUSH_R64 = 126
    const val RETNQ = 396
    const val SUB_EAX_IMM32 = 91
    const val SUB_RM32_IMM32 = 231
    const val SUB_RM32_IMM8 = 263
    const val XOR_R32_RM32 = 100
    const val XOR_RM32_R32 = 96
}

/** First register numbers of the 32-bit and 64-bit general-purpose sets. */
internal object Register {
    const val EAX = 37
    const val R15D = 52
    const val RAX = 53
    const val R15 = 68
}
