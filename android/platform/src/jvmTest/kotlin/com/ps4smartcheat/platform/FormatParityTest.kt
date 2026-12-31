package com.ps4smartcheat.platform

import java.util.Locale
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** The portable formatter against `String.format`. */
class FormatParityTest {
    @Test
    fun sameAsJava() {
        val r = Random(7)
        repeat(200_000) {
            val d = when (it % 4) {
                0 -> r.nextDouble() * 100
                1 -> r.nextDouble(-1e6, 1e6)
                2 -> r.nextInt(-100_000, 100_000) / 100.0
                else -> r.nextDouble() * Math.pow(10.0, r.nextInt(-8, 14).toDouble())
            }
            for (p in listOf("%.0f", "%.1f", "%.2f", "%.3f")) assertEquals(p.format(Locale.ROOT, d), p.fmt(d), "$p of $d")
            val n = r.nextLong()
            val i = r.nextInt()
            for (p in listOf("%X", "%x", "%d", "%02X", "%012d", "%20d")) {
                assertEquals(p.format(Locale.ROOT, n), p.fmt(n))
                assertEquals(p.format(Locale.ROOT, i), p.fmt(i))
            }
        }
    }
}
