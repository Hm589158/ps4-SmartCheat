package com.ps4smartcheat.app.data

import com.ps4smartcheat.app.platform.Phone
import com.ps4smartcheat.platform.ConcurrentMap
import com.ps4smartcheat.platform.createTempFile
import com.ps4smartcheat.platform.delete
import com.ps4smartcheat.platform.exists
import com.ps4smartcheat.platform.inputStream
import com.ps4smartcheat.platform.listFiles
import com.ps4smartcheat.platform.outputStream
import com.ps4smartcheat.platform.renameTo
import com.ps4smartcheat.platform.simpleName
import com.ps4smartcheat.platform.use
import com.ps4smartcheat.core.util.sibling
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import com.ps4smartcheat.platform.ioDispatcher
import com.ps4smartcheat.platform.hexOf
import com.ps4smartcheat.core.backend.ConnectionMonitor
import com.ps4smartcheat.core.backend.ConnectionState
import com.ps4smartcheat.core.logging.EventCategory
import com.ps4smartcheat.core.logging.EventLevel
import com.ps4smartcheat.core.process.GameDetector
import com.ps4smartcheat.core.process.ProcessDetails
import com.ps4smartcheat.core.process.ProcessEvent
import com.ps4smartcheat.core.process.ProcessKind
import com.ps4smartcheat.core.process.ProcessWatcher
import com.ps4smartcheat.core.process.listProcessDetails
import com.ps4smartcheat.core.backend.BackendException
import com.ps4smartcheat.core.backend.DebugBackend
import com.ps4smartcheat.core.cheat.CheatRepository
import com.ps4smartcheat.core.cheat.CheatEntry
import com.ps4smartcheat.core.cheat.ModuleResolver
import com.ps4smartcheat.core.scan.ValueCodec
import com.ps4smartcheat.core.util.Hex
import com.ps4smartcheat.core.scan.ValueType
import com.ps4smartcheat.core.util.Address
import com.ps4smartcheat.core.watch.WatchEntry
import com.ps4smartcheat.core.watch.WatchKeys
import com.ps4smartcheat.core.pointer.PointerChain
import com.ps4smartcheat.core.watch.WatchRepository
import com.ps4smartcheat.core.edit.MemoryEditor
import com.ps4smartcheat.core.live.FreezeManager
import com.ps4smartcheat.core.model.ForegroundApp
import com.ps4smartcheat.core.scan.MemorySection
import com.ps4smartcheat.core.scan.MemorySections
import com.ps4smartcheat.core.scan.ScanRanges
import com.ps4smartcheat.core.model.MemoryRegion
import com.ps4smartcheat.core.model.ProcessEntry
import com.ps4smartcheat.core.model.ProcessInfo
import com.ps4smartcheat.core.protocol.Ps4DebugClient
import com.ps4smartcheat.core.scan.FileSnapshotStorage
import com.ps4smartcheat.core.scan.InMemorySnapshotStorage
import com.ps4smartcheat.core.scan.ScanController
import com.ps4smartcheat.core.scan.SavedScanSession
import com.ps4smartcheat.core.process.ProcessIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okio.Path

/** Process the user picked on the Processes screen. */
data class SelectedProcess(
    val entry: ProcessEntry,
    val info: ProcessInfo?,
    val regions: List<MemoryRegion>,
    val kind: ProcessKind = ProcessKind.OTHER,
    /** Set when the process is gone; its scan session and journal were discarded. */
    val exitedReason: String? = null,
    /** Game version from the title's param.sfo as the PS4 reports it (ps4debug-NG foreground app); null if unknown. */
    val appVersion: String? = null,
) {
    val exited: Boolean get() = exitedReason != null
    val pid: Int get() = entry.pid
    val name: String get() = entry.name
    val titleId: String? get() = info?.titleId?.ifBlank { null }
}

/** Manual dependency container, created once per process by the Android or iOS application. */
class AppContainer(val phone: Phone) {
    /**
     * Safety net for every coroutine of the app (view models and background work): an error nobody expected is logged
     * and shown as a message instead of closing the app. Errors a screen expects are still handled there first.
     */
    val guard = kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
        log.error("Unexpected error: ${e.message ?: e.simpleName}" + if (e.message != null) " (${e.simpleName})" else "")
    }
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + guard)
    /** Local crash reports; first, so that even a failure while starting leaves a report for the next start. */
    val crashes = CrashReports(phone.filesDir, phone.version).also { it.install() }
    /** Options of the last successful connection, for reconnecting when the app returns to the foreground. */
    @Volatile private var lastOptions: com.ps4smartcheat.core.backend.ConnectOptions? = null
    @Volatile private var userDisconnected = false
    val log = AppLog()
    val settings = SettingsStore(phone.preferences("settings"))

    // ------------------------------------------------------------ tabs (central window management)

    private val tabStore = com.ps4smartcheat.app.ui.tabs.TabStore(phone.preferences("tabs"))
    /** One view-model store per tab: a tab keeps its work while other tabs are used. */
    val tabStores = com.ps4smartcheat.app.ui.tabs.TabViewModelStores()
    /** Open tool tabs; every tool shares this container (one PS4 connection, one selected process). */
    val tabs: com.ps4smartcheat.core.tabs.TabManager = tabStore.load().let { (list, active) ->
        com.ps4smartcheat.core.tabs.TabManager(
            initial = list, initialActive = active,
            onChange = { l, a -> tabStore.save(l, a) },
            onClosed = { id -> tabStores.clear(id) },
        )
    }
    private val client = Ps4DebugClient(events = log)
    val backend: DebugBackend = client

    private val cacheDir: Path = phone.cacheDir
    val scanner = ScanController(
        backend = backend,
        scope = appScope,
        storageFactory = { size: Long ->
            if (size <= IN_MEMORY_SNAPSHOT_LIMIT) InMemorySnapshotStorage(size)
            else FileSnapshotStorage(createTempFile("snapshot-", ".bin", cacheDir))
        },
    )
    val editor = MemoryEditor(backend, { settings.value.editPolicy() })
    val freezer = FreezeManager(backend, appScope, { settings.value.editPolicy() })
    val cheats = CheatRepository(phone.filesDir / "cheats.json")
    /** Per-game saved address lists. Only read automatically; never written to the console by themselves. */
    val addresses = WatchRepository(phone.filesDir / "addresses.json")

    private val _selected = MutableStateFlow<SelectedProcess?>(null)
    val selectedProcess: StateFlow<SelectedProcess?> = _selected.asStateFlow()

    val monitor = ConnectionMonitor(backend, appScope)
    val watcher = ProcessWatcher(backend, appScope, events = log)

    init {
        // Remove stale snapshot files from a previous run.
        cacheDir.listFiles().filter { it.name.startsWith("snapshot-") }.forEach { it.delete() }
        appScope.launch {
            cheats.load()
            cheats.loadError?.let { log.error(it) }
        }
        appScope.launch {
            addresses.load()
            addresses.loadError?.let { log.error(it) }
        }
        appScope.launch {
            var last: ConnectionState = ConnectionState.Disconnected
            backend.state.collect { st ->
                if (st != last) {
                    when (st) {
                        is ConnectionState.Connected -> {
                            monitor.start()
                            lastOptions = settings.value.connectOptions()
                            userDisconnected = false
                            phone.onConnected("${st.info.host}:${st.info.port}")
                            // First connect (not a reconnect): pick the running game automatically.
                            if (last !is ConnectionState.Reconnecting && settings.value.autoSelectGame && _selected.value == null) {
                                appScope.launch { autoSelectGame() }
                            }
                        }
                        is ConnectionState.Failed -> {
                            log.error("Connection lost: ${st.message}", category = EventCategory.CONNECTION)
                            freezer.stopAll("connection lost")
                            monitor.stop()
                            phone.onDisconnected()
                        }
                        ConnectionState.Disconnected -> {
                            freezer.stopAll("disconnected")
                            monitor.stop()
                            phone.onDisconnected()
                        }
                        is ConnectionState.Reconnecting -> {
                            // Never keep re-applying writes across a reconnect.
                            freezer.stopAll("connection interrupted")
                        }
                        is ConnectionState.Connecting -> {}
                    }
                    last = st
                }
            }
        }
    }

    init {
        appScope.launch {
            watcher.processEvents.collect { ev ->
                when (ev) {
                    is ProcessEvent.Exited -> onProcessExited(ev.identity.pid, ev.identity.name)
                    is ProcessEvent.Restarted -> onProcessRestarted(ev.identity.pid, ev.replacement)
                }
            }
        }
        appScope.launch {
            scanner.lastStats.collect { st ->
                if (st != null) saveSession()
                if (st != null) autoSelectSections()
                if (st != null) log.event(
                    EventLevel.INFO, EventCategory.SCAN, "scan step finished",
                    "backend" to st.backend.name, "mode" to st.mode.name, "ms" to st.durationMs, "results" to st.results,
                    "serverTotal" to st.serverTotal, "netBytes" to st.traffic.total, "fallbacks" to st.fallbacks.joinToString(" | "),
                )
            }
        }
    }

    // ------------------------------------------------------------ saved scan session (resume after app restart)

    private val sessionFile = phone.filesDir / "scan-session.bin"
    private val _resumable = MutableStateFlow<SavedScanSession?>(null)
    /** A saved session for exactly the selected running process instance, offered for resuming. */
    val resumable: StateFlow<SavedScanSession?> = _resumable.asStateFlow()

    private fun identityOf(p: SelectedProcess) = ProcessIdentity(p.pid, p.name, p.titleId, p.info?.path?.ifBlank { null })

    /** Saves the selected process's session after a completed step (small sessions only; snapshots are skipped). */
    private fun saveSession() {
        val sel = _selected.value?.takeIf { !it.exited } ?: return
        val saved = scanner.exportSession(identityOf(sel)) ?: return
        appScope.launch(ioDispatcher) {
            try {
                val tmp = sessionFile.sibling(sessionFile.name + ".tmp")
                tmp.outputStream().use { SavedScanSession.write(it, saved) }
                if (!tmp.renameTo(sessionFile)) { sessionFile.delete(); tmp.renameTo(sessionFile) }
            } catch (e: okio.IOException) {
                log.warn("Could not save the scan session: ${e.message}", EventCategory.SCAN)
            }
        }
    }

    private fun checkResumable(p: SelectedProcess?) {
        _resumable.value = null
        if (p == null || p.exited || scanner.hasSession(p.pid) || !sessionFile.exists()) return
        appScope.launch(ioDispatcher) {
            val saved = try { sessionFile.inputStream().use { SavedScanSession.read(it) } } catch (e: okio.IOException) {
                log.warn("Saved scan session is unreadable and was discarded: ${e.message}", EventCategory.SCAN)
                sessionFile.delete(); null
            }
            if (saved != null && saved.identity == identityOf(p) && _selected.value?.pid == p.pid) _resumable.value = saved
        }
    }

    /** Restores the offered session (no console access). */
    fun resumeSession(): Boolean {
        val saved = _resumable.value ?: return false
        val sel = _selected.value ?: return false
        val ok = scanner.restoreSession(saved, identityOf(sel), settings.value.scanOptions(), settings.value.regionFilter())
        _resumable.value = null
        if (ok) log.notify("Resumed scan ${saved.step}: ${saved.results.count} result(s). Values are from when it was saved.", EventCategory.SCAN)
        return ok
    }

    fun discardSavedSession() {
        _resumable.value = null
        appScope.launch(ioDispatcher) { sessionFile.delete() }
    }

    fun select(process: SelectedProcess?) {
        _selected.value = process
        scanner.activate(process?.pid)
        checkResumable(process)
        watcher.watch(process?.takeIf { !it.exited }?.let { ProcessDetails(it.entry, it.info, it.kind, "").identity })
        process?.let { log.event(EventLevel.INFO, EventCategory.PROCESS, "process selected", "pid" to it.pid, "name" to it.name, "title" to it.titleId, "kind" to it.kind.name) }
    }

    /** Loads info + memory map and selects [details] (with the game version the PS4 reports for it, when it can). */
    suspend fun selectDetails(details: ProcessDetails, foreground: ForegroundApp? = null) {
        val regions = backend.getMemoryRegions(details.pid)
        val fg = foreground ?: foregroundApp()
        select(SelectedProcess(details.entry, details.info, regions, details.kind, appVersion = fg?.takeIf { it.pid == details.pid }?.appVersion))
    }

    /** "SmartCheat: [what]" as a PS4 notification, when enabled in Settings. Best effort, in the background. */
    fun notifyPs4(what: String) {
        if (!settings.value.ps4Notifications) return
        appScope.launch(com.ps4smartcheat.core.backend.BackgroundRequest) {
            try { backend.notify("SmartCheat: $what") } catch (e: BackendException) { log.warn("PS4 notification failed: ${e.message}") }
        }
    }

    /** The foreground game as ps4debug-NG reports it; null for other payloads or when the request fails. */
    private suspend fun foregroundApp(): ForegroundApp? = try {
        backend.foregroundApp()
    } catch (e: BackendException) {
        log.warn("Foreground game query failed: ${e.message}", EventCategory.PROCESS)
        null
    }

    /**
     * Selects the running game. ps4debug-NG names it directly (one request instead of the info of every process);
     * otherwise the process list decides, when exactly one game is found. Read-only: nothing is written.
     */
    suspend fun autoSelectGame(): ProcessDetails? = try {
        val fg = foregroundApp()
        val details = fg?.let { f -> GameDetector.classify(ProcessEntry(f.pid, f.name.ifBlank { "eboot.bin" }), backend.getProcessInfo(f.pid)) }
            ?: GameDetector.pickGame(backend.listProcessDetails())
        details?.also {
            selectDetails(it, fg)
            val ver = fg?.takeIf { f -> f.pid == it.pid }?.appVersion?.let { v -> " v$v" }.orEmpty()
            log.notify("Detected game ${it.titleId ?: it.name}$ver (pid ${it.pid}) — selected", EventCategory.PROCESS)
        }
    } catch (e: BackendException) {
        log.warn("Game detection failed: ${e.message}", EventCategory.PROCESS)
        null
    }

    private fun onProcessExited(pid: Int, name: String) {
        scanner.invalidate(pid, "$name (pid $pid) exited")
        freezer.frozen.value.filter { it.pid == pid }.forEach { freezer.unfreeze(it.id) }
        editor.forgetProcess(pid)
        _injections.value = _injections.value.filterNot { it.pid == pid } // its memory and code are gone
        libraryFlags.keys.filter { it.startsWith("$pid\u0000") }.forEach { libraryFlags.remove(it) }
        setScanRanges(pid, null) // its addresses mean nothing for the next instance
        _selected.value = _selected.value?.takeIf { it.pid == pid }?.copy(exitedReason = "$name (pid $pid) exited") ?: _selected.value
        log.notify("$name (pid $pid) exited — its scan session was closed", EventCategory.PROCESS)
    }

    private fun onProcessRestarted(oldPid: Int, replacement: ProcessDetails) {
        if (!settings.value.autoSelectGame) return
        appScope.launch {
            try {
                selectDetails(replacement)
                log.notify("${replacement.titleId ?: replacement.name} restarted as pid ${replacement.pid} (was $oldPid) — selected; start a new scan", EventCategory.PROCESS)
            } catch (e: BackendException) {
                log.warn("Could not select restarted process: ${e.message}", EventCategory.PROCESS)
            }
        }
    }

    /**
     * Adds [address] of the selected process to its game's address list (module-relative when it lies in a
     * module image, so it survives restarts). Returns a user-facing message.
     */
    suspend fun addToAddressList(address: Long, type: ValueType, label: String? = null): String {
        val sel = _selected.value ?: return "Select a process first"
        if (sel.exited) return "${sel.name} is no longer running"
        val module = ModuleResolver.refFor(address, sel.regions)
        val name = label?.trim()?.ifEmpty { null }
            ?: module?.let { "${it.name}+0x${hexOf(it.offset).uppercase()}" }
            ?: Address.format(address)
        val res = addresses.add(sel.titleId, sel.name, WatchEntry("", name, type, address, module, sel.pid))
        log.event(EventLevel.INFO, EventCategory.CHEAT, "address list add", "address" to Address.format(address), "type" to type.name, "duplicate" to res.alreadyPresent)
        return if (res.alreadyPresent) "Already in the address list as \"${res.entry.label}\""
        else "Added \"${res.entry.label}\" to the address list" + if (module == null) " (absolute address: valid for this session)" else ""
    }

    /**
     * Saves [address] of the selected process as a cheat. [profileId] null → a new profile named [newProfileName]
     * for [gameVersion]. The module-relative form is stored when the address lies in a module image.
     * Returns a user-facing message; throws [IllegalArgumentException] for invalid input.
     */
    suspend fun saveCheat(
        address: Long, type: ValueType, name: String, replacement: String?, original: ByteArray?,
        profileId: String?, newProfileName: String, gameVersion: String,
    ): String {
        val sel = _selected.value ?: throw IllegalArgumentException("Select a process first")
        require(name.isNotBlank()) { "Enter a cheat name" }
        val value = replacement?.trim()?.ifBlank { null }
        if (value != null) ValueCodec.parse(type, value) // throws ValueParseException (an IllegalArgumentException)
        val module = ModuleResolver.refFor(address, sel.regions)
        val entry = CheatEntry(
            id = cheats.newId(), name = name.trim(), type = type, address = address, module = module, replacementValue = value,
            originalBytes = original?.takeIf { it.size == type.size }?.let { Hex.encode(it) }, discoveredPid = sel.pid,
        )
        storeCheat(entry, profileId, newProfileName, gameVersion, sel)
        log.event(EventLevel.INFO, EventCategory.CHEAT, "cheat saved", "address" to Address.format(address), "module" to (module?.name ?: "absolute"))
        return "Saved \"${entry.name}\"" + if (module == null) " (absolute address — may not survive a game restart)" else " (${module.name} relative)"
    }

    /** Automatic reconnections since the app started (diagnostics). */
    val reconnectCount: Int get() = client.reconnectCount.get()

    fun gameKey(sel: SelectedProcess): String = WatchKeys.gameKey(sel.titleId, sel.name)

    /** Pointer scans run here (application scope) so they survive leaving the screen. */
    val pointerScan by lazy { PointerScanService(this, cacheDir / "pointer-map") }

    /** Adds a pointer-chain entry for the selected game. [resolved] is the address the chain leads to now. */
    suspend fun addPointerToAddressList(chain: PointerChain, type: ValueType, resolved: Long): String {
        val sel = _selected.value ?: return "Select a process first"
        val res = addresses.add(sel.titleId, sel.name, WatchEntry("", chain.describe(), type, resolved, null, sel.pid, pointer = chain))
        log.event(EventLevel.INFO, EventCategory.CHEAT, "address list add pointer", "chain" to chain.describe(), "type" to type.name, "duplicate" to res.alreadyPresent)
        return if (res.alreadyPresent) "Already in the address list as \"${res.entry.label}\"" else "Added pointer ${chain.describe()} to the address list"
    }

    // ------------------------------------------------------------ code tools, debugger, cross-session checks

    /** ps4debug-NG assembler and reference search (server-side). */
    val codeTools = com.ps4smartcheat.core.asm.CodeTools(client)
    /** Framed access for the debugger session (ps4debug-NG only). */
    val transport: com.ps4smartcheat.core.protocol.ServerScanTransport get() = client
    /** Pointer-chain candidates per game, ranked by how often they survived restarts. */
    val pointerCandidates = com.ps4smartcheat.core.pointer.PointerCandidateStore(phone.filesDir / "pointer-candidates")
    /** Results of finished "What writes / accesses" sessions, openable later without the debugger. */
    val watchResults = com.ps4smartcheat.core.debug.WatchResultStore(phone.filesDir / "watch-results.json")
    /**
     * Register values of the watchpoint hit last opened in the disassembler (live or saved); the Code screen shows
     * them next to the instructions. Session only.
     */
    val registerContext = MutableStateFlow<com.ps4smartcheat.core.debug.RegisterSnapshot?>(null)

    /**
     * Saves a code patch (ON/OFF) of the selected process. Patches are stored relative to the game executable so
     * they can be toggled after restarts and exported to GoldHEN; code outside a module image is refused.
     *
     * Success is only reported after the library file was written **and read back** with the patch in it; any
     * failure throws (IllegalArgumentException for input/target problems, IllegalStateException / IOException /
     * CheatFormatException for storage) and leaves the library unchanged.
     */
    suspend fun saveCodePatch(
        patch: com.ps4smartcheat.core.asm.CodePatch, name: String, group: String?,
        profileId: String?, newProfileName: String, gameVersion: String,
    ): String {
        val sel = _selected.value ?: throw IllegalArgumentException("Select a process first")
        require(name.isNotBlank()) { "Enter a cheat name" }
        // The map from selection time can be stale (modules load later): read it now when possible.
        val regions = try {
            backend.getMemoryRegions(sel.pid).also { updateRegions(it) }
        } catch (e: BackendException) {
            sel.regions
        }
        val module = ModuleResolver.refFor(patch.address, regions)
            ?: throw IllegalArgumentException(
                "${Address.format(patch.address)} is in " + (regions.firstOrNull { it.contains(patch.address) }?.name?.ifBlank { null }?.let { "\"$it\"" } ?: "unnamed memory") +
                    ", not in the game executable or a library, so it cannot be saved as a reusable patch.",
            )
        val entry = CheatEntry(
            id = cheats.newId(), name = name.trim(), type = ValueType.INT8, address = patch.address, module = module,
            originalBytes = Hex.encode(patch.off), discoveredPid = sel.pid, patchBytes = Hex.encode(patch.on),
            assembly = patch.source, group = group?.trim()?.ifEmpty { null }, signature = patch.signature,
        )
        val profile = storeCheat(entry, profileId, newProfileName, gameVersion, sel)
        log.event(EventLevel.INFO, EventCategory.CHEAT, "code patch saved", "profile" to profile.name, "offset" to "${module.name}+0x${hexOf(module.offset)}", "bytes" to patch.length)
        return "Saved code patch \"${entry.name}\" in \"${profile.name}\" (${module.name}+0x${hexOf(module.offset).uppercase()})"
    }

    /**
     * Stores [entry] in profile [profileId], or in a new profile (one atomic write), then verifies by reading the
     * library file back. Throws when anything fails; nothing is reported as saved that is not on disk.
     */
    private suspend fun storeCheat(entry: CheatEntry, profileId: String?, newProfileName: String, gameVersion: String, sel: SelectedProcess): com.ps4smartcheat.core.cheat.CheatProfile =
        storeCheats(listOf(entry), profileId, newProfileName, gameVersion, sel)

    /** [storeCheat] for several entries: all of them are written in one atomic write and verified, or none. */
    private suspend fun storeCheats(entries: List<CheatEntry>, profileId: String?, newProfileName: String, typedVersion: String, sel: SelectedProcess): com.ps4smartcheat.core.cheat.CheatProfile {
        // Store versions in GoldHEN form ("1.25" → "01.25"); anything else is kept as typed (checked at export).
        // Left empty: the version the PS4 reports for the running game (param.sfo via ps4debug-NG), if any.
        val gameVersion = normalizedVersion(typedVersion.ifBlank { sel.appVersion.orEmpty() })
        val profile = if (profileId != null) {
            cheats.profile(profileId) ?: throw IllegalArgumentException("The selected profile no longer exists — pick another one")
            cheats.upsertCheats(profileId, entries)
            cheats.profile(profileId)!!
        } else {
            cheats.createProfileWithCheats(newProfileName.ifBlank { sel.titleId ?: sel.name }, sel.titleId, gameVersion, sel.name, entries)
        }
        if (!cheats.verifyStored(profile.id, entries.map { it.id })) {
            log.event(EventLevel.ERROR, EventCategory.CHEAT, "cheat not found after saving", "profile" to profile.id, "cheats" to entries.size)
            throw IllegalStateException("The cheat library was written, but the entries could not be read back from storage.")
        }
        return profile
    }

    /** "1.25" → "01.25" when unambiguous, otherwise the trimmed input (see GoldHenExporter.normalizeVersion). */
    fun normalizedVersion(typed: String): String =
        (com.ps4smartcheat.core.cheat.GoldHenExporter.normalizeVersion(typed) as? com.ps4smartcheat.core.cheat.GoldHenExporter.VersionCheck.Ok)?.version ?: typed.trim()

    // ------------------------------------------------------------ code caves / injection

    /** ps4debug-NG memory allocation for caves (validated against the map; never automatic). */
    val caveAllocator = com.ps4smartcheat.core.asm.CaveAllocator(client, backend)
    /** Library / GoldHEN mod switches (checked, ordered, verified; one-shot flags per session). */
    val librarySwitch = com.ps4smartcheat.core.cheat.LibrarySwitch(backend, editor, caveAllocator)
    /** Ordered, verified writes of injections (cave first, jump last; reverse to remove). */
    val injectionWriter = com.ps4smartcheat.core.asm.InjectionWriter(backend, editor)

    /** An injection planned or written in this session. Session only: never persisted, never re-applied. */
    data class ActiveInjection(
        val id: String,
        val pid: Int,
        val processName: String,
        val name: String,
        val injection: com.ps4smartcheat.core.asm.CodeInjection,
        /** Memory allocated for its cave (null for a cave in the executable's padding); freed only on request. */
        val allocation: com.ps4smartcheat.core.asm.CaveAllocation?,
        val state: com.ps4smartcheat.core.asm.InjectionState?,
        /** This session's one-shot flag ([com.ps4smartcheat.core.asm.OneShotFlag]); freed after a verified OFF. */
        val flag: com.ps4smartcheat.core.asm.CaveAllocation? = null,
    )

    /**
     * One-shot flags of injections switched ON from the library in this game session, by [libraryFlagKey]. Freed after a
     * verified OFF; dropped (not freed: the memory went with the process) when the game exits.
     */
    val libraryFlags = ConcurrentMap<String, com.ps4smartcheat.core.asm.CaveAllocation>()

    fun libraryFlagKey(pid: Int, file: String, mod: String) = "$pid\u0000$file\u0000$mod"

    private val _injections = MutableStateFlow<List<ActiveInjection>>(emptyList())
    /** Injections of this session (newest last) so they can be checked, switched off and freed later. */
    val injections: StateFlow<List<ActiveInjection>> = _injections.asStateFlow()

    fun putInjection(a: ActiveInjection) {
        _injections.value = _injections.value.filterNot { it.id == a.id } + a
    }

    fun removeInjection(id: String) {
        _injections.value = _injections.value.filterNot { it.id == id }
    }

    /**
     * Saves an injection whose cave is in the game executable as one group (cave chunks, then the jump), verified
     * by reading the library back. Allocated caves are refused (their address changes every run).
     */
    suspend fun saveInjection(
        inj: com.ps4smartcheat.core.asm.CodeInjection, name: String, group: String?,
        profileId: String?, newProfileName: String, gameVersion: String,
    ): String {
        val sel = _selected.value ?: throw IllegalArgumentException("Select a process first")
        require(name.isNotBlank()) { "Enter a cheat name" }
        val regions = try {
            backend.getMemoryRegions(sel.pid).also { updateRegions(it) }
        } catch (e: BackendException) {
            sel.regions
        }
        val entries = com.ps4smartcheat.core.cheat.InjectionEntries.build(inj, name, group, regions) { cheats.newId() }
            .map { it.copy(discoveredPid = sel.pid) }
        // Saved again under the same name (edited code): the old parts are replaced in the same write, never kept
        // next to the new ones — two caves/jumps at the same addresses in one mod could never match memory.
        val old = profileId?.let { com.ps4smartcheat.core.cheat.InjectionEntries.previousParts(cheats.profile(it), name, group) }.orEmpty()
        val profile = if (profileId != null && old.isNotEmpty()) {
            cheats.replaceCheats(profileId, old.map { it.id }.toSet(), entries)
            if (!cheats.verifyStored(profileId, entries.map { it.id })) throw IllegalStateException("The cheat library was written, but the entries could not be read back from storage.")
            cheats.profile(profileId)!!
        } else {
            storeCheats(entries, profileId, newProfileName, gameVersion, sel)
        }
        val ref = entries.last().module!!
        log.event(EventLevel.INFO, EventCategory.CHEAT, "code injection saved", "profile" to profile.name, "hook" to "${ref.name}+0x${hexOf(ref.offset)}", "caveBytes" to inj.caveOn.size, "replacedParts" to old.size)
        return "Saved injection \"${name.trim()}\" in \"${profile.name}\" (${entries.size} parts, group \"${entries.last().group}\")" +
            if (old.isNotEmpty()) " — replaced the ${old.size} part(s) saved before under this name" else ""
    }

    /** Disconnect requested by the user (button or notification): no automatic reconnect afterwards. */
    suspend fun userDisconnect() {
        userDisconnected = true
        backend.disconnect()
        log.info("Disconnected by user", EventCategory.CONNECTION)
    }

    /** Debugger sessions in progress (attached to the game, which may be paused): how to end each of them. */
    private val debuggerSessions = ConcurrentMap<Any, () -> Unit>()

    fun debuggerStarted(session: Any, stop: () -> Unit) { debuggerSessions[session] = stop }
    fun debuggerEnded(session: Any) { debuggerSessions.remove(session) }

    /**
     * Called when the app leaves the screen on a phone that stops it soon afterwards ([Phone.runsInBackground] false).
     * A game must never stay paused or attached to a debugger nobody serves: sessions are ended and freezes stopped.
     * Returns when that is done, or after [BACKGROUND_CLEANUP_MS].
     */
    suspend fun onAppBackground() {
        if (phone.runsInBackground) return
        freezer.stopAll("the app left the screen")
        if (debuggerSessions.size == 0) return
        debuggerSessions.values.forEach { it() }
        log.notify("The debugger was stopped because SmartCheat left the screen", EventCategory.PROCESS)
        withTimeoutOrNull(BACKGROUND_CLEANUP_MS) { while (debuggerSessions.size > 0) delay(100) }
    }

    /**
     * Called when the app comes back to the foreground. If the link was lost while it was in the background (Wi-Fi
     * asleep, process restricted), reconnect once with the last options — unless the user disconnected.
     */
    fun onAppForeground() {
        val opts = lastOptions ?: return
        if (userDisconnected) return
        appScope.launch {
            // The system may have closed the socket without telling the app: ask, which also reconnects.
            if (!phone.runsInBackground && backend.state.value is ConnectionState.Connected) {
                try { backend.ping() } catch (e: BackendException) { log.warn("Link lost in the background: ${e.message}", EventCategory.CONNECTION) }
            }
            if (backend.state.value !is ConnectionState.Failed) return@launch
            log.info("Reconnecting after returning to the app", EventCategory.CONNECTION)
            try {
                backend.connect(opts)
            } catch (e: BackendException) {
                log.warn("Reconnect after returning failed: ${e.message}", EventCategory.CONNECTION)
            }
        }
    }

    /**
     * Patches the app knows in the selected game: the library entries of its profiles and this session's injections.
     * A new code patch or injection is never planned over one of them while it is ON (its bytes are not original code).
     */
    fun knownPatches(sel: SelectedProcess, regions: List<MemoryRegion>): List<com.ps4smartcheat.core.asm.AppliedPatch> =
        cheats.profiles.value.filter { it.processName == sel.name && (it.titleId == null || it.titleId == sel.titleId) }
            .flatMap { com.ps4smartcheat.core.asm.AppliedPatches.fromProfile(it, regions) } +
            _injections.value.filter { it.pid == sel.pid }.flatMap { com.ps4smartcheat.core.asm.AppliedPatches.of(it.name, it.injection) }

    // ------------------------------------------------------------ memory sections

    private val _scanRanges = MutableStateFlow<Map<Int, ScanRanges>>(emptyMap())
    /** Memory sections the next first scan of each process is limited to; no entry = all sections. */
    val scanRanges: StateFlow<Map<Int, ScanRanges>> = _scanRanges.asStateFlow()

    fun setScanRanges(pid: Int, ranges: ScanRanges?) {
        _scanRanges.update { if (ranges == null) it - pid else it + (pid to ranges) }
    }

    /** The section list of [sel]: the regions the scan filter accepts, split by the section-size setting. */
    fun memorySections(sel: SelectedProcess): List<MemorySection> {
        val s = settings.value
        return MemorySections.split(s.regionFilter().select(sel.regions), s.sectionMiB.coerceAtLeast(0).toLong() shl 20)
    }

    /**
     * After a scan that leaves 1..[MemorySections.AUTO_SELECT_MAX_RESULTS] results (the complete list), new scans of
     * this game are limited to their sections and the neighbouring ones — the other values of the same object are
     * almost always there. Shown in the scanner ("x of y sections") with a one-tap "All".
     */
    private fun autoSelectSections() {
        val sel0 = _selected.value?.takeIf { !it.exited } ?: return
        if (scanner.session.value?.pid != sel0.pid) return
        // The scan just read the memory map: the section list follows it (new allocations), at no extra request.
        scanner.lastMemoryMap(sel0.pid)?.takeIf { it != sel0.regions }?.let { updateRegions(it) }
        if (!settings.value.autoSelectSections) return
        val sel = _selected.value ?: return
        val sections = memorySections(sel)
        val ranges = MemorySections.autoSelection(sections, scanner.results(sel.pid), _scanRanges.value[sel.pid]) ?: return
        setScanRanges(sel.pid, ranges)
        // Logged, not a pop-up: the scanner's "Memory sections" card shows the limit and offers "All".
        log.info("New scans will search ${sections.count { ranges.overlaps(it.start, it.end) }} of ${sections.size} memory sections, around the last results", EventCategory.SCAN)
    }

    fun updateRegions(regions: List<MemoryRegion>) {
        _selected.value = _selected.value?.copy(regions = regions)
    }

    companion object {
        const val IN_MEMORY_SNAPSHOT_LIMIT = 64L * 1024 * 1024
        /** Shorter than the time iOS leaves an app that asked for some. */
        const val BACKGROUND_CLEANUP_MS = 20_000L
    }
}
