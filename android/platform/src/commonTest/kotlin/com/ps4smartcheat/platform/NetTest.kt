package com.ps4smartcheat.platform

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okio.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The same expectations for the JVM and the native sockets, over loopback. */
class NetTest {
    private fun <T> pair(block: (client: Socket, server: Socket) -> T): T = ServerSocket(0, InetAddress.LOOPBACK).use { l ->
        val c = Socket()
        c.tcpNoDelay = true
        c.bufferSizes(1 shl 18, 1 shl 16)
        c.connect(InetAddress.getByName("127.0.0.1"), l.localPort, 2000)
        val s = l.accept()
        try { block(c, s) } finally { c.close(); s.close() }
    }

    @Test
    fun exchangesDataAndReportsAddressesAndEnd() = pair { c, s ->
        assertTrue(c.isConnected)
        assertEquals(InetAddress.LOOPBACK, c.localAddress)
        assertEquals(InetAddress.LOOPBACK, s.remoteAddress)
        c.outputStream.write(byteArrayOf(1, 2, 3))
        val b = ByteArray(5)
        assertEquals(3, s.inputStream.read(b, 1, 4))
        assertContentEquals(byteArrayOf(0, 1, 2, 3, 0), b)
        s.close()
        assertEquals(-1, c.inputStream.read(b))
    }

    @Test
    fun largeTransfer() = runBlocking {
        pair { c, s ->
            val data = ByteArray(8_000_000) { (it * 31).toByte() }
            val sender = kotlinx.coroutines.CoroutineScope(ioDispatcher).async { c.outputStream.write(data) }
            val got = ByteArray(data.size)
            s.inputStream.buffered(65536).readFully(got)
            assertContentEquals(data, got)
            runBlocking { sender.await() }
        }
    }

    @Test
    fun readTimeoutKeepsTheConnection() = pair { c, s ->
        c.soTimeout = 120
        val t0 = nanoTime()
        assertFailsWith<SocketTimeoutException> { c.inputStream.read(ByteArray(1)) }
        assertTrue((nanoTime() - t0) / 1_000_000 in 100..1500)
        s.outputStream.write(9)
        assertEquals(9, c.inputStream.read())
    }

    @Test
    fun closeEndsABlockedReadAndAccept() = runBlocking {
        pair { c, _ ->
            runBlocking {
                val reader = kotlinx.coroutines.CoroutineScope(ioDispatcher).async { runCatching { c.inputStream.read(ByteArray(1)) } }
                delay(100)
                c.close()
                assertTrue(reader.await().exceptionOrNull() is IOException)
                assertTrue(c.isClosed)
            }
        }
        val l = ServerSocket(0, InetAddress.LOOPBACK)
        val acceptor = kotlinx.coroutines.CoroutineScope(ioDispatcher).async { runCatching { l.accept() } }
        delay(100)
        l.close()
        assertTrue(acceptor.await().exceptionOrNull() is IOException)
    }

    @Test
    fun errorsHaveTheirOwnTypes() {
        val port = ServerSocket(0, InetAddress.LOOPBACK).use { it.localPort }
        assertFailsWith<ConnectException> { Socket().connect(InetAddress.LOOPBACK, port, 1000) }
        assertFailsWith<UnknownHostException> { InetAddress.getByName("no-such-host.invalid") }
        assertFailsWith<IOException> { Socket().inputStream.read() }
        ServerSocket(0, InetAddress.LOOPBACK).use { l ->
            assertFailsWith<IOException> { ServerSocket(l.localPort, InetAddress.LOOPBACK) }
            l.soTimeout = 80
            assertFailsWith<SocketTimeoutException> { l.accept() }
        }
    }

    @Test
    fun writingToAClosedPeerFailsWithoutEndingTheProcess() = pair { c, s ->
        s.close()
        assertFailsWith<IOException> { repeat(50) { c.outputStream.write(ByteArray(65536)); sleep(5) } }
        Unit
    }

    @Test
    fun addressKinds() {
        fun v4(t: String) = InetAddress.getByName(t)
        assertTrue(v4("192.168.1.5").isSiteLocal && v4("172.31.0.1").isSiteLocal && v4("10.1.1.1").isSiteLocal)
        assertFalse(v4("172.32.0.1").isSiteLocal || v4("8.8.8.8").isSiteLocal)
        assertTrue(v4("169.254.1.1").isLinkLocal && v4("127.0.0.1").isLoopback)
        assertTrue(v4("::1").isLoopback && v4("fe80::1").isLinkLocal)
        assertEquals("192.168.1.5", v4("192.168.1.5").hostAddress)
    }

    /** The mock PS4 imitates a slow link with this wait. */
    @Test
    fun shortWaitsAreNotStretched() {
        val waits = List(9) { val t0 = nanoTime(); sleepNanos(20_000_000); (nanoTime() - t0) / 1_000_000.0 }.sorted()
        assertTrue(waits[4] in 19.5..30.0, "20 ms took: $waits")
    }

    /** The app waits for a reply most of the time: it must notice it when it arrives, not when its next look is due. */
    @Test
    fun aReplyWakesTheReaderAtOnce() {
        val rounds = 20
        ServerSocket(0, InetAddress.LOOPBACK).use { server ->
            val t = thread("replies") {
                val s = server.accept().apply { tcpNoDelay = true }
                val b = ByteArray(1)
                repeat(rounds) {
                    s.inputStream.read(b, 0, 1)
                    val due = nanoTime() + 5_000_000 // not a sleep: some systems stretch short ones
                    while (nanoTime() < due) { /* busy */ }
                    s.outputStream.write(b, 0, 1)
                }
                s.close()
            }
            val times = Socket().use { c ->
                c.tcpNoDelay = true
                c.soTimeout = 5_000
                c.connect(InetAddress.LOOPBACK, server.localPort, 2_000)
                val b = ByteArray(1)
                List(rounds) {
                    val t0 = nanoTime()
                    c.outputStream.write(b, 0, 1)
                    assertEquals(1, c.inputStream.read(b, 0, 1))
                    (nanoTime() - t0) / 1_000_000.0
                }.sorted()
            }
            t.join(5_000)
            assertTrue(times[rounds / 2] in 5.0..40.0, "round trips in ms: $times")
        }
    }
}
