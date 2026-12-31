package com.ps4smartcheat.platform

import kotlin.math.abs

/** Decodes ASCII; bytes outside it become U+FFFD. */
fun asciiString(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): String {
    val c = CharArray(length) { val b = bytes[offset + it].toInt(); if (b >= 0) b.toChar() else '\uFFFD' }
    return c.concatToString()
}

/** Encodes ASCII; other characters become `?`. */
fun String.asciiBytes(): ByteArray = ByteArray(length) { if (this[it].code < 0x80) this[it].code.toByte() else '?'.code.toByte() }

/** Simple class name for messages. */
val Throwable.simpleName: String get() = this::class.simpleName ?: "Error"

/**
 * The subset of `String.format` this project uses, independent of the phone's language: `%d %s %x %X %f %%` with an
 * optional `0` flag, width and precision. Throws [IllegalArgumentException] for anything else.
 */
fun String.fmt(vararg args: Any?): String {
    val out = StringBuilder(length + 16)
    var arg = 0
    var i = 0
    while (i < length) {
        val c = this[i++]
        if (c != '%') { out.append(c); continue }
        var zero = false
        while (i < length && this[i] == '0') { zero = true; i++ }
        var width = 0
        while (i < length && this[i].isDigit()) width = width * 10 + (this[i++] - '0')
        var precision = -1
        if (i < length && this[i] == '.') {
            i++
            precision = 0
            while (i < length && this[i].isDigit()) precision = precision * 10 + (this[i++] - '0')
        }
        require(i < length) { "Incomplete format \"$this\"" }
        val conversion = this[i++]
        if (conversion == '%') { out.append('%'); continue }
        require(arg < args.size) { "Missing argument for \"$this\"" }
        val a = args[arg++]
        val text = when (conversion) {
            's' -> a.toString()
            'd' -> integer(a).toString()
            'x' -> hexArgument(a)
            'X' -> hexArgument(a).uppercase()
            'f' -> fixed((a as Number).toDouble(), if (precision < 0) 6 else precision)
            else -> throw IllegalArgumentException("Unsupported conversion %$conversion in \"$this\"")
        }
        val pad = width - text.length
        if (pad <= 0) out.append(text)
        else if (zero && text.startsWith('-')) out.append('-').append("0".repeat(pad)).append(text, 1, text.length)
        else out.append((if (zero) "0" else " ").repeat(pad)).append(text)
    }
    return out.toString()
}

private fun integer(a: Any?): Long = when (a) {
    is Int -> a.toLong()
    is Long -> a
    is Short -> a.toLong()
    is Byte -> a.toLong()
    else -> throw IllegalArgumentException("Not an integer: $a")
}

private fun hexArgument(a: Any?): String = when (a) {
    is Int -> a.toUInt().toString(16)
    is Long -> a.toULong().toString(16)
    is Short -> a.toUShort().toString(16)
    is Byte -> a.toUByte().toString(16)
    else -> throw IllegalArgumentException("Not an integer: $a")
}

/** [value] with exactly [decimals] digits after the point, rounded half up on its shortest decimal form (as Java does). */
fun fixed(value: Double, decimals: Int): String {
    if (value.isNaN()) return "NaN"
    if (value.isInfinite()) return if (value < 0) "-Infinity" else "Infinity"
    val negative = value < 0 || (value == 0.0 && 1.0 / value < 0)
    // Shortest digits: d.ddd[E±n]
    val s = abs(value).toString().lowercase()
    val exponent = s.substringAfter('e', "0").toInt()
    val mantissa = s.substringBefore('e')
    val whole = mantissa.substringBefore('.')
    var digits = whole + mantissa.substringAfter('.', "")
    var point = whole.length + exponent
    if (point < 0) { digits = "0".repeat(-point) + digits; point = 0 }
    if (digits.length < point) digits = digits.padEnd(point, '0')
    val keep = point + decimals
    if (digits.length > keep) {
        val up = digits[keep] >= '5'
        digits = digits.substring(0, keep)
        if (up) {
            val b = digits.toCharArray()
            var k = b.size - 1
            while (k >= 0 && b[k] == '9') b[k--] = '0'
            if (k >= 0) b[k] = b[k] + 1
            digits = b.concatToString()
            if (k < 0) { digits = "1$digits"; point++ }
        }
    } else digits = digits.padEnd(keep, '0')
    val integerPart = digits.substring(0, point).trimStart('0').ifEmpty { "0" }
    return (if (negative) "-" else "") + integerPart + (if (decimals > 0) "." + digits.substring(point) else "")
}
