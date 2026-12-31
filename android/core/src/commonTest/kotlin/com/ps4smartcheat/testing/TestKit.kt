package com.ps4smartcheat.testing

import com.ps4smartcheat.platform.createDirectories
import com.ps4smartcheat.platform.fileSystem
import com.ps4smartcheat.platform.randomId
import com.ps4smartcheat.platform.temporaryDirectory
import okio.Path
import kotlin.math.abs

/*
 * JUnit's assertions (message first), so the same test sources run on the JVM and natively.
 */

fun fail(message: String = "failed"): Nothing = throw AssertionError(message)

fun assertTrue(message: String?, condition: Boolean) { if (!condition) fail(message ?: "expected true") }
fun assertTrue(condition: Boolean) = assertTrue(null, condition)
fun assertFalse(message: String?, condition: Boolean) { if (condition) fail(message ?: "expected false") }
fun assertFalse(condition: Boolean) = assertFalse(null, condition)

fun assertEquals(message: String?, expected: Any?, actual: Any?) {
    val equal = if (isInteger(expected) && isInteger(actual)) (expected as Number).toLong() == (actual as Number).toLong() else expected == actual
    if (!equal) fail((if (message != null) "$message " else "") + "expected:<$expected> but was:<$actual>")
}
fun assertEquals(expected: Any?, actual: Any?) = assertEquals(null, expected, actual)
fun assertEquals(expected: Double, actual: Double, delta: Double) = assertTrue("expected:<$expected> but was:<$actual>", abs(expected - actual) <= delta)
fun assertEquals(expected: Float, actual: Float, delta: Float) = assertTrue("expected:<$expected> but was:<$actual>", abs(expected - actual) <= delta)
private fun isInteger(v: Any?) = v is Int || v is Long || v is Short || v is Byte

fun assertNotEquals(unexpected: Any?, actual: Any?) = assertTrue("unexpected value <$actual>", unexpected != actual)
fun assertNotEquals(message: String?, unexpected: Any?, actual: Any?) = assertTrue(message, unexpected != actual)

fun assertNull(message: String?, value: Any?) = assertTrue((message ?: "") + " expected null, but was:<$value>", value == null)
fun assertNull(value: Any?) = assertNull(null, value)
fun assertNotNull(message: String?, value: Any?) = assertTrue(message ?: "expected a value", value != null)
fun assertNotNull(value: Any?) = assertNotNull(null, value)

fun assertArrayEquals(message: String?, expected: ByteArray, actual: ByteArray?) =
    assertTrue((message ?: "") + " expected:<${expected.toList()}> but was:<${actual?.toList()}>", actual != null && expected.contentEquals(actual))
fun assertArrayEquals(expected: ByteArray, actual: ByteArray?) = assertArrayEquals(null, expected, actual)
fun assertArrayEquals(expected: LongArray, actual: LongArray?) =
    assertTrue("expected:<${expected.toList()}> but was:<${actual?.toList()}>", actual != null && expected.contentEquals(actual))

/** A new directory per test; call [delete] in an `@AfterTest`. */
class TemporaryFolder {
    val root: Path = (temporaryDirectory / "smartcheat-${randomId()}").also { it.createDirectories() }
    fun newFolder(name: String = randomId()): Path = (root / name).also { it.createDirectories() }
    fun delete() = fileSystem.deleteRecursively(root)
}
