package com.ps4smartcheat.platform

/** Unsigned, lower case, no leading zeros. */
fun hexOf(value: Long): String = value.toULong().toString(16)

fun compareUnsigned(a: Long, b: Long): Int = a.toULong().compareTo(b.toULong())

/** Throws [NumberFormatException] for anything that is not an unsigned 64-bit number. */
fun parseUnsignedLong(text: String, radix: Int): Long =
    text.toULongOrNull(radix)?.toLong() ?: throw NumberFormatException("For input string: \"$text\"")

/** Value of a digit, or -1. */
fun digitOf(c: Char, radix: Int): Int = c.digitToIntOrNull(radix) ?: -1

/** Index of [key] in the sorted array, or `-(insertion point) - 1`. */
fun binarySearch(sorted: LongArray, key: Long): Int {
    var low = 0
    var high = sorted.size - 1
    while (low <= high) {
        val mid = (low + high) ushr 1
        val v = sorted[mid]
        when {
            v < key -> low = mid + 1
            v > key -> high = mid - 1
            else -> return mid
        }
    }
    return -(low + 1)
}

fun arraycopy(src: ByteArray, srcPos: Int, dst: ByteArray, dstPos: Int, length: Int) {
    src.copyInto(dst, dstPos, srcPos, srcPos + length)
}

/** Swaps between big-endian and little-endian. */
fun Int.reverseBytes(): Int =
    (this ushr 24) or ((this ushr 8) and 0xFF00) or ((this shl 8) and 0xFF0000) or (this shl 24)
