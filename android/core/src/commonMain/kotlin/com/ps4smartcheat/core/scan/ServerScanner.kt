package com.ps4smartcheat.core.scan

import com.ps4smartcheat.platform.binarySearch
import com.ps4smartcheat.platform.ioDispatcher
import com.ps4smartcheat.core.backend.ProtocolException
import com.ps4smartcheat.core.model.MemoryRegion
import com.ps4smartcheat.core.protocol.NgProtocol
import com.ps4smartcheat.core.protocol.ServerScanTransport
import com.ps4smartcheat.core.protocol.Wire
import com.ps4smartcheat.core.util.LE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.ps4smartcheat.platform.AtomicBoolean
import kotlin.coroutines.coroutineContext

/** Scan execution backends, in default priority order. */
enum class ScanBackendKind(val label: String) {
    TURBO("Turbo Scan (PS4)"),
    SERVER("Server-side scan (PS4)"),
    CLIENT("Chunked scan (phone)"),
}

enum class BackendPreference(val label: String) {
    AUTO("Automatic"),
    TURBO("Prefer Turbo Scan"),
    SERVER("Prefer server-side scan"),
    CLIENT("Phone only"),
}

/** The selected server-side path cannot run this request; the caller falls back to the next backend. */
class ServerScanUnavailableException(message: String) : com.ps4smartcheat.core.protocol.InSyncAbort(message)

/**
 * ps4debug-NG server-side scanning. Wire sequences follow `proc.c` (iterative START/COUNT) and
 * `scan_turbo.c` (Turbo START/COUNT/GET/END/CANCEL, server-resident + segment list). Only naturally aligned
 * values are sent to the server (the iterative COUNT window is only exact for aligned candidates).
 *
 * Floats run on Turbo Scan only, translated so the PS4 finds exactly what the Android compare finds ([query]):
 * NG's own float "exact" is a fuzzy relative compare that differs from this app's rounded matching, so an exact
 * (rounded) or "between" scan is sent as NG's inclusive "value between" over [FloatRange]'s bounds; increased /
 * decreased compare the floats (NaN never counts, as here); changed / unchanged compare the raw bits, like the app,
 * by naming the same-width integer type for that step.
 */
class ServerScanner(private val t: ServerScanTransport) {

    companion object {
        /** Max bytes requested per iterative START (keeps cancellation latency bounded). */
        const val ITERATIVE_SLICE = 64L shl 20
        /** Max segment length for Turbo (u32 length field). */
        const val TURBO_SEGMENT_MAX = 0xFFFF_0000L
        const val GET_PAGE = 65_536
        /** Guard against a stream that never sends its sentinel (one frame per 16 MiB / 1/256 of the slots upstream). */
        private const val MAX_PROGRESS_FRAMES = 1L shl 24

        fun typeCode(type: ValueType): Int? = when (type) {
            ValueType.INT8 -> NgProtocol.VT_INT8
            ValueType.INT16 -> NgProtocol.VT_INT16
            ValueType.INT32 -> NgProtocol.VT_INT32
            ValueType.INT64 -> NgProtocol.VT_INT64
            else -> null
        }

        fun compareCode(mode: ScanMode): Int? = when (mode) {
            ScanMode.EXACT -> NgProtocol.CT_EXACT
            ScanMode.INCREASED -> NgProtocol.CT_INCREASED
            ScanMode.DECREASED -> NgProtocol.CT_DECREASED
            ScanMode.CHANGED -> NgProtocol.CT_CHANGED
            ScanMode.UNCHANGED -> NgProtocol.CT_UNCHANGED
            else -> null
        }

        /** Null when the request can run server-side ([turbo]: on Turbo Scan), otherwise the reason it cannot. */
        fun ineligibility(matcher: Matcher, options: ScanOptions, first: Boolean, turbo: Boolean = false): String? {
            val type = matcher.type
            if (type.isFloat && !turbo) return "${type.label} runs on Turbo Scan or on the phone (the iterative server compare differs)"
            if (!type.isFloat && typeCode(type) == null) return "${type.label} is compared on the phone"
            val firstModes = if (turbo) TURBO_FIRST_MODES else setOf(ScanMode.EXACT)
            if (first && matcher.mode !in firstModes) {
                return "only ${firstModes.joinToString(", ") { it.label.lowercase() }} first scans are offloaded"
            }
            if (options.effectiveAlignment(type) != type.size) return "unaligned scans run on the phone"
            if (query(matcher, turbo) == null) {
                return if (type.isFloat && matcher.mode in RANGE_MODES) "no ${type.label} value matches ${matcher.value?.text}"
                else "${matcher.mode.label} compares run on the phone (no verified PS4-side code)"
            }
            return null
        }

        /** First scans Turbo START runs (ps4debug-NG compares them with `proc_scan_compareValues`). */
        val TURBO_FIRST_MODES = setOf(ScanMode.EXACT, ScanMode.BIGGER_THAN, ScanMode.SMALLER_THAN, ScanMode.BETWEEN)
        private val RANGE_MODES = setOf(ScanMode.EXACT, ScanMode.BETWEEN, ScanMode.BIGGER_THAN, ScanMode.SMALLER_THAN)

        /** What the PS4 compares: NG value type, compare type and value data (low ‖ high for "between"). */
        class Query(val valueType: Int, val compareType: Int, val data: ByteArray?)

        /**
         * The NG compare equivalent to [matcher], or null when there is none. The iterative server scan takes the
         * original five integer compares; Turbo Scan also takes, verified in ps4debug-NG's source:
         * * integers: bigger / smaller than (2 / 3, typed signed compare) and between (4, inclusive, low ‖ high) in
         *   `proc_scan_compareValues`; increased / decreased by (6 / 8: memory == previous ± value at the type width,
         *   the same wrap-around as this app) in `scan_point_compare`;
         * * floats: exact (rounded), between, bigger / smaller than as an inclusive "between" over [FloatRange]'s
         *   bounds; increased / decreased as float compares; changed / unchanged on the raw bits.
         */
        fun query(matcher: Matcher, turbo: Boolean): Query? {
            val type = matcher.type
            if (!type.isFloat) {
                val vt = typeCode(type) ?: return null
                fun v(p: ParsedValue?) = (p as? ParsedValue.IntValue)?.let { ValueCodec.encode(it) }
                compareCode(matcher.mode)?.let { ct ->
                    val data = if (matcher.mode.needsValue) v(matcher.value) ?: return null else null
                    return Query(vt, ct, data)
                }
                if (!turbo) return null
                return when (matcher.mode) {
                    ScanMode.BIGGER_THAN -> v(matcher.value)?.let { Query(vt, NgProtocol.CT_BIGGER, it) }
                    ScanMode.SMALLER_THAN -> v(matcher.value)?.let { Query(vt, NgProtocol.CT_SMALLER, it) }
                    ScanMode.INCREASED_BY -> v(matcher.value)?.let { Query(vt, NgProtocol.CT_INCREASED_BY, it) }
                    ScanMode.DECREASED_BY -> v(matcher.value)?.let { Query(vt, NgProtocol.CT_DECREASED_BY, it) }
                    ScanMode.BETWEEN -> {
                        val a = (matcher.value as? ParsedValue.IntValue)?.value ?: return null
                        val b = (matcher.value2 as? ParsedValue.IntValue)?.value ?: a
                        Query(vt, NgProtocol.CT_BETWEEN, ValueCodec.encodeLong(type, minOf(a, b)) + ValueCodec.encodeLong(type, maxOf(a, b)))
                    }
                    else -> null
                }
            }
            if (!turbo) return null
            val fvt = if (type == ValueType.FLOAT32) NgProtocol.VT_FLOAT else NgProtocol.VT_DOUBLE
            val raw = if (type == ValueType.FLOAT32) NgProtocol.VT_INT32 else NgProtocol.VT_INT64
            fun range(b: FloatRange.Bounds?) = b?.let { Query(fvt, NgProtocol.CT_BETWEEN, FloatRange.encode(type, it)) }
            fun num(v: ParsedValue?) = (v as? ParsedValue.FloatValue)?.value
            return when (matcher.mode) {
                ScanMode.EXACT -> range((matcher.value as? ParsedValue.FloatValue)?.let { FloatRange.exact(type, it) })
                ScanMode.BETWEEN -> {
                    val a = num(matcher.value) ?: return null
                    val b = num(matcher.value2) ?: a
                    range(FloatRange.between(type, minOf(a, b), maxOf(a, b)))
                }
                ScanMode.BIGGER_THAN -> num(matcher.value)?.let { range(FloatRange.above(type, it)) }
                ScanMode.SMALLER_THAN -> num(matcher.value)?.let { range(FloatRange.below(type, it)) }
                ScanMode.INCREASED -> Query(fvt, NgProtocol.CT_INCREASED, null)
                ScanMode.DECREASED -> Query(fvt, NgProtocol.CT_DECREASED, null)
                ScanMode.CHANGED -> Query(raw, NgProtocol.CT_CHANGED, null)
                ScanMode.UNCHANGED -> Query(raw, NgProtocol.CT_UNCHANGED, null)
                else -> null
            }
        }

        /** Null when an unknown-initial-value snapshot of [type] can be kept on the PS4, otherwise why not. */
        fun snapshotIneligibility(type: ValueType, options: ScanOptions): String? = when {
            type.size > 8 || (!type.isFloat && typeCode(type) == null) -> "${type.label} snapshots are kept on the phone"
            options.effectiveAlignment(type) != type.size -> "unaligned scans run on the phone"
            else -> null
        }
    }

    private fun pattern(m: Matcher): ByteArray? = (m.value as? ParsedValue.IntValue)?.let { ValueCodec.encode(it) }

    // ------------------------------------------------------------------------------ iterative

    /** First scan with CMD_PROC_SCAN_START, one request per region slice. */
    suspend fun iterativeFirst(
        pid: Int, regions: List<MemoryRegion>, matcher: Matcher, options: ScanOptions, progress: ProgressListener,
    ): ScanResults {
        val vt = typeCode(matcher.type)!!
        val ct = compareCode(matcher.mode)!!
        val pat = pattern(matcher) ?: throw ServerScanUnavailableException("exact value required")
        val vl = matcher.type.size
        val builder = ResultsBuilder(matcher.type, options.maxResults)
        val total = regions.sumOf { it.size }
        var done = 0L
        progress(ScanProgress(0, total, 0, "Scanning on PS4"))
        for (r in regions) {
            var pos = r.start
            while (pos < r.end) {
                coroutineContext.ensureActive()
                val len = minOf(ITERATIVE_SLICE, r.end - pos) // multiple of 8 except at region end
                val start = pos
                t.exclusive("server scan", t.serverScanTimeoutMs) { w ->
                    val body = LE.buffer(NgProtocol.SCAN_START_PACKET_SIZE)
                        .putInt(pid).putLong(start).putInt(len.toInt()).put(vt.toByte()).put(ct.toByte()).put(0).putInt(vl).array()
                    w.send(w.header(NgProtocol.CMD_PROC_SCAN_START, body.size), body)
                    w.expectSuccess(NgProtocol.CMD_PROC_SCAN_START, w.readU32())
                    w.send(pat)
                    w.expectSuccess(NgProtocol.CMD_PROC_SCAN_START, w.readU32())
                    readRecordStream(w, vl) { off, buf, o ->
                        val a = start + (off.toLong() and 0xFFFFFFFFL)
                        if (a + vl <= start + len) builder.add(a, buf, o)
                    }
                    w.expectSuccess(NgProtocol.CMD_PROC_SCAN_START, w.readU32())
                }
                pos += len
                done += len
                progress(ScanProgress(done, total, builder.count.toLong(), "Scanning on PS4"))
            }
        }
        return builder.build()
    }

    /**
     * Refines [previous] with the client-driven CMD_PROC_SCAN_COUNT stream: only candidate offsets
     * (plus previous values when needed) go to the PS4, only matches come back.
     */
    suspend fun iterativeNext(
        pid: Int, previous: ScanResults, regions: List<MemoryRegion>, matcher: Matcher, options: ScanOptions,
        progress: ProgressListener,
    ): ScanResults {
        val vt = typeCode(matcher.type)!!
        val ct = compareCode(matcher.mode)!!
        val vl = matcher.type.size
        val needsPrev = matcher.mode.needsPrevious
        val pat = if (matcher.mode.needsValue) pattern(matcher) ?: throw ServerScanUnavailableException("value required") else null
        val entry = if (needsPrev) 4 + vl else 4
        val perChunk = NgProtocol.SCAN_COUNT_MAX_CHUNK / entry
        val alive = liveCandidates(previous, regions)
        val builder = ResultsBuilder(matcher.type, options.maxResults)
        val job = coroutineContext[Job]
        val total = previous.count.toLong()
        progress(ScanProgress(0, total, 0, "Refining on PS4"))
        val addrs = previous.addressArray()
        val values = previous.valuesArray()
        var i = 0
        var processed = 0L
        while (i < alive.size) {
            coroutineContext.ensureActive()
            // One COUNT command per group whose offsets fit the u32 offset field.
            val base = addrs[alive[i]]
            var j = i
            while (j < alive.size && addrs[alive[j]] - base <= 0xFFFF_FFFFL - vl) j++
            val from = i
            val to = j
            var cancelled = false
            t.exclusive("server refine", t.serverScanTimeoutMs) { w ->
                val body = LE.buffer(NgProtocol.SCAN_COUNT_PACKET_SIZE)
                    .putInt(pid).putLong(base).put(vt.toByte()).put(ct.toByte()).putInt(if (pat != null) vl else 0).array()
                w.send(w.header(NgProtocol.CMD_PROC_SCAN_COUNT, body.size), body)
                w.expectSuccess(NgProtocol.CMD_PROC_SCAN_COUNT, w.readU32())
                if (pat != null) w.send(pat)
                var k = from
                while (k < to) {
                    if (job?.isActive == false) { cancelled = true; break }
                    val n = minOf(perChunk, to - k)
                    val chunk = LE.buffer(4 + n * entry).putInt(n * entry)
                    for (q in k until k + n) {
                        val idx = alive[q]
                        chunk.putInt((addrs[idx] - base).toInt())
                        if (needsPrev) chunk.put(values, idx * vl, vl)
                    }
                    w.send(chunk.array())
                    readRecordStream(w, vl) { off, buf, o -> builder.add(base + (off.toLong() and 0xFFFFFFFFL), buf, o) }
                    k += n
                    processed += n
                    progress(ScanProgress(processed, total, builder.count.toLong(), "Refining on PS4"))
                }
                w.send(LE.buffer(4).putInt(-1).array())
                w.expectSuccess(NgProtocol.CMD_PROC_SCAN_COUNT, w.readU32())
            }
            if (cancelled) throw CancellationException("Scan cancelled")
            i = j
        }
        return builder.build()
    }

    /** Reads `u64 len` + `(u32 offset, value)` record batches until the all-ones sentinel. */
    private inline fun readRecordStream(w: Wire, vl: Int, onRecord: (Int, ByteArray, Int) -> Unit) {
        val rec = 4 + vl
        while (true) {
            val len = w.readU64()
            if (len == NgProtocol.SENTINEL) return
            if (len <= 0 || len > NgProtocol.SCAN_MAX_BATCH || len % rec != 0L) {
                w.invalidate()
                throw ProtocolException("Malformed scan result batch length $len")
            }
            val buf = w.readExactly(len.toInt())
            var o = 0
            while (o < buf.size) {
                onRecord(LE.i32(buf, o), buf, o + 4)
                o += rec
            }
        }
    }

    // ------------------------------------------------------------------------------ turbo

    /** Result of a Turbo step: locally fetched results plus the server-side survivor count. */
    class TurboStep(val results: ScanResults, val serverCount: Long, val epoch: Long)

    suspend fun turboFirst(
        pid: Int, regions: List<MemoryRegion>, matcher: Matcher, options: ScanOptions, progress: ProgressListener,
    ): TurboStep {
        val q = query(matcher, turbo = true)?.takeIf { it.data != null } ?: throw ServerScanUnavailableException("value required")
        val pat = q.data!!
        val segs = segments(regions)
        val total = regions.sumOf { it.size }
        val caps = t.capabilities
        val flags = NgProtocol.TS_SERVER_RESIDENT or NgProtocol.TS_SNAPSHOT_SEGMENTS or
            (if (options.turboAliasing && caps.turboAliasing) NgProtocol.TS_USE_ALIASING else 0)
        progress(ScanProgress(0, total, 0, "Turbo scan on PS4", indeterminate = true))
        var epoch = 0L
        val count = withServerCancel(pid) {
            t.exclusive("turbo scan", t.serverScanTimeoutMs) { w ->
                epoch = t.connectionEpoch
                val body = LE.buffer(NgProtocol.TURBO_START_PACKET_SIZE)
                    .putInt(pid).putLong(segs[0].first).putInt(segs[0].second.toInt())
                    .put(q.valueType.toByte()).put(q.compareType.toByte()).put(0).putInt(pat.size).putInt(flags).array()
                w.send(w.header(NgProtocol.TURBO_START, body.size), body)
                w.expectSuccess(NgProtocol.TURBO_START, w.readU32())
                w.send(pat)
                w.expectSuccess(NgProtocol.TURBO_START, w.readU32())
                val segBuf = LE.buffer(4 + segs.size * 12).putInt(segs.size)
                for ((a, l) in segs) segBuf.putLong(a).putInt(l.toInt())
                w.send(segBuf.array())
                val summary = w.readExactly(12)
                val stored = LE.i32(summary, 0)
                val n = LE.i64(summary, 4)
                if (stored != 1) {
                    if (w.readU64() != NgProtocol.SENTINEL) { w.invalidate(); throw ProtocolException("Turbo START: missing sentinel") }
                    w.expectSuccess(NgProtocol.TURBO_START, w.readU32())
                    throw ServerScanUnavailableException("PS4 resident result buffer full (too many matches to keep on the console)")
                }
                w.expectSuccess(NgProtocol.TURBO_START, w.readU32())
                if (n < 0) { w.invalidate(); throw ProtocolException("Turbo START: invalid count $n") }
                n
            }
        }
        progress(ScanProgress(total, total, count, "Fetching results"))
        return TurboStep(turboFetch(matcher.type, count, options), count, epoch)
    }

    /**
     * Unknown initial value on the PS4 (Turbo Phase B, `scan_turbo.c` START with `TS_SNAPSHOT`): every naturally aligned
     * slot of [regions] is copied into a snapshot held on the console (RAM, spilling to its disk), zeros included like
     * the Android tier. Nothing but progress crosses the network; refines run with [turboNext] against the snapshot
     * (it keeps each slot's value of the previous step). Wire: header → `CMD_SUCCESS`, `CMD_SUCCESS` → segment list →
     * plan `{u64 slots; u64 bytes}`, progress `u64 bytes done`… sentinel → summary `{u32 ok; u64 survivors}` →
     * `CMD_SUCCESS`.
     */
    suspend fun turboSnapshot(
        pid: Int, regions: List<MemoryRegion>, type: ValueType, progress: ProgressListener,
    ): TurboStep {
        val vt = if (type.isFloat) (if (type == ValueType.FLOAT32) NgProtocol.VT_FLOAT else NgProtocol.VT_DOUBLE) else typeCode(type)!!
        val segs = segments(regions)
        val total = regions.sumOf { it.size }
        val flags = NgProtocol.TS_SNAPSHOT or NgProtocol.TS_SNAPSHOT_SEGMENTS or NgProtocol.TS_SNAPSHOT_INCLUDE_ZEROS or NgProtocol.TS_SERVER_RESIDENT
        progress(ScanProgress(0, total, 0, "Snapshot on PS4"))
        var epoch = 0L
        val count = withServerCancel(pid) {
            t.exclusive("turbo snapshot", t.serverScanTimeoutMs) { w ->
                epoch = t.connectionEpoch
                val body = LE.buffer(NgProtocol.TURBO_START_PACKET_SIZE)
                    .putInt(pid).putLong(segs[0].first).putInt(segs[0].second.toInt())
                    .put(vt.toByte()).put(NgProtocol.CT_UNKNOWN_INITIAL.toByte()).put(0).putInt(0).putInt(flags).array()
                w.send(w.header(NgProtocol.TURBO_START, body.size), body)
                w.expectSuccess(NgProtocol.TURBO_START, w.readU32())
                w.expectSuccess(NgProtocol.TURBO_START, w.readU32())
                val segBuf = LE.buffer(4 + segs.size * 12).putInt(segs.size)
                for ((a, l) in segs) segBuf.putLong(a).putInt(l.toInt())
                w.send(segBuf.array())
                val plan = w.readExactly(16)
                val planBytes = LE.i64(plan, 8)
                var frames = 0L
                while (true) {
                    val done = w.readU64()
                    if (done == NgProtocol.SENTINEL) break
                    if (++frames > MAX_PROGRESS_FRAMES) { w.invalidate(); throw ProtocolException("Turbo snapshot: missing sentinel") }
                    progress(ScanProgress(done.coerceIn(0, planBytes), planBytes, 0, "Snapshot on PS4"))
                }
                val summary = w.readExactly(12)
                val ok = LE.i32(summary, 0)
                val n = LE.i64(summary, 4)
                w.expectSuccess(NgProtocol.TURBO_START, w.readU32())
                if (ok != 1) throw ServerScanUnavailableException("PS4 snapshot could not be stored (memory or disk space on the console)")
                if (n < 0) { w.invalidate(); throw ProtocolException("Turbo snapshot: invalid count $n") }
                n
            }
        }
        progress(ScanProgress(total, total, count, "Snapshot kept on PS4"))
        return TurboStep(ScanResults(type, LongArray(0), ByteArray(0), 0, count > 0, count), count, epoch)
    }

    /** Segments of at most [TURBO_SEGMENT_MAX] bytes covering [regions] (Turbo's segment list has u32 lengths). */
    private fun segments(regions: List<MemoryRegion>): List<Pair<Long, Long>> {
        val segs = ArrayList<Pair<Long, Long>>()
        for (r in regions) {
            var p = r.start
            while (p < r.end) {
                val len = minOf(TURBO_SEGMENT_MAX, r.end - p)
                segs += p to len
                p += len
            }
        }
        if (segs.isEmpty()) throw ServerScanUnavailableException("no regions")
        if (segs.size > NgProtocol.TURBO_MAX_SEGMENTS) throw ServerScanUnavailableException("too many segments")
        return segs
    }

    suspend fun turboNext(pid: Int, matcher: Matcher, options: ScanOptions, progress: ProgressListener): TurboStep {
        val q = query(matcher, turbo = true) ?: throw ServerScanUnavailableException("no PS4-side compare")
        val pat = q.data
        val flags = NgProtocol.TS_SERVER_RESIDENT or
            (if (options.turboAliasing && t.capabilities.turboRescanAliasing) NgProtocol.TS_RESCAN_ALIASING else 0)
        progress(ScanProgress(0, 0, 0, "Turbo refine on PS4", indeterminate = true))
        var epoch = 0L
        val count = withServerCancel(pid) {
            t.exclusive("turbo refine", t.serverScanTimeoutMs) { w ->
                epoch = t.connectionEpoch
                val body = LE.buffer(NgProtocol.TURBO_COUNT_PACKET_SIZE)
                    .putInt(pid).putLong(0).put(q.valueType.toByte()).put(q.compareType.toByte()).putInt(pat?.size ?: 0).putInt(flags).array()
                w.send(w.header(NgProtocol.TURBO_COUNT, body.size), body)
                w.expectSuccess(NgProtocol.TURBO_COUNT, w.readU32())
                if (pat != null) w.send(pat)
                // A snapshot session streams progress (u64, below the sentinel) before the sentinel; a list session none.
                var frames = 0
                while (true) {
                    val p = w.readU64()
                    if (p == NgProtocol.SENTINEL) break
                    if (++frames > MAX_PROGRESS_FRAMES) { w.invalidate(); throw ProtocolException("Turbo COUNT: missing progress sentinel") }
                    progress(ScanProgress(0, 0, 0, "Turbo refine on PS4", indeterminate = true))
                }
                val n = w.readU64()
                w.expectSuccess(NgProtocol.TURBO_COUNT, w.readU32())
                if (n < 0) { w.invalidate(); throw ProtocolException("Turbo COUNT: invalid count $n") }
                n
            }
        }
        return TurboStep(turboFetch(matcher.type, count, options), count, epoch)
    }

    /** Frees the server-resident session (best effort). */
    suspend fun turboEnd() {
        runCatching {
            t.exclusive("turbo end") { w ->
                w.send(w.header(NgProtocol.TURBO_END, 0))
                w.expectSuccess(NgProtocol.TURBO_END, w.readU32())
            }
        }
    }

    /** Pulls up to maxResults survivors with Turbo GET in pages. */
    private suspend fun turboFetch(type: ValueType, count: Long, options: ScanOptions): ScanResults {
        val vl = type.size
        val want = minOf(count, options.maxResults.toLong(), options.turboFetchMax.coerceAtLeast(1).toLong()).toInt()
        val builder = ResultsBuilder(type, options.maxResults)
        var start = 0
        while (start < want) {
            coroutineContext.ensureActive()
            val n = minOf(GET_PAGE, want - start)
            val s0 = start
            val got = t.exclusive("turbo fetch") { w ->
                val body = LE.buffer(NgProtocol.TURBO_GET_PACKET_SIZE).putInt(s0).putInt(n).putInt(0).array()
                w.send(w.header(NgProtocol.TURBO_GET, body.size), body)
                w.expectSuccess(NgProtocol.TURBO_GET, w.readU32())
                val hdr = w.readU32()
                val records = (hdr and 0x7FFFFFFF).toInt()
                val rec = 8 + vl * (if (hdr and 0x80000000L != 0L) 3 else 2)
                if (records > n) { w.invalidate(); throw ProtocolException("Turbo GET returned $records > $n records") }
                val buf = w.readExactly(records * rec)
                var o = 0
                repeat(records) {
                    builder.add(LE.i64(buf, o), buf, o + 8)
                    o += rec
                }
                w.expectSuccess(NgProtocol.TURBO_GET, w.readU32())
                records
            }
            if (got == 0) break
            start += got
        }
        return builder.build(serverTotal = count)
    }

    /**
     * Runs a blocking Turbo exchange; if the coroutine is cancelled meanwhile, sends CANCEL for [pid] on a
     * second connection so the PS4 stops early (the busy connection cannot receive commands). The server
     * session is indeterminate after a cancel, so it is ended before the cancellation propagates.
     */
    private suspend fun <T> withServerCancel(pid: Int, block: suspend () -> T): T = coroutineScope {
        val finished = AtomicBoolean(false)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get()) withContext(NonCancellable + ioDispatcher) {
                    t.sendSideChannel(NgProtocol.TURBO_CANCEL, LE.buffer(4).putInt(pid).array())
                }
            }
        }
        try {
            val r = block()
            finished.set(true)
            r
        } catch (e: CancellationException) {
            finished.set(true)
            withContext(NonCancellable) { turboEnd() }
            throw e
        } finally {
            finished.set(true)
            watcher.cancel()
        }
    }

    /** Indices of candidates still inside a readable region (unmapped ones would read as zeros). */
    private fun liveCandidates(previous: ScanResults, regions: List<MemoryRegion>): IntArray {
        val rs = regions.filter { it.isValid && it.isReadable }.sortedBy { it.start }
        val starts = LongArray(rs.size) { rs[it].start }
        val out = IntArray(previous.count)
        var n = 0
        val size = previous.type.size
        for (i in 0 until previous.count) {
            val a = previous.address(i)
            var idx = binarySearch(starts, a)
            if (idx < 0) idx = -idx - 2
            if (idx >= 0 && rs[idx].contains(a, size)) out[n++] = i
        }
        return out.copyOf(n)
    }
}
