package com.ps4smartcheat.core.scan

import com.ps4smartcheat.core.backend.ConnectOptions
import com.ps4smartcheat.core.model.MemoryRegion
import com.ps4smartcheat.core.protocol.Ps4DebugClient
import com.ps4smartcheat.mockserver.MockPs4DebugServer
import com.ps4smartcheat.mockserver.MockPs4DebugServer.Companion.PROT_R
import com.ps4smartcheat.mockserver.MockPs4DebugServer.Companion.PROT_W
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import com.ps4smartcheat.testing.assertEquals
import com.ps4smartcheat.testing.assertFalse
import com.ps4smartcheat.testing.assertNull
import com.ps4smartcheat.testing.assertTrue
import kotlin.test.Test
import kotlin.random.Random

/** Memory sections: splitting, selections as address ranges, and first scans limited to them (every tier). */
class MemorySectionsTest {
    private val mib = 1L shl 20
    private fun region(name: String, start: Long, size: Long, prot: Int = 3) = MemoryRegion(name, start, start + size, 0, prot)

    @Test fun regionsAreSplitIntoPageAlignedParts() {
        val heap = region("heap", 0x1_0000_0000L, 10 * mib)
        val small = region("small", 0x2_0000_0000L, 0x3000)
        val s = MemorySections.split(listOf(small, heap), 4 * mib)
        assertEquals(4, s.size)
        assertEquals(listOf(0, 1, 2, 3), s.map { it.index })
        assertEquals(listOf(4 * mib, 4 * mib, 2 * mib), s.take(3).map { it.size }) // address order: heap first
        assertEquals("heap [rw-] 3/3", s[2].label)
        assertEquals("small [rw-]", s[3].label)
        assertTrue(s.all { (it.start - it.region.start) % MemorySections.PAGE == 0L })
        assertEquals(heap.end, s[2].end)
        // Whole regions, and a part size rounded up to pages.
        assertEquals(2, MemorySections.split(listOf(heap, small), 0).size)
        assertEquals(0x2000L, MemorySections.split(listOf(small), 5000).first().size)
    }

    @Test fun addressesAreFoundInTheirSection() {
        val s = MemorySections.split(listOf(region("a", 0x10000, 0x4000), region("b", 0x40000, 0x2000)), 0x1000)
        assertEquals(0, MemorySections.indexOf(s, 0x10000))
        assertEquals(3, MemorySections.indexOf(s, 0x13FFF))
        assertNull(MemorySections.indexOf(s, 0x14000)) // gap between regions
        assertEquals(5, MemorySections.indexOf(s, 0x41000))
        assertNull(MemorySections.indexOf(s, 0x42000))
        assertEquals(listOf(0, 2, 2, 0, 0, 1), MemorySections.counts(s, sequenceOf(0x11000L, 0x11004L, 0x12008L, 0x12FFCL, 0x41FF8L, 0x99999L)).toList())
        // Around: the section and its neighbours, never across into another region.
        assertEquals(listOf(2, 3), MemorySections.around(s, sequenceOf(0x13010L)).map { it.index })
        assertEquals(listOf(4, 5), MemorySections.around(s, sequenceOf(0x40010L)).map { it.index })
        assertEquals(listOf(0, 1, 2), MemorySections.around(s, sequenceOf(0x11000L, 0x11008L)).map { it.index })
    }

    @Test fun selectionsMergeAndClip() {
        val r = ScanRanges.of(listOf(0x3000L to 0x4000L, 0x1000L to 0x2000L, 0x2000L to 0x3000L, 0x8000L to 0x9000L))
        assertEquals(listOf(0x1000L to 0x4000L, 0x8000L to 0x9000L), r.ranges)
        assertEquals(0x4000L, r.totalBytes)
        assertTrue(r.covers(0x1800, 0x3800) && !r.covers(0x3800, 0x8800) && r.overlaps(0x3800, 0x8800))
        assertEquals(listOf(0x1000L to 0x2000L, 0x3000L to 0x4000L, 0x8000L to 0x9000L), r.minus(0x2000, 0x3000).ranges)
        assertEquals(r, r.minus(0x2000, 0x3000).plus(0x2000, 0x3000))
        val clipped = r.clip(listOf(region("x", 0x0, 0x2800, prot = 1), region("y", 0x8800, 0x1000)))
        assertEquals(listOf(Triple("x", 0x1000L, 0x2800L), Triple("y", 0x8800L, 0x9000L)), clipped.map { Triple(it.name, it.start, it.end) })
        assertEquals(1, clipped[0].prot)
        assertTrue(ScanRanges.NONE.isEmpty && ScanRanges.NONE.clip(listOf(region("x", 0, 0x1000))).isEmpty())
    }

    private fun results(vararg a: Long, truncated: Boolean = false) =
        ScanResults(ValueType.INT32, a.sortedArray(), ByteArray(a.size * 4), a.size, truncated)

    /** "Search near the last results" only narrows an unlimited search, from a complete, small result list. */
    @Test fun automaticSelectionRules() {
        val s = MemorySections.split(listOf(region("heap", 0x10000, 0x8000), region("data", 0x40000, 0x1000)), 0x1000)
        val pick = MemorySections.autoSelection(s, results(0x13010), null)!!
        assertEquals(listOf(0x12000L to 0x15000L), pick.ranges) // its section and both neighbours
        // A selection already made (by the user or earlier) is never replaced or widened.
        assertNull(MemorySections.autoSelection(s, results(0x13010), pick))
        assertNull(MemorySections.autoSelection(s, results(0x13010), ScanRanges.ofSections(listOf(s[0]))))
        // Too many, none, or an incomplete list.
        assertNull(MemorySections.autoSelection(s, results(*LongArray(21) { 0x10000L + it * 8 }), null))
        assertNull(MemorySections.autoSelection(s, results(), null))
        assertNull(MemorySections.autoSelection(s, results(0x13010, truncated = true), null))
        // A result outside every listed section: the list is out of date, nothing is narrowed (it would be left out).
        assertNull(MemorySections.autoSelection(s, results(0x13010, 0x90000), null))
        // Results everywhere: selecting every section changes nothing.
        val whole = MemorySections.split(listOf(region("data", 0x40000, 0x1000)), 0)
        assertNull(MemorySections.autoSelection(whole, results(0x40010), null))
    }

    // ------------------------------------------------------------------ scans limited to sections

    private val servers = ArrayList<MockPs4DebugServer>()
    private val clients = ArrayList<Ps4DebugClient>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val pid = 900
    private val base = 0x1_0000_0000L

    @AfterTest fun tearDown() {
        scope.cancel()
        runBlocking { clients.forEach { it.disconnect() } }
        servers.forEach { it.close() }
    }

    private fun rig(): Pair<MockPs4DebugServer, ScanController> {
        val server = MockPs4DebugServer().also { servers += it }
        server.faults.enableNg()
        val p = server.addProcess(MockPs4DebugServer.Process(pid, "eboot.bin", titleId = "MOCK00001"))
        Random(3).nextBytes(p.region("anon:heap", base, 4 shl 20, PROT_R or PROT_W).data)
        val client = Ps4DebugClient(maxReadChunk = 256 * 1024).also { clients += it }
        runBlocking { client.connect(ConnectOptions("127.0.0.1", server.port, readTimeoutMs = 5000, firmwareProbeTimeoutMs = 300)) }
        return server to ScanController(client, scope)
    }

    private suspend fun ScanController.run(type: ValueType, mode: ScanMode, value: String?, pref: BackendPreference, ranges: ScanRanges?): List<Long> {
        firstScan(pid, "eboot.bin", type, mode, value, options = ScanOptions(backend = pref, turboFetchMax = 1_000_000), ranges = ranges)
        val st = withTimeout(60_000) { status.first { it !is ScanStatus.Running } }
        assertTrue(st.toString(), st is ScanStatus.Completed)
        val r = results()!!
        return (0 until r.count).map { r.address(it) }
    }

    /** Every tier finds exactly the planted values inside the selected sections — also one across their shared border. */
    @Test fun aScanLimitedToSectionsFindsOnlyTheirValuesOnEveryTier() = runBlocking {
        val sections = MemorySections.split(listOf(region("anon:heap", base, 4L shl 20)), 1L shl 20) // 4 sections of 1 MiB
        val selected = ScanRanges.ofSections(listOf(sections[1], sections[2]))
        val inside = listOf(base + 0x10_0040, base + 0x1F_FFFE, base + 0x20_0100) // 0x1FFFFE straddles 1|2 (unaligned)
        val outside = listOf(base + 0x40, base + 0x30_0000)
        for (pref in listOf(BackendPreference.CLIENT, BackendPreference.TURBO)) {
            val (server, controller) = rig()
            val enc = ValueCodec.encodeLong(ValueType.INT32, 0x5EC71011)
            (inside + outside).forEach { server.poke(pid, it, enc) }
            val scannedBefore = server.serverScannedBytes.get()
            controller.firstScanAligned(selected, pref)
            val found = controller.results()!!.let { r -> (0 until r.count).map { r.address(it) } }
            assertEquals("$pref", inside.filter { it % 4 == 0L } , found.filter { it in inside || it in outside })
            assertTrue(found.all { a -> selected.covers(a, a + 4) })
            if (pref == BackendPreference.TURBO) {
                assertEquals(ScanBackendKind.TURBO, controller.lastStats.value!!.backend)
                assertEquals(2L shl 20, server.serverScannedBytes.get() - scannedBefore) // only the two sections
            }
            assertEquals(2L shl 20, controller.lastStats.value!!.scannedBytes)
            // Unaligned: the value across the border of the two sections is found as well.
            controller.firstScan(pid, "eboot.bin", ValueType.INT32, ScanMode.EXACT, "${0x5EC71011}", options = ScanOptions(backend = pref, alignment = 1), ranges = selected)
            withTimeout(60_000) { controller.status.first { it !is ScanStatus.Running } }
            val un = controller.results()!!.let { r -> (0 until r.count).map { r.address(it) } }
            assertEquals(inside, un.filter { it in inside || it in outside })
        }
    }

    private suspend fun ScanController.firstScanAligned(ranges: ScanRanges, pref: BackendPreference) {
        firstScan(pid, "eboot.bin", ValueType.INT32, ScanMode.EXACT, "${0x5EC71011}", options = ScanOptions(backend = pref, turboFetchMax = 1_000_000), ranges = ranges)
        val st = withTimeout(60_000) { status.first { it !is ScanStatus.Running } }
        assertTrue(st.toString(), st is ScanStatus.Completed)
    }

    @Test fun unknownInitialValueSnapshotsOnlyTheSelectedSections() = runBlocking {
        val sections = MemorySections.split(listOf(region("anon:heap", base, 4L shl 20)), 1L shl 20)
        val one = ScanRanges.ofSections(listOf(sections[3]))
        for (pref in listOf(BackendPreference.CLIENT, BackendPreference.TURBO)) {
            val (_, controller) = rig()
            controller.firstScan(pid, "eboot.bin", ValueType.INT32, ScanMode.UNKNOWN_INITIAL, null, options = ScanOptions(backend = pref), ranges = one)
            withTimeout(60_000) { controller.status.first { it !is ScanStatus.Running } }
            val view = controller.session.value!!
            assertEquals("$pref", (1L shl 20) / 4, view.snapshotCandidates)
        }
    }

    @Test fun anEmptyOrUnmappedSelectionIsRefused() = runBlocking {
        val (_, controller) = rig()
        val e = runCatching { controller.firstScan(pid, "eboot.bin", ValueType.INT32, ScanMode.EXACT, "1", ranges = ScanRanges.NONE) }.exceptionOrNull()
        assertTrue(e.toString(), e is IllegalArgumentException)
        controller.firstScan(pid, "eboot.bin", ValueType.INT32, ScanMode.EXACT, "1", ranges = ScanRanges.of(listOf(0x7_0000_0000L to 0x7_0000_1000L)))
        val st = withTimeout(10_000) { controller.status.first { it !is ScanStatus.Running } }
        assertTrue(st.toString(), st is ScanStatus.Failed && st.toString().contains("no longer mapped"))
        assertFalse(controller.isRunning)
    }
}
