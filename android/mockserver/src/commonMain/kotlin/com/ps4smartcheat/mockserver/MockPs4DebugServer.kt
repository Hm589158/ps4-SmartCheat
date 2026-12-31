package com.ps4smartcheat.mockserver

import com.ps4smartcheat.platform.AtomicLong
import com.ps4smartcheat.platform.ByteArrayOutputStream
import com.ps4smartcheat.platform.ConcurrentMap
import com.ps4smartcheat.platform.arraycopy
import com.ps4smartcheat.platform.asciiBytes
import com.ps4smartcheat.platform.asciiString
import com.ps4smartcheat.platform.compareUnsigned
import com.ps4smartcheat.platform.currentTimeMillis
import com.ps4smartcheat.platform.sleep
import kotlin.concurrent.Volatile
import com.ps4smartcheat.platform.DataInputStream
import okio.EOFException
import okio.IOException
import com.ps4smartcheat.platform.OutputStream
import com.ps4smartcheat.platform.InetAddress
import com.ps4smartcheat.platform.ServerSocket
import com.ps4smartcheat.platform.Socket
import com.ps4smartcheat.platform.SocketException
import com.ps4smartcheat.platform.ByteBuffer
import com.ps4smartcheat.platform.CopyOnWriteList
import com.ps4smartcheat.platform.Lock
import kotlin.random.Random
import com.ps4smartcheat.platform.withLock
import com.ps4smartcheat.platform.reverseBytes
import com.ps4smartcheat.platform.nanoTime
import com.ps4smartcheat.platform.sleepNanos
import com.ps4smartcheat.platform.thread
import com.ps4smartcheat.platform.AtomicInteger

/**
 * Deterministic, in-process simulation of a ps4debug server for automated tests and manual
 * app testing without a console.
 *
 * Written independently of the client code in :core so that client tests exercise the real wire
 * format. Behaviour follows ps4debug-NG `server.c` / `proc.c` for the supported commands:
 * CMD_VERSION, CMD_FW_VERSION, CMD_PROC_LIST, CMD_PROC_READ, CMD_PROC_WRITE, CMD_PROC_MAPS,
 * CMD_PROC_INFO, CMD_CONSOLE_END. Handler failures close the connection, like the real server.
 *
 * THIS IS A TEST BACKEND. It does not talk to a PlayStation 4.
 */
class MockPs4DebugServer(
    port: Int = 0,
    bindAddress: InetAddress = InetAddress.LOOPBACK,
) : AutoCloseable {

    class Region(
        val name: String,
        val start: Long,
        size: Int,
        val prot: Int,
        /** Value written to the `offset` field of the map entry. */
        val offset: Long = 0,
    ) {
        val data = ByteArray(size)
        val end: Long get() = start + data.size
        fun contains(addr: Long, len: Int) = addr >= start && addr + len <= end
    }

    class Process(
        val pid: Int,
        val name: String,
        val titleId: String = "",
        val contentId: String = "",
        val path: String = "",
        /** param.sfo APP_VER reported by the foreground-app command ("" = unreadable). */
        val appVersion: String = "",
    ) {
        val regions = CopyOnWriteList<Region>()
        fun region(name: String, start: Long, size: Int, prot: Int, offset: Long = 0): Region =
            Region(name, start, size, prot, offset).also { regions += it }
    }

    /** Fault injection switches. All default to normal behaviour. */
    class Faults {
        @Volatile var supportFirmwareCommand = true
        @Volatile var firmware = 1100
        @Volatile var version = "1.3"
        /** Reply CMD_SUCCESS to writes without changing memory (simulates a write that did not stick). */
        @Volatile var ignoreWrites = false
        /** Classic ps4debug: never verify, always CMD_SUCCESS, even for unmapped addresses. */
        @Volatile var classicWriteStatus = false
        /** Close the connection when this command arrives. */
        @Volatile var dropOnCommand: Int? = null
        /** Never answer this command (client must time out). */
        @Volatile var stallOnCommand: Int? = null
        /** For CMD_PROC_MAPS: announce more entries than are sent, then close. */
        @Volatile var truncatedMaps = false
        /** For CMD_PROC_LIST: send a garbage status word. */
        @Volatile var garbageStatusForList = false
        /** For CMD_PROC_READ: close after sending this many payload bytes (null = disabled). */
        @Volatile var dropReadAfterBytes: Int? = null
        /** Artificial delay per CMD_PROC_READ in ms. */
        @Volatile var readDelayMs = 0L
        /** Artificial delay per CMD_PROC_INFO in ms. */
        @Volatile var procInfoDelayMs = 0L
        /** Never answer CMD_PROC_INFO for this pid (the client must time out). */
        @Volatile var stallProcInfoPid: Int? = null

        // ---- ps4debug-NG emulation (off by default: the mock then behaves like a classic server) ----
        /** CMD_BRANDING reply (text before the NUL); null = command unsupported (no reply). */
        @Volatile var brand: String? = null
        @Volatile var capabilityLevel: String = "1.2"
        /** Enables CMD_PROC_AUTH and the iterative scan commands (0xBDAACC01/02). */
        @Volatile var ngScan = false
        /** Enables Turbo Scan CAPS/START/COUNT/GET/END/CANCEL. */
        @Volatile var turbo = false
        @Volatile var turboEngines = 0x7FF
        /** Resident survivor buffer cap (bytes); exceeding it makes START report resident_stored = 0. */
        @Volatile var turboResidentCapBytes = 256L shl 20
        /** Artificial server-side scan cost in ms per MiB scanned (for cancellation tests). */
        @Volatile var scanDelayMsPerMiB = 0L
        /** Classic servers close the connection on unknown process commands. */
        @Volatile var closeOnUnknownCommand = false
        /** Make the CMD_PROC_AUTH handshake fail. */
        @Volatile var rejectAuth = false
        /** Simulated link speed for server→client data in bytes/s (0 = unlimited loopback). */
        @Volatile var linkBytesPerSecond = 0L
        /** Simulated request round-trip latency in ms, applied once per received command. */
        @Volatile var linkLatencyMs = 0L

        /** ps4debug-NG code commands: assemble (0xBDAA0024) and FIND_XREFS_TO (0xBDAA0022). */
        @Volatile var codeTools = true
        /** CMD_PROC_ALLOC / CMD_PROC_FREE / CMD_PROC_ALLOC_HINTED (answered only when [brand] is set). */
        @Volatile var alloc = true
        /**
         * The kernel allocation fails. Like ps4debug-NG, the reply is still CMD_SUCCESS: CMD_PROC_ALLOC returns an
         * uninitialised address (here 0) and CMD_PROC_ALLOC_HINTED returns the hint itself (proc.c ignores the result).
         */
        @Volatile var allocFails = false
        /** Protection of allocated memory (the kernel uses VM_PROT_ALL). */
        @Volatile var allocProt = 7
        /** CMD_PROC_FREE replies CMD_SUCCESS but leaves the memory mapped. */
        @Volatile var freeIgnored = false

        /** Debugger commands (0xBDBBxxxx). */
        @Volatile var debugger = true
        /** Port the mock connects back to when the attach request names none (the real default is 755). */
        @Volatile var debugPort = 755
        /** CMD_DEBUG_CONTINUE answers CMD_ERROR (connection kept, like a failing PT_CONTINUE) this many times. */
        @Volatile var continueFailures = 0
        /** CMD_DEBUG_STEP(_THREAD) answers CMD_ERROR (PT_STEP failed); the connection is kept. */
        @Volatile var stepFails = false
        /** Delay before CMD_DEBUG_CONTINUE is processed (ms). */
        @Volatile var continueDelayMs = 0L
        /**
         * The PS4 does not notice that the session's client went away (e.g. Wi-Fi lost without a TCP reset): the
         * debug session and a paused game survive until DETACH arrives on another connection.
         */
        @Volatile var keepDebugOnDisconnect = false
        /**
         * Emulates ps4debug-NG with the configurable interrupt port (PR #1): a 12-byte attach body selects the
         * connect-back port. false = an unpatched build that ignores the field and always uses [debugPort].
         */
        @Volatile var attachPortOption = true

        /**
         * Pretends to be a payload at [level]: below 1.2 also turns off the attach `debug_port` option, like a build
         * without PR #1 (capability.h CAPABILITY_DEBUG_ATTACH_PORT).
         */
        fun capability(level: String) {
            capabilityLevel = level
            val (major, minor) = level.split('.').map { it.toIntOrNull() ?: 0 }.let { it.getOrElse(0) { 0 } to it.getOrElse(1) { 0 } }
            attachPortOption = major > 1 || (major == 1 && minor >= 2)
        }

        fun enableNg(turbo: Boolean = true) {
            brand = "ps4debug-NG by OSR v1.3.3 (MOCK)"
            ngScan = true
            this.turbo = turbo
        }
    }

    /** Per-connection state (ps4debug-NG keeps the Turbo session per client slot). */
    private class Conn {
        var turboType = 0
        var turboLen = 0
        var turboPid = 0
        var turboAddrs: LongArray? = null
        var turboVals: ByteArray? = null
        var turboCount = 0
        /** The resident set is a Phase B snapshot (COUNT streams progress frames before its sentinel). */
        var turboSnapshot = false
    }

    @Volatile private var authBits = 0
    /** Flags word of the last CMD_PROC_AUTH request (for tests). */
    @Volatile var lastAuthFlags = -1
        private set
    val authAttempts = AtomicInteger()

    /** Simulates a payload restart: the server-global scan authorisation is cleared. */
    fun revokeAuth() { authBits = 0 }
    @Volatile private var turboCancelPid = 0
    val serverScanCommands = AtomicInteger()
    /** Bytes of process memory the mock "scanned" on the server side. */
    val serverScannedBytes = AtomicLong()

    private val server = ServerSocket(port, bindAddress)
    val port: Int get() = server.localPort
    val faults = Faults()
    val processes = CopyOnWriteList<Process>()
    private val clients = CopyOnWriteList<Socket>()
    private val connOf = ConcurrentMap<Socket, Conn>()
    private val lock = Lock()
    @Volatile private var running = true

    val readRequests = AtomicInteger()
    val writeRequests = AtomicInteger()
    val foregroundRequests = AtomicInteger()
    val bulkWriteRequests = AtomicInteger()
    val aobRequests = AtomicInteger()
    /** CMD_CONSOLE_NOTIFY messages received (type, text). */
    val notifications = CopyOnWriteList<Pair<Int, String>>()

    private fun readBack(p: Process, addr: Long, len: Int): ByteArray = ByteArray(len).also { b -> lock.withLock { copyOut(p, addr, b) } }

    private fun levelAtLeast(major: Int, minor: Int): Boolean {
        val (a, b) = faults.capabilityLevel.split('.').map { it.toIntOrNull() ?: 0 }.let { it.getOrElse(0) { 0 } to it.getOrElse(1) { 0 } }
        return a > major || (a == major && b >= minor)
    }
    val connections = AtomicInteger()

    private val acceptThread = thread("mock-ps4debug-accept") {
        while (running) {
            val s = try { server.accept() } catch (e: IOException) { break }
            connections.incrementAndGet()
            clients += s
            thread("mock-ps4debug-client") { serve(s) }
        }
    }

    fun addProcess(p: Process): Process = p.also { processes += it }

    fun process(pid: Int): Process? = processes.firstOrNull { it.pid == pid }

    /** Simulates the game exiting. */
    fun killProcess(pid: Int) {
        processes.removeAll { it.pid == pid }
        if (orphanedAttachPid == pid) orphanedAttachPid = null
    }

    /** Simulates the game being closed and started again: same program and memory layout, new pid. */
    fun restartProcess(oldPid: Int, newPid: Int): Process {
        val old = requireNotNull(process(oldPid)) { "no process $oldPid" }
        val p = Process(newPid, old.name, old.titleId, old.contentId, old.path)
        for (r in old.regions) p.region(r.name, r.start, r.data.size, r.prot, r.offset).also { arraycopy(r.data, 0, it.data, 0, r.data.size) }
        killProcess(oldPid)
        return addProcess(p)
    }

    // ---- direct memory helpers for tests (simulate the game changing values) ----

    fun poke(pid: Int, address: Long, bytes: ByteArray) = lock.withLock {
        val r = requireNotNull(process(pid)).regions.first { it.contains(address, bytes.size) }
        arraycopy(bytes, 0, r.data, (address - r.start).toInt(), bytes.size)
    }

    fun peek(pid: Int, address: Long, len: Int): ByteArray = lock.withLock {
        val r = requireNotNull(process(pid)).regions.first { it.contains(address, len) }
        r.data.copyOfRange((address - r.start).toInt(), (address - r.start).toInt() + len)
    }

    fun pokeInt32(pid: Int, address: Long, v: Int) = poke(pid, address, le(4).putInt(v).array())
    fun peekInt32(pid: Int, address: Long): Int = ByteBuffer.wrap(peek(pid, address, 4)).int

    /** Disconnects every client (simulates Wi-Fi loss / payload crash). */
    fun dropAllClients() {
        clients.forEach { runCatching { it.close() } }
        clients.clear()
    }

    override fun close() {
        running = false
        runCatching { server.close() }
        dropAllClients()
        acceptThread.join(2000)
    }

    // ---------------------------------------------------------------------------------------------

    private fun serve(s: Socket) {
        try {
            s.tcpNoDelay = true
            val inp = DataInputStream(s.inputStream.buffered())
            val out = ThrottledOutput(s.outputStream).buffered(64 * 1024)
            val conn = Conn()
            connOf[s] = conn
            while (running && !s.isClosed) {
                val hdr = ByteArray(12)
                try { inp.readFully(hdr) } catch (e: EOFException) { break }
                val h = ByteBuffer.wrap(hdr)
                val magic = h.int
                val cmd = h.int
                val len = h.int
                if (magic != MAGIC) continue // real server silently ignores bad magic
                if (len < 0 || len > 0x100000) break
                val body = ByteArray(len).also { inp.readFully(it) }
                if (faults.linkLatencyMs > 0) sleep(faults.linkLatencyMs)
                if (faults.dropOnCommand == cmd) break
                if (faults.stallOnCommand == cmd) {
                    // Keep the socket open but never answer.
                    while (running && !s.isClosed) sleep(20)
                    break
                }
                val keepOpen = handle(cmd, ByteBuffer.wrap(body), inp, out, conn)
                out.flush()
                if (!keepOpen) break
            }
        } catch (e: SocketException) {
            // client went away
        } catch (e: IOException) {
            // ignore
        } finally {
            runCatching { s.close() }
            clients -= s
            dbg.clientGone(connOf[s])
            connOf.remove(s)
        }
    }

    /** @return false when the server would close the connection (handler returned 1). */
    private fun handle(cmd: Int, body: ByteBuffer, inp: DataInputStream, out: OutputStream, conn: Conn): Boolean {
        when (cmd) {
            CMD_VERSION -> {
                val v = faults.version.asciiBytes()
                out.write(le(4).putInt(v.size).array()); out.write(v)
                return true
            }
            CMD_FW_VERSION -> {
                if (faults.supportFirmwareCommand) out.write(le(2).putShort(faults.firmware.toShort()).array())
                return true // unsupported: classic server sends nothing
            }
            CMD_PROC_LIST -> {
                if (faults.garbageStatusForList) { out.write(le(4).putInt(0x12345678).array()); return true }
                val list = processes.toList()
                if (list.isEmpty()) { status(out, CMD_DATA_NULL); return false }
                status(out, CMD_SUCCESS)
                out.write(le(4).putInt(list.size).array())
                for (p in list) {
                    out.write(fixed(p.name, 32))
                    out.write(le(4).putInt(p.pid).array())
                }
                return true
            }
            CMD_PROC_INFO -> {
                if (body.capacity() < 4) { status(out, CMD_DATA_NULL); return true }
                val pid = body.int
                if (faults.procInfoDelayMs > 0) sleep(faults.procInfoDelayMs)
                if (faults.stallProcInfoPid == pid) {
                    // Keep the socket open but never answer (like a kernel call that does not return).
                    val until = currentTimeMillis() + 60_000
                    while (running && currentTimeMillis() < until) sleep(20)
                    return false
                }
                val p = process(pid)
                status(out, CMD_SUCCESS)
                // Real server answers even for unknown pids (with zeroed fields).
                out.write(le(4).putInt(p?.pid ?: 0).array())
                out.write(fixed(p?.name ?: "", 40))
                out.write(fixed(p?.path ?: "", 64))
                out.write(fixed(p?.titleId ?: "", 16))
                out.write(fixed(p?.contentId ?: "", 64))
                return true
            }
            CMD_PROC_MAPS -> {
                if (body.capacity() < 4) { status(out, CMD_ERROR); return false }
                val p = process(body.int) ?: run { status(out, CMD_ERROR); return false }
                val regions = p.regions.toList()
                status(out, CMD_SUCCESS)
                val announced = if (faults.truncatedMaps) regions.size + 5 else regions.size
                out.write(le(4).putInt(announced).array())
                for (r in regions) {
                    out.write(fixed(r.name, 32))
                    out.write(le(26).putLong(r.start).putLong(r.end).putLong(r.offset).putShort(r.prot.toShort()).array())
                }
                return !faults.truncatedMaps
            }
            CMD_PROC_READ -> {
                readRequests.incrementAndGet()
                if (body.capacity() < 16) { status(out, CMD_DATA_NULL); return false }
                val pid = body.int; val addr = body.long; val length = body.int.toLong() and 0xFFFFFFFFL
                if (faults.readDelayMs > 0) sleep(faults.readDelayMs)
                status(out, CMD_SUCCESS)
                val p = process(pid)
                val dropAfter = faults.dropReadAfterBytes
                var sent = 0L
                var a = addr
                while (sent < length) {
                    val n = minOf(0x10000L, length - sent).toInt()
                    val chunk = ByteArray(n)
                    if (p != null) lock.withLock { copyOut(p, a, chunk) }
                    if (dropAfter != null && sent + n > dropAfter) {
                        out.write(chunk, 0, (dropAfter - sent).toInt().coerceAtLeast(0))
                        out.flush()
                        return false
                    }
                    out.write(chunk)
                    sent += n; a += n
                }
                return true
            }
            CMD_PROC_WRITE -> {
                writeRequests.incrementAndGet()
                if (body.capacity() < 16) { status(out, CMD_DATA_NULL); return false }
                val pid = body.int; val addr = body.long; val length = body.int
                status(out, CMD_SUCCESS)
                out.flush()
                val data = ByteArray(length).also { inp.readFully(it) }
                val p = process(pid)
                var ok = p != null
                if (!faults.ignoreWrites && p != null) {
                    lock.withLock { ok = copyIn(p, addr, data) }
                }
                // ps4debug-NG 1.1+: CMD_SUCCESS only when its own read-back matches (proc.c proc_write_mem_status).
                if (ok && p != null && faults.brand != null && levelAtLeast(1, 1)) ok = readBack(p, addr, data.size).contentEquals(data)
                status(out, if (faults.classicWriteStatus || ok) CMD_SUCCESS else CMD_ERROR)
                return true
            }
            CMD_PROC_SCAN_AOB_MULTI -> {
                // proc.c proc_scan_aob_multi_handle + aob_scan.h: the nth match of each pattern (0 if fewer).
                if (faults.brand == null) return false
                aobRequests.incrementAndGet()
                val pid = body.int; val address = body.long; val length = body.int.toLong() and 0xFFFFFFFFL
                body.get(); val blobLen = body.int
                status(out, CMD_SUCCESS); out.flush()
                val blob = ByteArray(blobLen).also { inp.readFully(it) }
                val bb = ByteBuffer.wrap(blob)
                val pats = ArrayList<Triple<Int, ByteArray, ByteArray>>()
                var c = 0
                while (c + 5 <= blobLen) {
                    val nth = blob[c].toInt() and 0xFF
                    val len = bb.getInt(c + 1)
                    if (len <= 0 || c + 5 + 2 * len > blobLen) break
                    pats += Triple(nth, blob.copyOfRange(c + 5, c + 5 + len), blob.copyOfRange(c + 5 + len, c + 5 + 2 * len))
                    c += 5 + 2 * len
                }
                if (pats.isEmpty()) { status(out, CMD_DATA_NULL); return false }
                status(out, CMD_SUCCESS)
                val p = process(pid)
                val mem = if (p != null) readBack(p, address, length.toInt()) else ByteArray(length.toInt())
                val res = le(pats.size * 8)
                for ((nth, pat, mask) in pats) {
                    var count = 0
                    var hit = 0L
                    var j = 0
                    while (j + pat.size <= mem.size) {
                        if (pat.indices.all { k -> mask[k].toInt() != 1 || mem[j + k] == pat[k] }) {
                            if (++count == nth) { hit = address + j; break }
                        }
                        j++
                    }
                    res.putLong(hit)
                }
                out.write(res.array())
                status(out, CMD_SUCCESS)
                return true
            }
            CMD_PROC_WRITE_MULTI -> {
                if (faults.brand == null) return false
                bulkWriteRequests.incrementAndGet()
                val pid = body.int; val count = body.int; val flags = body.int
                if (count > 0xFFFF) { status(out, CMD_ERROR); return true }
                status(out, CMD_SUCCESS); out.flush()
                val st = ByteArray(count)
                val p = process(pid)
                for (i in 0 until count) {
                    val h = ByteArray(12).also { inp.readFully(it) }
                    val hb = ByteBuffer.wrap(h)
                    val addr = hb.long; val len = hb.int
                    if (len > 0x100000) { status(out, CMD_ERROR); return false }
                    val data = ByteArray(len).also { inp.readFully(it) }
                    var ok = p != null
                    if (ok && !faults.ignoreWrites) lock.withLock { ok = copyIn(p!!, addr, data) }
                    st[i] = when {
                        p == null -> 1
                        !ok -> 4
                        !readBack(p, addr, len).contentEquals(data) -> 3
                        else -> 0
                    }
                }
                if (flags and 1 != 0) out.write(st)
                status(out, if (flags and 1 == 0 && st.any { it.toInt() != 0 }) CMD_ERROR else CMD_SUCCESS)
                return true
            }
            CMD_CONSOLE_END -> return false
            CMD_CONSOLE_NOTIFY -> {
                // console.c console_notify_handle: {u32 type; u32 length} then the text, then CMD_SUCCESS.
                val type = body.int; val len = body.int
                val text = ByteArray(len).also { inp.readFully(it) }
                notifications += type to text.decodeToString().trimEnd('\u0000')
                status(out, CMD_SUCCESS)
                return true
            }
            CMD_CONSOLE_FOREGROUND_APP -> {
                if (faults.brand == null) return false // unknown to classic servers: they drop the connection
                foregroundRequests.incrementAndGet()
                // console.c: the first process named eboot.bin, its proc info, version from param.sfo.
                val p = processes.sortedBy { it.pid }.firstOrNull { it.name == "eboot.bin" }
                val r = le(132)
                if (p != null) {
                    r.putInt(p.pid)
                    fun fixed(t: String, n: Int) = r.put(t.asciiBytes().copyOf(n))
                    fixed(p.titleId, 16); fixed(p.contentId, 64); fixed(p.name, 40); fixed(p.appVersion, 8)
                }
                status(out, CMD_SUCCESS)
                out.write(r.array())
                return true
            }
            CMD_BRANDING -> {
                val b = faults.brand ?: return !faults.closeOnUnknownCommand
                val bytes = (b + "\u0000" + faults.capabilityLevel).asciiBytes()
                out.write(le(4).putInt(bytes.size).array()); out.write(bytes)
                return true
            }
            CMD_PROC_AUTH -> {
                if (!faults.ngScan) return !faults.closeOnUnknownCommand
                return ng.auth(body, inp, out)
            }
            CMD_SCAN_START -> return if (faults.ngScan) ng.iterativeStart(body, inp, out) else !faults.closeOnUnknownCommand
            CMD_SCAN_COUNT -> return if (faults.ngScan) ng.iterativeCount(body, inp, out) else !faults.closeOnUnknownCommand
            TURBO_CAPS -> {
                if (!faults.turbo) return !faults.closeOnUnknownCommand
                status(out, CMD_SUCCESS)
                out.write(le(16).putInt(1).putInt(faults.turboEngines).putInt(4).putInt(0).array())
                return true
            }
            TURBO_START -> return if (faults.turbo) ng.turboStart(body, inp, out, conn) else !faults.closeOnUnknownCommand
            TURBO_COUNT -> return if (faults.turbo) ng.turboCount(body, inp, out, conn) else !faults.closeOnUnknownCommand
            TURBO_GET -> return if (faults.turbo) ng.turboGet(body, out, conn) else !faults.closeOnUnknownCommand
            TURBO_END -> {
                if (!faults.turbo) return !faults.closeOnUnknownCommand
                if (authBits and 2 == 0) { status(out, CMD_DATA_NULL); return false }
                conn.turboAddrs = null; conn.turboVals = null; conn.turboCount = 0
                status(out, CMD_SUCCESS); return true
            }
            TURBO_CANCEL -> {
                if (!faults.turbo) return !faults.closeOnUnknownCommand
                if (authBits and 2 == 0 || body.capacity() < 4) { status(out, CMD_DATA_NULL); return false }
                val pid = body.int
                if (pid == 0) { status(out, CMD_DATA_NULL); return false }
                turboCancelPid = pid
                status(out, CMD_SUCCESS); return true
            }
            CMD_PROC_ALLOC, CMD_PROC_ALLOC_HINTED, CMD_PROC_FREE ->
                return if (faults.brand != null && faults.alloc) allocCommand(cmd, body, out) else unknownProc(out)
            CMD_PROC_ASSEMBLE -> return if (faults.brand != null && faults.codeTools) code.assemble(body, out) else unknownProc(out)
            CMD_PROC_FIND_XREFS_TO -> return if (faults.brand != null && faults.codeTools) code.xrefsTo(body, out) else unknownProc(out)
            in 0xBDBB0001.toInt()..0xBDBB0013.toInt(), CMD_DEBUG_PROCESS_STOP ->
                return if (faults.brand != null && faults.debugger) dbg.handle(cmd, body, out, conn) else !faults.closeOnUnknownCommand
            else -> return !faults.closeOnUnknownCommand // unknown commands: ignored (NG) or connection closed (classic)
        }
    }

    // ------------------------------------------------------------------ ps4debug-NG scan emulation

    private val ng = NgScan()
    private val code = CodeEmulation()
    private val dbg = DebugEmulation()

    /** Number of CMD_PROC_ALLOC(_HINTED) requests (for tests). */
    val allocRequests = AtomicInteger()

    /** ps4debug-NG proc.c proc_alloc_handle / proc_free_handle / proc_alloc_hinted_handle; kdebugger hooks.c. */
    private fun allocCommand(cmd: Int, body: ByteBuffer, out: OutputStream): Boolean {
        val page = 0x4000L
        when (cmd) {
            CMD_PROC_FREE -> {
                if (body.capacity() < 16) { status(out, CMD_DATA_NULL); return true }
                val pid = body.int; val addr = body.long; val len = body.int.toLong() and 0xFFFFFFFFL
                val p = process(pid)
                if (p != null && !faults.freeIgnored) lock.withLock {
                    val end = addr + ((len + page - 1) and (page - 1).inv())
                    p.regions.removeAll { it.start >= addr && it.end <= end }
                }
                status(out, CMD_SUCCESS)
                return true
            }
            else -> {
                allocRequests.incrementAndGet()
                val hinted = cmd == CMD_PROC_ALLOC_HINTED
                if (body.capacity() < if (hinted) 16 else 8) { status(out, CMD_DATA_NULL); return true }
                val pid = body.int
                val hint = if (hinted) body.long else 0L
                val len = body.int.toLong() and 0xFFFFFFFFL
                val p = process(pid)
                var result = hint // what the server sends when the kernel call fails
                if (p != null && !faults.allocFails && len in 1..0x10000000L) lock.withLock {
                    val size = (len + page - 1) and (page - 1).inv()
                    var a = (maxOf(hint, 0x10000L) + page - 1) and (page - 1).inv()
                    for (r in p.regions.sortedBy { it.start }) {
                        if (r.end <= a) continue
                        if (r.start >= a + size) break
                        a = (r.end + page - 1) and (page - 1).inv()
                    }
                    p.region("", a, size.toInt(), faults.allocProt)
                    result = a
                }
                status(out, CMD_SUCCESS)
                out.write(le(8).putLong(result).array())
                return true
            }
        }
    }

    /** proc_handle's default branch: CMD_ERROR and the handler returns 1 (connection closed). */
    private fun unknownProc(out: OutputStream): Boolean { status(out, CMD_ERROR); return false }

    // ------------------------------------------------------------------ code commands (assemble / xrefs)

    private inner class CodeEmulation {
        /** assemble.c: CMD_SUCCESS + {u32 byte_len, u32 insn_count} + bytes, or CMD_ERROR + {u32 errno, u32 len} + message (closes). */
        fun assemble(body: ByteBuffer, out: OutputStream): Boolean {
            if (body.capacity() < 12) { status(out, CMD_DATA_NULL); return false }
            val base = body.long
            body.int // syntax
            val text = ByteArray(body.remaining()).also { body.get(it) }.let { asciiString(it) }
            return try {
                val (bytes, count) = MiniAssembler.assemble(text, base)
                status(out, CMD_SUCCESS)
                out.write(le(8).putInt(bytes.size).putInt(count).array())
                out.write(bytes)
                true
            } catch (e: MiniAssembler.AsmError) {
                val m = e.message!!.asciiBytes()
                status(out, CMD_ERROR)
                out.write(le(8).putInt(e.errno).putInt(m.size).array())
                out.write(m)
                false
            }
        }

        /** proc.c proc_find_xrefs_to_handle: CMD_SUCCESS, u64 addresses, u64 0xFFFFFFFFFFFFFFFF. */
        fun xrefsTo(body: ByteBuffer, out: OutputStream): Boolean {
            if (body.capacity() < 24) { status(out, CMD_DATA_NULL); return false }
            val pid = body.int; val start = body.long; val len = body.int.toLong() and 0xFFFFFFFFL; val target = body.long
            status(out, CMD_SUCCESS)
            val p = process(pid)
            if (p != null) {
                val mem = ByteArray(len.toInt())
                lock.withLock { copyOut(p, start, mem) }
                for (a in MiniAssembler.ripTargets(mem, start)) if (a.second == target) out.write(le(8).putLong(a.first).array())
            }
            out.write(le(8).putLong(-1L).array())
            return true
        }
    }

    // ------------------------------------------------------------------ debugger (attach / watchpoints / interrupts)

    /** One watchpoint slot as set by CMD_DEBUG_SET_WATCHPOINT. [lenCode] is the DR7 LEN encoding. */
    class Watchpoint(val enabled: Boolean, val lenCode: Int, val breakType: Int, val address: Long) {
        val size: Int get() = when (lenCode) { 0 -> 1; 1 -> 2; 3 -> 4; else -> 8 }
    }

    private class DebugState(val pid: Int, val owner: Conn?, val events: Socket) {
        val watch = arrayOfNulls<Watchpoint>(4)
        @Volatile var stoppedRegs: ByteArray = ByteArray(176)
        val resume = Gate()
        val lock = Lock()
        /** The "game" is in a ptrace stop (paused) until CONTINUE / STEP / DETACH. */
        @Volatile var stopped = false
        /** CMD_DEBUG_STEP(_THREAD) was accepted: the thread traps after its next instruction. */
        @Volatile var stepping = false
        /**
         * An execution breakpoint matched: like debug.c, the server steps the thread past the instruction itself and
         * only then reports the stop — with the registers from **before** the instruction.
         */
        @Volatile var pendingExecPacket: ByteArray? = null
    }

    /** How long the mock game waits at a breakpoint / step stop for CONTINUE or STEP before it gives up waiting. */
    @Volatile var stopTimeoutMs = 5000L
    /** Thread id of the mock game's only thread. */
    val gameLwpid: Int = 100001
    /** Number of CMD_DEBUG_STEP / CMD_DEBUG_STEP_THREAD requests accepted (for tests). */
    val steps = AtomicInteger()

    /** True while the game is paused at a reported stop (for tests). */
    val gamePaused: Boolean get() = debug?.stopped == true
    /** Number of times a paused game was let go (CONTINUE or teardown). */
    val gameResumes = AtomicInteger()
    /** CMD_DEBUG_DETACH requests that found a session (any connection). */
    val detaches = AtomicInteger()

    @Volatile private var debug: DebugState? = null
    /** Number of CMD_DEBUG_CONTINUE requests (for tests). */
    val continues = AtomicInteger()
    /** Last CMD_DEBUG_PROCESS_STOP (pid, state) for tests. */
    @Volatile var lastProcessStop: Pair<Int, Int>? = null
        private set
    val debugAttached: Boolean get() = debug != null
    /** Port the last successful or attempted connect-back went to (for tests). */
    @Volatile var lastAttachPort: Int? = null
        private set
    /** Body length of the last CMD_DEBUG_ATTACH (8 = legacy, 12 = with debug_port); null if none was received. */
    @Volatile var lastAttachBodySize: Int? = null
        private set
    /**
     * pid left ptrace-attached without a session because the connect-back failed — what the real server does
     * (it attaches before connecting back). Cleared when the game exits or restarts.
     */
    @Volatile var orphanedAttachPid: Int? = null
    fun watchpoints(): List<Watchpoint?> = debug?.watch?.toList() ?: emptyList()

    private inner class DebugEmulation {
        fun handle(cmd: Int, body: ByteBuffer, out: OutputStream, conn: Conn): Boolean {
            if (cmd == CMD_DEBUG_PROCESS_STOP) {
                if (body.capacity() < 5) { status(out, CMD_DATA_NULL); return false }
                val pid = body.int; val state = body.get().toInt()
                if (state > 2 || pid == 0) { status(out, CMD_ERROR); return false }
                lastProcessStop = pid to state
                status(out, CMD_SUCCESS); return true
            }
            if (cmd == CMD_DEBUG_ATTACH) return attach(body, out, conn)
            val d = debug ?: run { status(out, CMD_ERROR); return false } // handlers: not attached → CMD_ERROR, return 1
            when (cmd) {
                CMD_DEBUG_DETACH -> { detaches.incrementAndGet(); teardown(); status(out, CMD_SUCCESS); return true }
                CMD_DEBUG_SET_WATCHPOINT -> {
                    if (body.capacity() < 24) { status(out, CMD_DATA_NULL); return false }
                    val index = body.int; val enabled = body.int; val len = body.int; val type = body.int; val addr = body.long
                    if (index !in 0..3) { status(out, CMD_INVALID_INDEX); return false }
                    d.watch[index] = if (enabled != 0) Watchpoint(true, len, type, addr) else null
                    status(out, CMD_SUCCESS); return true
                }
                CMD_DEBUG_CONTINUE -> {
                    // debug.c debug_continue_handle: PT_CONTINUE; CMD_SUCCESS or CMD_ERROR, the handler returns 0 either way.
                    continues.incrementAndGet()
                    if (faults.continueDelayMs > 0) sleep(faults.continueDelayMs)
                    if (!d.stopped) { status(out, CMD_ERROR); return true } // PT_CONTINUE on a running process fails
                    if (faults.continueFailures > 0) { faults.continueFailures--; status(out, CMD_ERROR); return true }
                    d.stopped = false
                    gameResumes.incrementAndGet()
                    d.resume.open()
                    status(out, CMD_SUCCESS); return true
                }
                CMD_DEBUG_GETREGS -> {
                    // debug.c debug_getregs_handle: {u32 lwpid} → CMD_SUCCESS + 176 bytes; PT_GETREGS failure → CMD_ERROR, return 1.
                    if (body.capacity() < 4) { status(out, CMD_DATA_NULL); return false }
                    if (body.int != gameLwpid || !d.stopped) { status(out, CMD_ERROR); return false }
                    status(out, CMD_SUCCESS); out.write(d.stoppedRegs); return true
                }
                CMD_DEBUG_STEP, CMD_DEBUG_STEP_THREAD -> {
                    // debug.c debug_step_handle / debug_step_thread_handle: PT_STEP; CMD_SUCCESS or CMD_ERROR, returns 0.
                    if (cmd == CMD_DEBUG_STEP_THREAD && body.capacity() >= 4 && body.int != gameLwpid) { status(out, CMD_ERROR); return true }
                    if (!d.stopped || faults.stepFails) { status(out, CMD_ERROR); return true } // PT_STEP needs a stopped process
                    steps.incrementAndGet()
                    d.stepping = true
                    d.stopped = false
                    d.resume.open()
                    status(out, CMD_SUCCESS); return true
                }
                else -> { status(out, CMD_ERROR); return false }
            }
        }

        private fun attach(body: ByteBuffer, out: OutputStream, conn: Conn): Boolean {
            lastAttachBodySize = body.capacity()
            if (debug != null) { status(out, CMD_ALREADY_DEBUG); return false }
            if (body.capacity() < 4) { status(out, CMD_DATA_NULL); return false }
            val pid = body.int
            // debug_port.h debug_attach_resolve_port: validated before PT_ATTACH, so a bad port never attaches.
            var port = faults.debugPort
            if (faults.attachPortOption && body.capacity() >= 12) {
                val requested = body.getInt(8).toLong() and 0xFFFFFFFFL
                if (requested > 0xFFFF) { status(out, CMD_ERROR); return false }
                if (requested != 0L) port = requested.toInt()
            }
            if (process(pid) == null || orphanedAttachPid == pid) { status(out, CMD_ERROR); return false } // PT_ATTACH fails
            val ip = if (body.capacity() >= 8) ByteArray(4).also { body.position(4); body.get(it) } else InetAddress.LOOPBACK.address
            lastAttachPort = port
            val events = try {
                Socket().apply { tcpNoDelay = true; connect(InetAddress(ip), port, 2000) }
            } catch (e: IOException) {
                orphanedAttachPid = pid // attached by ptrace, but no session (upstream behaviour)
                status(out, CMD_ERROR); return false
            }
            debug = DebugState(pid, conn, events)
            status(out, CMD_SUCCESS)
            return true
        }

        fun teardown() {
            val d = debug ?: return
            debug = null
            runCatching { d.events.close() }
            d.stepping = false
            d.pendingExecPacket = null
            if (d.stopped) { d.stopped = false; gameResumes.incrementAndGet() } // PT_DETACH resumes a stopped process
            d.resume.open(1000) // never leave the "game" blocked
        }

        fun clientGone(conn: Conn?) { if (conn != null && debug?.owner === conn && !faults.keepDebugOnDisconnect) teardown() }
    }

    /**
     * Test hook: the game executes the instruction at [rip] ([length] bytes) that accesses `[address, address+size)`.
     * If an enabled watchpoint of the attached debugger matches, the mock reports a SIGTRAP stop with RIP after the
     * instruction (data watchpoints trap after execution) and blocks this caller until CMD_DEBUG_CONTINUE / detach.
     * @return true if the access was trapped.
     */
    fun gameAccess(
        pid: Int, rip: Long, length: Int, address: Long, size: Int, write: Boolean,
        registers: Map<String, Long> = emptyMap(), threadName: String = "GameMain", timeoutMs: Long = 5000,
    ): Boolean {
        val d = debug?.takeIf { it.pid == pid } ?: return false
        val slot = d.watch.indices.firstOrNull { i ->
            val w = d.watch[i] ?: return@firstOrNull false
            val typeOk = when (w.breakType) { 1 -> write; 3 -> true; else -> false }
            typeOk && address < w.address + w.size && w.address < address + size
        } ?: return false
        val regs = regBlock(registers, rip + length)
        report(d, packet(d, threadName, regs, 1L shl slot), regs, timeoutMs)
        return true
    }

    private fun regBlock(registers: Map<String, Long>, rip: Long): ByteArray {
        val regs = le(176)
        val gpr = listOf("r15", "r14", "r13", "r12", "r11", "r10", "r9", "r8", "rdi", "rsi", "rbp", "rbx", "rdx", "rcx", "rax")
        for (n in gpr) regs.putLong(registers[n] ?: 0L)
        regs.putInt(1).putShort(0).putShort(0).putInt(0).putShort(0).putShort(0)
        regs.putLong(rip).putLong(0x43).putLong(0x202).putLong(registers["rsp"] ?: 0x7EFF000L).putLong(0x3B)
        return regs.array()
    }

    private fun packet(d: DebugState, threadName: String, regs: ByteArray, dr6: Long): ByteArray {
        val pkt = le(0x4A0)
        pkt.putInt(gameLwpid).putInt((5 shl 8) or 0x7F)
        pkt.put(fixed(threadName, 40))
        pkt.put(regs)
        pkt.position(48 + 176 + 832)
        for (i in 0 until 16) pkt.putLong(
            when (i) {
                in 0..3 -> d.watch[i]?.address ?: 0L
                6 -> dr6
                else -> 0L
            },
        )
        return pkt.array()
    }

    /** Reports a stop on the interrupt channel and blocks the game thread until CONTINUE / STEP / detach. */
    private fun report(d: DebugState, pkt: ByteArray, currentRegs: ByteArray, timeoutMs: Long) {
        d.stoppedRegs = currentRegs
        d.lock.withLock {
            d.stopped = true
            try {
                d.events.outputStream.apply { write(pkt); flush() }
            } catch (e: IOException) {
                // The interrupt connection is gone; the game stays paused until CONTINUE / DETACH (as on the PS4).
            }
        }
        d.resume.await(timeoutMs)
    }

    /**
     * Test hook: the game thread is about to execute the instruction at [rip]. An enabled execution breakpoint
     * (watchpoint slot with breaktype 0) at that address is remembered; the stop is reported by [gameStepDone] after the
     * instruction ran, with the registers from before it — what ps4debug-NG's interrupt handler does (debug.c: clear
     * DR7 for the slot, PT_STEP, wait, restore DR7, send the packet read earlier).
     */
    fun gameStep(pid: Int, rip: Long, registers: Map<String, Long>, threadName: String = "GameMain") {
        val d = debug?.takeIf { it.pid == pid } ?: return
        val slot = d.watch.indices.firstOrNull { i -> d.watch[i]?.let { it.breakType == 0 && it.address == rip } == true } ?: return
        d.pendingExecPacket = packet(d, threadName, regBlock(registers, rip), 1L shl slot)
    }

    /**
     * Test hook: the game thread finished an instruction and is now at [rip]. Reports the pending execution-breakpoint
     * stop, or the single-step stop when CMD_DEBUG_STEP(_THREAD) was requested (DR6.BS). A step that lands on an
     * enabled execution breakpoint is stepped over once more before it is reported (same interrupt-handler path).
     */
    fun gameStepDone(pid: Int, rip: Long, registers: Map<String, Long>, threadName: String = "GameMain", timeoutMs: Long = stopTimeoutMs) {
        val d = debug?.takeIf { it.pid == pid } ?: return
        val now = regBlock(registers, rip)
        d.pendingExecPacket?.let { pkt ->
            d.pendingExecPacket = null
            d.stepping = false
            report(d, pkt, now, timeoutMs)
            return
        }
        if (!d.stepping) return
        d.stepping = false
        val onExec = d.watch.indices.firstOrNull { i -> d.watch[i]?.let { it.breakType == 0 && it.address == rip } == true }
        if (onExec != null) { d.pendingExecPacket = packet(d, threadName, now, (1L shl 14) or (1L shl onExec)); return }
        report(d, packet(d, threadName, now, 1L shl 14), now, timeoutMs)
    }

    private inner class NgScan {
        fun auth(body: ByteBuffer, inp: DataInputStream, out: OutputStream): Boolean {
            if (body.capacity() < 8 || body.int != AUTH_MAGIC) { status(out, CMD_DATA_NULL); return false }
            val flags = body.int
            lastAuthFlags = flags
            authAttempts.incrementAndGet()
            status(out, CMD_SUCCESS)
            val challenge = ByteArray(64).also { Random.nextBytes(it) }
            out.write(le(2).putShort(64).array()); out.write(challenge); out.flush()
            val response = ByteArray(64).also { inp.readFully(it) }
            if (faults.rejectAuth || !response.contentEquals(xorKeystream(challenge))) { status(out, CMD_DATA_NULL); return false }
            authBits = authBits or (flags and 3)
            status(out, CMD_SUCCESS)
            return true
        }

        private fun authed(out: OutputStream): Boolean {
            if (authBits and 2 == 0) { status(out, CMD_DATA_NULL); return false }
            return true
        }

        private fun sizeOf(vt: Int) = when (vt) { 0, 1 -> 1; 2, 3 -> 2; 4, 5, 8 -> 4; 6, 7, 9 -> 8; else -> 0 }
        private fun needsValue(ct: Int) = ((1 shl ct) and 0x114F) != 0 || ct == 4
        private fun needsPrevious(ct: Int) = ct in 5..10

        /**
         * Compare for the types the app sends: 0, 5, 7, 9, 10 on integers (signed or unsigned by type), and on Float /
         * Double (vt 8/9) 4 = between, inclusive with low ‖ high in [ref] (proc.c proc_scan_compareValues), 5/7/9/10
         * as C float compares (scan_compare_simd.c scan_point_compare: NaN is never bigger, smaller or equal).
         * Integers also take 4 (inclusive between).
         */
        fun compare(ct: Int, vt: Int, len: Int, mem: ByteArray, mo: Int, ref: ByteArray?, ro: Int): Boolean {
            fun raw(b: ByteArray, o: Int): Long { var r = 0L; for (i in len - 1 downTo 0) r = (r shl 8) or (b[o + i].toLong() and 0xFF); return r }
            fun signed(v: Long): Long = when (len) { 1 -> v.toByte().toLong(); 2 -> v.toShort().toLong(); 4 -> v.toInt().toLong(); else -> v }
            if (vt == 8 || vt == 9) {
                fun f(b: ByteArray, o: Int): Double = if (vt == 8) Float.fromBits(raw(b, o).toInt()).toDouble() else Double.fromBits(raw(b, o))
                val m = f(mem, mo)
                val r = ref?.let { f(it, ro) } ?: 0.0
                return when (ct) {
                    0 -> m == r
                    2 -> m > r
                    3 -> m < r
                    4 -> { val hi = f(ref!!, ro + len); if (hi > r) m >= r && m <= hi else m <= r && m >= hi }
                    5 -> m > r
                    7 -> m < r
                    9 -> m != r
                    10 -> m == r
                    else -> false
                }
            }
            val isSigned = vt % 2 == 1
            val m = raw(mem, mo)
            val r = ref?.let { raw(it, ro) } ?: 0L
            fun cmp(a: Long, b: Long) = if (isSigned) signed(a).compareTo(signed(b)) else compareUnsigned(a, b)
            val c = cmp(m, r)
            return when (ct) {
                0 -> m == r
                2 -> c > 0
                3 -> c < 0
                4 -> { val hi = raw(ref!!, ro + len); if (cmp(hi, r) > 0) c >= 0 && cmp(m, hi) <= 0 else c <= 0 && cmp(m, hi) >= 0 }
                5 -> c > 0
                7 -> c < 0
                9 -> m != r
                10 -> m == r
                else -> false
            }
        }

        /** Increased / decreased by (6 / 8) on integers: memory == previous ± value at the type width (scan_point_compare). */
        private fun deltaMatches(ct: Int, len: Int, mem: ByteArray, prev: ByteArray, po: Int, delta: ByteArray): Boolean {
            fun raw(b: ByteArray, o: Int): Long { var r = 0L; for (i in len - 1 downTo 0) r = (r shl 8) or (b[o + i].toLong() and 0xFF); return r }
            val mask = if (len == 8) -1L else (1L shl (len * 8)) - 1
            val want = if (ct == 6) raw(prev, po) + raw(delta, 0) else raw(prev, po) - raw(delta, 0)
            return raw(mem, 0) == (want and mask)
        }

        private fun readMem(pid: Int, addr: Long, len: Int): ByteArray {
            val b = ByteArray(len)
            val p = process(pid) ?: return b
            lock.withLock { copyOut(p, addr, b) }
            return b
        }

        private fun delayFor(bytes: Long) {
            serverScannedBytes.addAndGet(bytes)
            val d = faults.scanDelayMsPerMiB
            if (d > 0) sleep(maxOf(1L, d * bytes / (1 shl 20)))
        }

        /** CMD_PROC_SCAN_START (proc.c proc_scan_start_handle). */
        fun iterativeStart(body: ByteBuffer, inp: DataInputStream, out: OutputStream): Boolean {
            serverScanCommands.incrementAndGet()
            if (!authed(out)) return false
            if (body.capacity() < 23) { status(out, CMD_DATA_NULL); return false }
            val pid = body.int; val address = body.long; val length = body.int.toLong() and 0xFFFFFFFFL
            val vt = body.get().toInt(); val ct = body.get().toInt(); val align = body.get().toInt() and 0xFF; val lenData = body.int
            val vl = sizeOf(vt)
            if (vl == 0) { status(out, CMD_DATA_NULL); return false }
            status(out, CMD_SUCCESS); out.flush()
            val pattern = if (needsValue(ct) && lenData > 0) ByteArray(lenData).also { inp.readFully(it) } else null
            status(out, CMD_SUCCESS)
            val step = if (align == 0) vl else align
            val batch = ByteArrayOutputStream()
            fun flush() {
                if (batch.size() == 0) return
                out.write(le(8).putLong(batch.size().toLong()).array()); batch.writeTo(out); batch.reset()
            }
            var pos = 0L
            while (pos < length) {
                val n = minOf(0x8000L, length - pos).toInt()
                val buf = readMem(pid, address + pos, n + vl)
                delayFor(n.toLong())
                var j = 0
                while (j < n && pos + j + vl <= length) {
                    if (compare(ct, vt, vl, buf, j, pattern, 0)) {
                        if (batch.size() > 0xFFE8 - vl) flush()
                        batch.write(le(4).putInt((pos + j).toInt()).array()); batch.write(buf, j, vl)
                    }
                    j += step
                }
                pos += j.toLong().coerceAtLeast(n.toLong())
            }
            flush()
            out.write(le(8).putLong(-1L).array())
            status(out, CMD_SUCCESS)
            return true
        }

        /** CMD_PROC_SCAN_COUNT client-driven stream (proc.c proc_scan_count_handle). */
        fun iterativeCount(body: ByteBuffer, inp: DataInputStream, out: OutputStream): Boolean {
            serverScanCommands.incrementAndGet()
            if (!authed(out)) return false
            if (body.capacity() < 18) { status(out, CMD_DATA_NULL); return false }
            val pid = body.int; val base = body.long; val vt = body.get().toInt(); val ct = body.get().toInt(); val lenData = body.int
            val vl = sizeOf(vt)
            if (vl == 0) { status(out, CMD_DATA_NULL); return false }
            status(out, CMD_SUCCESS); out.flush()
            val pattern = if (needsValue(ct) && lenData > 0) ByteArray(lenData).also { inp.readFully(it) } else null
            val entry = if (needsPrevious(ct)) 4 + vl else 4
            while (true) {
                out.flush()
                val chunkLen = inp.readInt().reverseBytes()
                if (chunkLen == -1) break
                if (chunkLen == 0) { out.write(le(8).putLong(-1L).array()); continue }
                if (chunkLen < 0 || chunkLen > 0x20000) break
                val chunk = ByteArray(chunkLen).also { inp.readFully(it) }
                val cb = ByteBuffer.wrap(chunk)
                val batch = ByteArrayOutputStream()
                var off = 0
                while (off + entry <= chunkLen) {
                    val o = cb.getInt(off)
                    val addr = base + (o.toLong() and 0xFFFFFFFFL)
                    val cur = readMem(pid, addr, vl)
                    delayFor(vl.toLong())
                    val ok = if (needsPrevious(ct)) compare(ct, vt, vl, cur, 0, chunk, off + 4) else compare(ct, vt, vl, cur, 0, pattern, 0)
                    if (ok) { batch.write(chunk, off, 4); batch.write(cur) }
                    off += entry
                }
                if (batch.size() > 0) { out.write(le(8).putLong(batch.size().toLong()).array()); batch.writeTo(out) }
                out.write(le(8).putLong(-1L).array())
            }
            status(out, CMD_SUCCESS)
            return true
        }

        /** Turbo START, server-resident + segments path (scan_turbo.c proc_turboscan_start_handle). */
        fun turboStart(body: ByteBuffer, inp: DataInputStream, out: OutputStream, conn: Conn): Boolean {
            serverScanCommands.incrementAndGet()
            if (!authed(out)) return false
            if (body.capacity() < 27) { status(out, CMD_DATA_NULL); return false }
            val pid = body.int; body.long; body.int
            val vt = body.get().toInt(); val ct = body.get().toInt(); val align = body.get().toInt() and 0xFF
            val lenData = body.int; val flags = body.int
            if (turboCancelPid == pid) turboCancelPid = 0
            if (ct > 12 || (lenData == 0 && flags and TS_SNAPSHOT == 0)) { status(out, CMD_DATA_NULL); return false }
            val vl = sizeOf(vt)
            status(out, CMD_SUCCESS); out.flush()
            val pattern = if (needsValue(ct) && lenData > 0) ByteArray(lenData).also { inp.readFully(it) } else null
            status(out, CMD_SUCCESS); out.flush()
            if (flags and TS_SNAPSHOT != 0) return turboSnapshot(pid, vt, vl, align, flags, inp, out, conn)
            val resident = flags and TS_SERVER_RESIDENT != 0
            val segmented = flags and TS_SNAPSHOT_SEGMENTS != 0
            val segs = ArrayList<Pair<Long, Long>>()
            if (resident && segmented) {
                val n = inp.readInt().reverseBytes()
                repeat(n) {
                    val b = ByteArray(12).also { inp.readFully(it) }
                    val bb = ByteBuffer.wrap(b)
                    segs += bb.long to (bb.int.toLong() and 0xFFFFFFFFL)
                }
            }
            if (!resident || !segmented) {
                // Non-resident streaming is not emulated: empty result stream.
                out.write(le(8).putLong(-1L).array()); status(out, CMD_SUCCESS); return true
            }
            val step = if (align == 0) vl else align
            val cap = faults.turboResidentCapBytes
            val addrs = ArrayList<Long>()
            val vals = ByteArrayOutputStream()
            var overflow = false
            loop@ for ((start, len) in segs) {
                var pos = 0L
                while (pos < len) {
                    if (turboCancelPid == pid) break@loop
                    val n = minOf(0x100000L, len - pos).toInt()
                    val buf = readMem(pid, start + pos, n + vl)
                    delayFor(n.toLong())
                    var j = 0
                    while (j < n && pos + j + vl <= len) {
                        if (compare(ct, vt, vl, buf, j, pattern, 0)) {
                            if ((addrs.size + 1L) * (8 + vl) > cap) { overflow = true; break@loop }
                            addrs += start + pos + j; vals.write(buf, j, vl)
                        }
                        j += step
                    }
                    pos += n
                }
            }
            if (overflow) {
                conn.turboAddrs = null; conn.turboVals = null; conn.turboCount = 0
                out.write(le(12).putInt(0).putLong(0).array())
                out.write(le(8).putLong(-1L).array())
                status(out, CMD_SUCCESS)
                return true
            }
            conn.turboPid = pid; conn.turboType = vt; conn.turboLen = vl; conn.turboSnapshot = false
            conn.turboAddrs = addrs.toLongArray(); conn.turboVals = vals.toByteArray(); conn.turboCount = addrs.size
            out.write(le(12).putInt(1).putLong(addrs.size.toLong()).array())
            status(out, CMD_SUCCESS)
            return true
        }

        /**
         * Turbo START with TS_SNAPSHOT (scan_turbo.c fs_snapshot_create): every slot of the segments, zeros only with
         * TS_SNAPSHOT_INCLUDE_ZEROS; plan, progress (bytes done) per segment, sentinel, summary, CMD_SUCCESS.
         */
        private fun turboSnapshot(pid: Int, vt: Int, vl: Int, align: Int, flags: Int, inp: DataInputStream, out: OutputStream, conn: Conn): Boolean {
            val segs = ArrayList<Pair<Long, Long>>()
            if (flags and TS_SNAPSHOT_SEGMENTS != 0) {
                val n = inp.readInt().reverseBytes()
                repeat(n) {
                    val b = ByteArray(12).also { inp.readFully(it) }
                    val bb = ByteBuffer.wrap(b)
                    segs += bb.long to (bb.int.toLong() and 0xFFFFFFFFL)
                }
            }
            val step = if (align == 0) vl else align
            val slots = segs.sumOf { (_, len) -> if (len >= vl) (len - vl) / step + 1 else 0L }
            out.write(le(16).putLong(slots).putLong(segs.sumOf { it.second }).array())
            val zeros = flags and TS_SNAPSHOT_INCLUDE_ZEROS != 0
            val addrs = ArrayList<Long>()
            val vals = ByteArrayOutputStream()
            var done = 0L
            var cancelled = false
            for ((start, len) in segs) {
                if (turboCancelPid == pid) { cancelled = true; break }
                val buf = readMem(pid, start, len.toInt())
                delayFor(len)
                var j = 0
                while (j + vl <= len) {
                    if (zeros || (0 until vl).any { buf[j + it] != 0.toByte() }) { addrs += start + j; vals.write(buf, j, vl) }
                    j += step
                }
                done += len
                out.write(le(8).putLong(done).array())
            }
            out.write(le(8).putLong(-1L).array())
            if (cancelled) {
                conn.turboAddrs = null; conn.turboVals = null; conn.turboCount = 0
                out.write(le(12).putInt(0).putLong(0).array())
            } else {
                conn.turboPid = pid; conn.turboType = vt; conn.turboLen = vl; conn.turboSnapshot = true
                conn.turboAddrs = addrs.toLongArray(); conn.turboVals = vals.toByteArray(); conn.turboCount = addrs.size
                out.write(le(12).putInt(1).putLong(addrs.size.toLong()).array())
            }
            status(out, CMD_SUCCESS)
            return true
        }

        /** Turbo COUNT on the resident set (scan_turbo.c proc_turboscan_count_handle, resident branch). */
        fun turboCount(body: ByteBuffer, inp: DataInputStream, out: OutputStream, conn: Conn): Boolean {
            serverScanCommands.incrementAndGet()
            if (!authed(out)) return false
            if (body.capacity() < 22) { status(out, CMD_DATA_NULL); return false }
            val pid = body.int; body.long; val vt = body.get().toInt(); val ct = body.get().toInt(); val lenData = body.int; val flags = body.int
            if (ct > 12) { status(out, CMD_DATA_NULL); return false }
            if (turboCancelPid == pid) turboCancelPid = 0
            val vl = sizeOf(vt)
            status(out, CMD_SUCCESS); out.flush()
            val needsVal = intArrayOf(1, 1, 1, 1, 1, 0, 1, 0, 1, 0, 0, 0, 1)[ct] == 1
            val pattern = if (needsVal && lenData > 0) ByteArray(lenData).also { inp.readFully(it) } else null
            if (flags and TS_SERVER_RESIDENT == 0) { status(out, CMD_SUCCESS); return true }
            val addrs = conn.turboAddrs
            val vals = conn.turboVals
            var newCount = 0
            if (addrs != null && vals != null && conn.turboLen == vl) {
                val nv = ByteArray(vals.size)
                for (i in 0 until conn.turboCount) {
                    if (turboCancelPid == conn.turboPid) break
                    val cur = readMem(conn.turboPid, addrs[i], vl)
                    delayFor(vl.toLong())
                    val ok = when {
                        ct == 6 || ct == 8 -> deltaMatches(ct, vl, cur, vals, i * vl, pattern!!)
                        needsPrevious(ct) -> compare(ct, vt, vl, cur, 0, vals, i * vl)
                        else -> compare(ct, vt, vl, cur, 0, pattern, 0)
                    }
                    if (ok) { addrs[newCount] = addrs[i]; arraycopy(cur, 0, nv, newCount * vl, vl); newCount++ }
                }
                conn.turboVals = nv
                conn.turboCount = newCount
            }
            if (conn.turboSnapshot) out.write(le(8).putLong(conn.turboCount.toLong()).array()) // a progress frame (slot index)
            out.write(le(8).putLong(-1L).array())
            out.write(le(8).putLong(newCount.toLong()).array())
            status(out, CMD_SUCCESS)
            return true
        }

        fun turboGet(body: ByteBuffer, out: OutputStream, conn: Conn): Boolean {
            if (!authed(out)) return false
            if (body.capacity() < 12) { status(out, CMD_DATA_NULL); return false }
            val start = body.int.toLong() and 0xFFFFFFFFL; val want = body.int.toLong() and 0xFFFFFFFFL
            val addrs = conn.turboAddrs; val vals = conn.turboVals
            status(out, CMD_SUCCESS)
            if (addrs == null || vals == null) { out.write(le(4).putInt(0).array()); status(out, CMD_SUCCESS); return true }
            val total = conn.turboCount.toLong()
            val s0 = minOf(start, total)
            val e = minOf(total, s0 + want)
            val vl = conn.turboLen
            out.write(le(4).putInt((e - s0).toInt()).array())
            for (i in s0.toInt() until e.toInt()) {
                out.write(le(8).putLong(addrs[i]).array())
                out.write(vals, i * vl, vl); out.write(vals, i * vl, vl) // current, previous (= current)
            }
            status(out, CMD_SUCCESS)
            return true
        }
    }

    /** Optional bandwidth limit to approximate a Wi-Fi link in benchmarks. */
    private inner class ThrottledOutput(private val target: OutputStream) : OutputStream() {
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            val bps = faults.linkBytesPerSecond
            if (bps <= 0) { target.write(buffer, offset, length); return }
            // Pace in 8 KiB pieces *before* sending so the receiver observes the link speed. Each piece has its own due
            // time, so a sleep that takes too long (macOS stretches short ones) does not add up.
            val start = nanoTime()
            var o = offset
            var left = length
            while (left > 0) {
                val n = minOf(8192, left)
                sleepNanos(start + (o - offset + n) * 1_000_000_000L / bps - nanoTime())
                target.write(buffer, o, n); target.flush()
                o += n; left -= n
            }
        }
        override fun flush() = target.flush()
        override fun close() = target.close()
    }

    /** Copies mapped bytes; unmapped bytes stay zero (real ps4debug behaviour). */
    private fun copyOut(p: Process, addr: Long, dst: ByteArray) {
        for (r in p.regions) {
            val s = maxOf(addr, r.start); val e = minOf(addr + dst.size, r.end)
            if (s < e) arraycopy(r.data, (s - r.start).toInt(), dst, (s - addr).toInt(), (e - s).toInt())
        }
    }

    /** Writes only if the whole range is mapped (mirrors ps4debug-NG's full-transfer check). */
    private fun copyIn(p: Process, addr: Long, src: ByteArray): Boolean {
        var covered = 0L
        for (r in p.regions) {
            val s = maxOf(addr, r.start); val e = minOf(addr + src.size, r.end)
            if (s < e) covered += e - s
        }
        if (covered < src.size) return false
        for (r in p.regions) {
            val s = maxOf(addr, r.start); val e = minOf(addr + src.size, r.end)
            if (s < e) arraycopy(src, (s - addr).toInt(), r.data, (s - r.start).toInt(), (e - s).toInt())
        }
        return true
    }

    private fun status(out: OutputStream, s: Int) = out.write(le(4).putInt(s).array())

    companion object {
        const val MAGIC = 0xFFAABBCC.toInt()
        const val CMD_VERSION = 0xBD000001.toInt()
        const val CMD_FW_VERSION = 0xBD000500.toInt()
        const val CMD_PROC_LIST = 0xBDAA0001.toInt()
        const val CMD_PROC_READ = 0xBDAA0002.toInt()
        const val CMD_PROC_WRITE = 0xBDAA0003.toInt()
        const val CMD_PROC_MAPS = 0xBDAA0004.toInt()
        const val CMD_PROC_INFO = 0xBDAA000A.toInt()
        const val CMD_CONSOLE_END = 0xBDDD0002.toInt()
        const val CMD_CONSOLE_FOREGROUND_APP = 0xBDDD0006.toInt()
        const val CMD_PROC_WRITE_MULTI = 0xBDAACC04.toInt()
        const val CMD_PROC_SCAN_AOB_MULTI = 0xBDAA0502.toInt()
        const val CMD_CONSOLE_NOTIFY = 0xBDDD0004.toInt()
        const val CMD_BRANDING = 0xBD000501.toInt()
        const val CMD_PROC_AUTH = 0xBDAACCFF.toInt()
        const val CMD_SCAN_START = 0xBDAACC01.toInt()
        const val CMD_SCAN_COUNT = 0xBDAACC02.toInt()
        const val TURBO_CAPS = 0xBDAACC10.toInt()
        const val TURBO_START = 0xBDAACC11.toInt()
        const val TURBO_COUNT = 0xBDAACC12.toInt()
        const val TURBO_GET = 0xBDAACC13.toInt()
        const val TURBO_END = 0xBDAACC14.toInt()
        const val TURBO_CANCEL = 0xBDAACC17.toInt()
        const val AUTH_MAGIC = 0xBB40E64D.toInt()
        const val CMD_DEBUG_STEP = 0xBDBB0012.toInt()
        const val CMD_DEBUG_STEP_THREAD = 0xBDBB0013.toInt()
        const val CMD_PROC_ALLOC = 0xBDAA000B.toInt()
        const val CMD_PROC_FREE = 0xBDAA000C.toInt()
        const val CMD_PROC_ALLOC_HINTED = 0xBDAA000E.toInt()
        const val CMD_PROC_FIND_XREFS_TO = 0xBDAA0022.toInt()
        const val CMD_PROC_ASSEMBLE = 0xBDAA0024.toInt()
        const val CMD_DEBUG_ATTACH = 0xBDBB0001.toInt()
        const val CMD_DEBUG_DETACH = 0xBDBB0002.toInt()
        const val CMD_DEBUG_SET_WATCHPOINT = 0xBDBB0004.toInt()
        const val CMD_DEBUG_GETREGS = 0xBDBB0008.toInt()
        const val CMD_DEBUG_CONTINUE = 0xBDBB0010.toInt()
        const val CMD_DEBUG_PROCESS_STOP = 0xBDBB0500.toInt()
        const val CMD_ALREADY_DEBUG = 0xF0000004.toInt()
        const val CMD_INVALID_INDEX = 0xF0000005.toInt()
        const val TS_SERVER_RESIDENT = 0x2
        const val TS_SNAPSHOT_SEGMENTS = 0x10
        const val TS_SNAPSHOT = 0x4
        const val TS_SNAPSHOT_INCLUDE_ZEROS = 0x8

        /** lfsr113 keystream XOR as in ps4debug-NG proc.c (independent copy for the mock). */
        fun xorKeystream(input: ByteArray): ByteArray {
            var z1 = 200; var z2 = 300; var z3 = 400; var z4 = 500
            return ByteArray(input.size) { i ->
                z1 = ((z1 shl 18) and -0x80000) xor ((z1 xor (z1 shl 6)) ushr 13)
                z2 = ((z2 shl 2) and -0x20) xor ((z2 xor (z2 shl 2)) ushr 27)
                z3 = ((z3 shl 7) and -0x800) xor ((z3 xor (z3 shl 13)) ushr 21)
                z4 = ((z4 shl 13) and -0x100000) xor ((z4 xor (z4 shl 3)) ushr 12)
                (input[i].toInt() xor z1 xor z2 xor z3 xor z4).toByte()
            }
        }
        const val CMD_SUCCESS = 0x80000000.toInt()
        const val CMD_ERROR = 0xF0000001.toInt()
        const val CMD_DATA_NULL = 0xF0000003.toInt()

        const val PROT_R = 1
        const val PROT_W = 2
        const val PROT_X = 4

        private fun le(n: Int) = ByteBuffer.allocate(n)

        private fun fixed(s: String, n: Int): ByteArray {
            val b = ByteArray(n)
            val src = s.asciiBytes()
            arraycopy(src, 0, b, 0, minOf(src.size, n - 1))
            return b
        }
    }
}

/** Counting gate: [await] passes once per [open]. */
private class Gate {
    private val permits = AtomicInteger()
    fun open(times: Int = 1) { permits.addAndGet(times) }
    fun await(timeoutMs: Long): Boolean {
        val until = currentTimeMillis() + timeoutMs
        while (true) {
            if (permits.decrementAndGet() >= 0) return true
            permits.incrementAndGet()
            if (currentTimeMillis() >= until) return false
            sleep(1)
        }
    }
}
