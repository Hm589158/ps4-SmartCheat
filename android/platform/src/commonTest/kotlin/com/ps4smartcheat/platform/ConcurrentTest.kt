package com.ps4smartcheat.platform

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ConcurrentTest {
    @Test
    fun lockIsExclusiveAndReentrant() = runBlocking {
        val lock = Lock()
        var n = 0
        val atomic = AtomicInteger()
        List(4) { async(ioDispatcher) { repeat(20_000) { lock.withLock { lock.withLock { n++ } }; atomic.incrementAndGet() } } }.awaitAll()
        assertEquals(80_000, n)
        assertEquals(80_000, atomic.get())
    }

    @Test
    fun clocks() {
        assertTrue(currentTimeMillis() > 1_700_000_000_000)
        val t0 = nanoTime()
        sleep(60)
        assertTrue((nanoTime() - t0) / 1_000_000 in 59..1000)
        assertNotEquals(randomId(), randomId())
        assertEquals(36, randomId().length)
    }

    @Test
    fun files() {
        val dir = temporaryDirectory / "smartcheat-test-${randomId()}"
        val f = createTempFile("a-", ".tmp", dir)
        f.writeText("héllo")
        assertEquals("héllo", f.readText())
        val g = dir / "b.json"
        g.writeText("old")
        assertTrue(f.renameTo(g))
        assertEquals("héllo", g.readText())
        assertFalse(f.exists())
        assertEquals(listOf(g), dir.listFiles())
        assertEquals(6, g.fileSize())
        assertTrue(g.delete() && g.delete())
        assertTrue(dir.delete())
    }
}
