package com.ps4smartcheat.app.ui.screens

import com.ps4smartcheat.app.ui.components.GameHeader

import com.ps4smartcheat.app.ui.components.GameRequiredBanner

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Surface
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ps4smartcheat.app.data.AppContainer
import com.ps4smartcheat.app.ui.appViewModel
import com.ps4smartcheat.app.ui.components.ErrorText
import com.ps4smartcheat.app.ui.components.LabeledSwitch
import com.ps4smartcheat.app.ui.components.SectionCard
import com.ps4smartcheat.app.ui.components.Selector
import com.ps4smartcheat.app.ui.components.WarningBanner
import com.ps4smartcheat.core.backend.ConnectionState
import com.ps4smartcheat.core.scan.ScanBackendKind
import com.ps4smartcheat.core.scan.MemorySection
import com.ps4smartcheat.core.scan.MemorySections
import com.ps4smartcheat.core.scan.ResultRow
import com.ps4smartcheat.core.scan.ScanRanges
import com.ps4smartcheat.core.scan.ScanMode
import com.ps4smartcheat.core.scan.ScanStatus
import com.ps4smartcheat.core.scan.ValueCodec
import com.ps4smartcheat.core.scan.ValueType
import com.ps4smartcheat.core.util.Address
import com.ps4smartcheat.core.scan.describe
import com.ps4smartcheat.core.tools.ScanResultsCsv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ScannerViewModel(private val c: AppContainer) : ViewModel() {
    val connection = c.backend.state
    val selected = c.selectedProcess
    val status = c.scanner.status
    val session = c.scanner.session
    val stats = c.scanner.lastStats
    val resumable = c.resumable

    fun resume() { if (c.resumeSession()) { _page.value = 0; loadPage() } }
    fun discardSaved() = c.discardSavedSession()

    private val _type = MutableStateFlow(ValueType.INT32)
    val type = _type.asStateFlow()
    private val _firstMode = MutableStateFlow(ScanMode.EXACT)
    val firstMode = _firstMode.asStateFlow()
    private val _nextMode = MutableStateFlow(ScanMode.EXACT)
    val nextMode = _nextMode.asStateFlow()
    private val _value = MutableStateFlow("")
    val value = _value.asStateFlow()
    private val _value2 = MutableStateFlow("")
    /** Upper bound for "Value between". */
    val value2 = _value2.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    private val _page = MutableStateFlow(0)
    val page = _page.asStateFlow()
    private val _rows = MutableStateFlow<List<ResultRow>>(emptyList())
    val rows = _rows.asStateFlow()
    private val _rowsLoading = MutableStateFlow(false)
    val rowsLoading = _rowsLoading.asStateFlow()

    val pageSize: Int get() = c.settings.value.pageSize.coerceIn(10, 200)
    val intervalMs: Long get() = c.settings.value.monitorIntervalMs.coerceIn(250, 10_000).toLong()

    private val _live = MutableStateFlow(false)
    /** Periodically re-reads the visible result page (value monitoring). */
    val live = _live.asStateFlow()
    fun setLive(v: Boolean) { _live.value = v }

    /** Live refresh tick: skipped while a scan or a page load is running. */
    fun liveTick() {
        if (c.scanner.isRunning || _rowsLoading.value) return
        loadPage(background = true)
    }

    fun exportCsv(resolver: ContentResolver, uri: Uri) {
        val res = c.scanner.results() ?: run { _error.value = "Nothing to export"; return }
        val sel = c.selectedProcess.value
        viewModelScope.launch(c.guard) {
            try {
                val n = withContext(Dispatchers.IO) {
                    resolver.openOutputStream(uri, "wt")!!.bufferedWriter().use { w ->
                        ScanResultsCsv.write(w, res, sel?.regions ?: emptyList(), sel?.name)
                    }
                }
                c.log.notify("Exported $n result(s) to CSV")
            } catch (e: Exception) {
                _error.value = "Export failed: ${e.message}"
            }
        }
    }

    init {
        viewModelScope.launch(c.guard) {
            c.scanner.status.collect { st ->
                when (st) {
                    is ScanStatus.Completed -> { _page.value = 0; loadPage() }
                    is ScanStatus.Failed -> c.log.error("Scan failed: ${st.message}")
                    else -> {}
                }
            }
        }
        viewModelScope.launch(c.guard) {
            c.scanner.session.collect { s -> if (s != null) _type.value = s.type }
        }
    }

    fun setType(t: ValueType) { _type.value = t; _error.value = null }
    fun setFirstMode(m: ScanMode) { _firstMode.value = m; _error.value = null }
    fun setNextMode(m: ScanMode) { _nextMode.value = m; _error.value = null }
    fun setValue(v: String) { _value.value = v; _error.value = null }
    fun setValue2(v: String) { _value2.value = v; _error.value = null }

    // ------------------------------------------------------------ memory sections

    /** Section list of the selected game (scan filter + section size); rebuilt when either changes. */
    val sections: StateFlow<List<MemorySection>> = combine(c.selectedProcess, c.settings.settings) { sel, _ ->
        sel?.takeIf { !it.exited }?.let(c::memorySections).orEmpty()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Ranges new scans of the selected game are limited to; null = all sections. */
    val scanRanges: StateFlow<ScanRanges?> = combine(c.selectedProcess, c.scanRanges) { sel, map -> sel?.let { map[it.pid] } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _sectionsOpen = MutableStateFlow(false)
    val sectionsOpen = _sectionsOpen.asStateFlow()
    fun toggleSectionsOpen() { _sectionsOpen.value = !_sectionsOpen.value }

    private val _sectionFilter = MutableStateFlow(SectionFilter.ALL)
    /** Which rows the open section list shows (a big heap can be hundreds of sections). */
    val sectionFilter = _sectionFilter.asStateFlow()
    fun setSectionFilter(f: SectionFilter) { _sectionFilter.value = f }

    /**
     * Results in each section, recomputed off the main thread only when the section list or the scan session changes
     * (not on every recomposition: the local list can hold a million results).
     */
    val sectionCounts: StateFlow<SectionCounts> = combine(sections, c.scanner.session) { list, _ ->
        val r = c.scanner.results()
        SectionCounts(MemorySections.counts(list, MemorySections.addresses(r)), r?.count ?: 0, r == null || !r.truncated)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, SectionCounts.EMPTY)

    fun setSectionSize(mib: Int) = c.settings.update { it.copy(sectionMiB = mib) }
    val sectionMiB: StateFlow<Int> = c.settings.settings.map { it.sectionMiB }.stateIn(viewModelScope, SharingStarted.Eagerly, c.settings.value.sectionMiB)

    private fun setRanges(r: ScanRanges?) {
        val pid = c.selectedProcess.value?.pid ?: return
        val all = sections.value
        // Everything selected is the same as no limit (also covers sections added to the map later).
        c.setScanRanges(pid, r?.takeIf { sel -> all.isEmpty() || !all.all { sel.covers(it.start, it.end) } })
        _error.value = null
    }

    fun selectAllSections() = setRanges(null)
    fun selectNoSections() = setRanges(ScanRanges.NONE)
    fun invertSections() {
        val cur = scanRanges.value
        setRanges(ScanRanges.ofSections(sections.value.filter { cur != null && !cur.covers(it.start, it.end) }))
    }

    /** Only the sections that hold results (the list fetched to the phone). */
    fun selectSectionsWithResults() {
        val list = sections.value
        val counts = sectionCounts.value.counts
        val picked = list.filter { counts.getOrElse(it.index) { 0 } > 0 }
        if (picked.isEmpty()) { _error.value = "No result lies in a listed section"; return }
        setRanges(ScanRanges.ofSections(picked))
    }

    /** Ticked → unticked; unticked or partly selected (after a size or map change) → ticked. */
    fun toggleSection(sec: MemorySection) {
        val cur = scanRanges.value ?: ScanRanges.ofSections(sections.value)
        setRanges(if (cur.covers(sec.start, sec.end)) cur.minus(sec.start, sec.end) else cur.plus(sec.start, sec.end))
    }

    /** Re-reads the memory map (the game may have allocated memory since it was selected). */
    fun refreshSections() {
        val sel = c.selectedProcess.value ?: return
        viewModelScope.launch(c.guard) {
            try { c.updateRegions(c.backend.getMemoryRegions(sel.pid)) } catch (e: Exception) { _error.value = "Could not read the memory map: ${e.message}" }
        }
    }

    fun firstScan() {
        val sel = c.selectedProcess.value ?: run { _error.value = "Select a process first"; return }
        val s = c.settings.value
        val ranges = c.scanRanges.value[sel.pid]
        if (ranges != null && ranges.isEmpty) { _error.value = "No memory section is selected: tick some, or All"; return }
        try {
            c.scanner.firstScan(sel.pid, sel.name, _type.value, _firstMode.value, _value.value, s.regionFilter(), s.scanOptions(), valueText2 = _value2.value, ranges = ranges)
            _rows.value = emptyList()
            // Keep refining with the same kind of compare (e.g. "Value between") unless the user picks another.
            if (_firstMode.value in ScanMode.NEXT_SCAN_MODES) _nextMode.value = _firstMode.value
            c.log.info("First scan ${_type.value.label} ${_firstMode.value.label} '${_value.value}'" + (if (_firstMode.value.needsSecondValue) "..'${_value2.value}'" else "") + " in ${sel.name}" +
                (ranges?.let { " (${formatBytes(it.totalBytes)} of selected memory sections)" } ?: ""))
        } catch (e: IllegalArgumentException) {
            _error.value = e.message
        } catch (e: IllegalStateException) {
            _error.value = e.message
        }
    }

    fun nextScan() {
        try {
            c.scanner.nextScan(_nextMode.value, _value.value, _value2.value)
            c.log.info("Next scan ${_nextMode.value.label} '${_value.value}'")
        } catch (e: IllegalArgumentException) {
            _error.value = e.message
        } catch (e: IllegalStateException) {
            _error.value = e.message
        }
    }

    fun cancel() = c.scanner.cancel()

    fun reset() {
        c.selectedProcess.value?.let { c.scanner.reset(it.pid) }
        _rows.value = emptyList()
        _page.value = 0
    }

    fun addToList(row: ResultRow) {
        viewModelScope.launch(c.guard) { c.log.notify(c.addToAddressList(row.address, row.type)) }
    }

    /** Region description for a result address (e.g. "eboot.bin+0x120 [rw-]"). */
    fun describe(address: Long): String = c.selectedProcess.value?.regions?.describe(address) ?: ""

    fun pageCount(): Int = c.scanner.results()?.pageCountFor?.invoke(pageSize) ?: 0

    fun goToPage(p: Int) {
        val count = pageCount()
        if (count == 0) return
        _page.value = p.coerceIn(0, count - 1)
        loadPage()
    }

    /** [background]: a live refresh, which steps aside for user actions (BackgroundRequest). */
    fun loadPage(background: Boolean = false) {
        viewModelScope.launch(c.guard + if (background) com.ps4smartcheat.core.backend.BackgroundRequest else kotlin.coroutines.EmptyCoroutineContext) {
            _rowsLoading.value = true
            try {
                _rows.value = c.scanner.readPage(_page.value, pageSize)
            } catch (e: Exception) {
                _error.value = "Could not read values: ${e.message}"
            } finally {
                _rowsLoading.value = false
            }
        }
    }
}

@Composable
fun ScannerScreen(onEdit: (Long, ValueType) -> Unit, onPatternSearch: () -> Unit = {}) {
    val vm = appViewModel { ScannerViewModel(it) }
    val connection by vm.connection.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val type by vm.type.collectAsStateWithLifecycle()
    val firstMode by vm.firstMode.collectAsStateWithLifecycle()
    val nextMode by vm.nextMode.collectAsStateWithLifecycle()
    val value by vm.value.collectAsStateWithLifecycle()
    val value2 by vm.value2.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val page by vm.page.collectAsStateWithLifecycle()
    val rows by vm.rows.collectAsStateWithLifecycle()
    val rowsLoading by vm.rowsLoading.collectAsStateWithLifecycle()
    val stats by vm.stats.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val resumable by vm.resumable.collectAsStateWithLifecycle()
    val sectionList by vm.sections.collectAsStateWithLifecycle()
    val ranges by vm.scanRanges.collectAsStateWithLifecycle()
    val sectionsOpen by vm.sectionsOpen.collectAsStateWithLifecycle()
    val sectionCounts by vm.sectionCounts.collectAsStateWithLifecycle()
    val sectionFilter by vm.sectionFilter.collectAsStateWithLifecycle()
    val sectionMiB by vm.sectionMiB.collectAsStateWithLifecycle()
    val resolver = LocalContext.current.contentResolver
    val csvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) vm.exportCsv(resolver, uri)
    }

    val running = status is ScanStatus.Running
    val connected = connection is ConnectionState.Connected
    val hasSession = session != null && session?.pid == selected?.pid
    val mode = if (hasSession) nextMode else firstMode
    val needsValue = mode.needsValue

    LaunchedEffect(selected?.pid) { if (hasSession) vm.loadPage() }
    LaunchedEffect(live, connected, hasSession) {
        while (live && connected && hasSession && isActive) {
            delay(vm.intervalMs)
            vm.liveTick()
        }
    }

    LazyColumn(Modifier.fillMaxSize().testTag("scannerList"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            val sel = selected
            if (sel == null || !connected) {
                GameRequiredBanner()
            } else if (sel.exited) {
                WarningBanner("${sel.exitedReason}. Scanning is disabled until the game runs again.")
            } else {
                GameHeader(sel)
            }
        }
        resumable?.let { saved ->
            item {
                SectionCard("Saved scan") {
                    Text(
                        "Scan ${saved.step}: ${plural(saved.results.count.toLong(), "result")} (${saved.type.label}), saved " +
                            java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(saved.savedAtMillis)) +
                            " for this same game instance. Values shown as \"prev\" are from that time.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = vm::resume, enabled = !running, modifier = Modifier.testTag("resumeScan")) { Text("Resume") }
                        TextButton(onClick = vm::discardSaved) { Text("Discard") }
                    }
                }
            }
        }
        item {
            SectionCard(null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Selector("Value type", ValueType.entries, type, { it.label }, vm::setType, Modifier.weight(1f), enabled = !running && !hasSession)
                    if (hasSession) {
                        Selector("Next scan", ScanMode.NEXT_SCAN_MODES, nextMode, { it.label }, vm::setNextMode, Modifier.weight(1.4f), enabled = !running)
                    } else {
                        Selector("First scan", ScanMode.FIRST_SCAN_MODES, firstMode, { it.label }, vm::setFirstMode, Modifier.weight(1.4f), enabled = !running)
                    }
                }
                if (needsValue) {
                    val kb = KeyboardOptions(keyboardType = if (type.isFloat) KeyboardType.Decimal else KeyboardType.Text)
                    if (mode.needsSecondValue) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = value, onValueChange = vm::setValue, singleLine = true, enabled = !running,
                                label = { Text("From") }, keyboardOptions = kb, modifier = Modifier.weight(1f).testTag("scanValue"),
                            )
                            OutlinedTextField(
                                value = value2, onValueChange = vm::setValue2, singleLine = true, enabled = !running,
                                label = { Text("To") }, keyboardOptions = kb, modifier = Modifier.weight(1f).testTag("scanValue2"),
                            )
                        }
                        Text("Inclusive range.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        OutlinedTextField(
                            value = value, onValueChange = vm::setValue, singleLine = true, enabled = !running,
                            label = {
                                Text(
                                    when {
                                        mode == ScanMode.EXACT && type.isFloat -> "Value (decimals control rounding)"
                                        type.isFloat -> "Value"
                                        else -> "Value (decimal or 0x hex)"
                                    },
                                )
                            },
                            keyboardOptions = kb,
                            modifier = Modifier.fillMaxWidth().testTag("scanValue"),
                        )
                    }
                }
                ErrorText(error)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = vm::firstScan, enabled = connected && selected != null && selected?.exited != true && !running, modifier = Modifier.testTag("firstScan")) { Text(if (hasSession) "New scan" else "First scan") }
                    Button(onClick = vm::nextScan, enabled = connected && hasSession && !running, modifier = Modifier.testTag("nextScan")) { Text("Next scan") }
                    if (running) OutlinedButton(onClick = vm::cancel) { Text("Cancel") }
                    else if (hasSession) TextButton(onClick = vm::reset) { Text("Reset") }
                }
                TextButton(onClick = onPatternSearch, enabled = !running, modifier = Modifier.testTag("openPatternSearch")) { Text("Byte pattern / text search…") }
                when (val st = status) {
                    is ScanStatus.Running -> {
                        val p = st.progress
                        if (p.indeterminate) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth())
                        Text(
                            buildString {
                                append(p.stage)
                                if (!p.indeterminate) append(": ${p.bytesDone.formatProgress(p.stage)} of ${p.bytesTotal.formatProgress(p.stage)}")
                                append(" — ${p.matches} matches")
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "${p.backend?.label ?: "…"} · ${formatMs(p.elapsedMs)}" +
                                (p.mibPerSecond?.let { " · %.1f MiB/s".format(it) } ?: "") + " · net ${formatBytes(p.networkBytes)}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    is ScanStatus.Completed -> {
                        if (!hasSession) Text(st.message, style = MaterialTheme.typography.bodySmall)
                        stats?.let { ss ->
                            Text(
                                "${ss.backend.label} · ${formatMs(ss.durationMs)}" + (if (ss.scannedBytes > 0) " · scanned ${formatBytes(ss.scannedBytes)}" else "") +
                                    (ss.mibPerSecond?.let { " · %.1f MiB/s".format(it) } ?: "") +
                                    " · net ${formatBytes(ss.traffic.total)}",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            ss.fallbacks.forEach { Text("↳ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                    is ScanStatus.Failed -> Text("Failed: ${st.message}", color = MaterialTheme.colorScheme.error)
                    ScanStatus.Cancelled -> Text("Cancelled — previous results kept.", style = MaterialTheme.typography.bodySmall)
                    is ScanStatus.Ended -> Text("Scan session closed: ${st.reason}.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                    ScanStatus.Idle -> {}
                }
            }
        }
        if (selected != null && selected?.exited != true) {
            memorySectionItems(vm, sectionList, ranges, sectionCounts, sectionFilter, sectionMiB, sectionsOpen, running, connected)
        }
        val s = session
        if (hasSession && s != null) {
            item {
                Text(
                    if (s.snapshotCandidates != null) {
                        "Scan ${s.step}: ${s.snapshotCandidates} candidates in snapshot" + if (s.backend == ScanBackendKind.TURBO) " (on the PS4)" else ""
                    } else {
                        "Scan ${s.step}: ${plural(s.resultCount.toLong(), "result")}" +
                            (s.serverTotal?.takeIf { it > s.resultCount }?.let { " ($it kept on PS4)" } ?: "") +
                            if (s.truncated) " (list capped)" else ""
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
                if (s.snapshotCandidates != null) {
                    // Nothing to list until the first refine.
                } else if (s.truncated && (s.serverTotal ?: 0) > s.resultCount) {
                    Text("The PS4 still holds all ${s.serverTotal} candidates: the next Turbo scan narrows the full set.", style = MaterialTheme.typography.bodySmall)
                } else if (s.truncated) WarningBanner("Too many matches: only the first ${s.resultCount} were kept. Refine with a more specific value or a narrower region filter.")
            }
            if (s.resultCount > 0) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { vm.goToPage(page - 1) }, enabled = page > 0 && !rowsLoading) { Text("‹ Prev") }
                        Text("Page ${page + 1} / ${vm.pageCount()}")
                        TextButton(onClick = { vm.goToPage(page + 1) }, enabled = page + 1 < vm.pageCount() && !rowsLoading) { Text("Next ›") }
                        TextButton(onClick = vm::loadPage, enabled = !rowsLoading && connected) { Text("Refresh") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LabeledSwitch("Live values", live, vm::setLive, "Re-read this page every ${vm.intervalMs} ms", enabled = connected)
                    }
                    TextButton(onClick = { csvLauncher.launch("smartcheat-results.csv") }, enabled = !running) { Text("Export results (CSV)") }
                    if (rowsLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                items(rows, key = { it.index }) { row ->
                    ResultRowView(row, vm.describe(row.address), onAdd = { vm.addToList(row) }) { onEdit(row.address, row.type) }
                    HorizontalDivider()
                }
            }
        }
    }
}

/** Rows the open section list shows. */
enum class SectionFilter(val label: String) { ALL("Show all"), SELECTED("Selected"), RESULTS("With results") }

/** Results per section ([counts] by section index), out of [total] local results; [complete] = the local list is all of them. */
class SectionCounts(val counts: IntArray, val total: Int, val complete: Boolean) {
    operator fun get(i: Int) = counts.getOrElse(i) { 0 }
    companion object { val EMPTY = SectionCounts(IntArray(0), 0, true) }
}

private fun ScanRanges?.stateOf(sec: MemorySection): ToggleableState = when {
    this == null || covers(sec.start, sec.end) -> ToggleableState.On
    overlaps(sec.start, sec.end) -> ToggleableState.Indeterminate
    else -> ToggleableState.Off
}

/**
 * "Memory sections" card: where new scans search (all memory, or the ticked sections) with a map bar, "All" when
 * limited, "With results", and an optional list (filter, None / Invert, section size, one row per section).
 */
private fun LazyListScope.memorySectionItems(
    vm: ScannerViewModel, list: List<MemorySection>, ranges: ScanRanges?, counts: SectionCounts, filter: SectionFilter,
    sectionMiB: Int, open: Boolean, running: Boolean, connected: Boolean,
) {
    val total = list.sumOf { it.size }
    val states = list.map { ranges.stateOf(it) }
    val picked = states.count { it != ToggleableState.Off }
    val pickedBytes = ranges?.clip(list.map { it.region }.distinct())?.sumOf { it.size } ?: total
    val withResults = list.count { counts[it.index] > 0 }
    item(key = "sectionsCard") {
        SectionCard("Memory sections") {
            val limited = ranges != null
            val cs = MaterialTheme.colorScheme
            Surface(
                color = if (limited) cs.tertiaryContainer else cs.surfaceVariant,
                contentColor = if (limited) cs.onTertiaryContainer else cs.onSurfaceVariant,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (limited) Icons.Filled.Place else Icons.Filled.Search, contentDescription = null)
                    Column(Modifier.weight(1f).padding(start = 12.dp).testTag("sectionsSummary")) {
                        Text(
                            if (!limited) "New scans search all memory" else "New scans search $picked of ${list.size} sections",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            if (!limited) "${list.size} sections · ${formatBytes(total)}"
                            else "${formatBytes(pickedBytes)} of ${formatBytes(total)}" + if (pickedBytes == 0L) " — nothing to search" else "",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (limited) {
                        FilledTonalButton(onClick = vm::selectAllSections, enabled = !running, modifier = Modifier.testTag("sectionsAll")) { Text("All") }
                    }
                }
            }
            if (list.isNotEmpty()) MemoryBar(list, states, counts, Modifier.fillMaxWidth().padding(vertical = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = vm::selectSectionsWithResults, enabled = !running && withResults > 0, modifier = Modifier.testTag("sectionsResults")) {
                    Text(if (withResults > 0) "Only sections with results ($withResults)" else "Only sections with results")
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = vm::toggleSectionsOpen, modifier = Modifier.testTag("sectionsToggle")) {
                    Text(if (open) "Hide list" else "Choose…")
                    Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null)
                }
            }
            if (open) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    SectionFilter.entries.forEach { f ->
                        FilterChip(selected = filter == f, onClick = { vm.setSectionFilter(f) }, label = { Text(f.label) }, modifier = Modifier.testTag("sectionFilter-${f.name}"))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = vm::selectAllSections, enabled = !running && limited) { Text("Select all") }
                    TextButton(onClick = vm::selectNoSections, enabled = !running, modifier = Modifier.testTag("sectionsNone")) { Text("Select none") }
                    TextButton(onClick = vm::invertSections, enabled = !running, modifier = Modifier.testTag("sectionsInvert")) { Text("Invert") }
                    TextButton(onClick = vm::refreshSections, enabled = !running && connected) { Text("Re-read map") }
                }
                Selector(
                    "Section size", MemorySections.PART_SIZES_MIB, sectionMiB, { if (it == 0) "Whole regions" else "$it MiB" },
                    vm::setSectionSize, Modifier.fillMaxWidth(), enabled = !running,
                )
                if (!counts.complete && counts.total > 0) {
                    Text(
                        "Result counts are from the ${counts.total} results fetched to the phone; the PS4 holds more.",
                        style = MaterialTheme.typography.bodySmall, color = cs.tertiary,
                    )
                }
                Text(
                    "Values of one object (health, stamina, mana…) are usually stored together: after finding one, search the " +
                        "next in its section. Tick sections to search only them.",
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                )
            }
        }
    }
    if (open) {
        val shown = list.filter {
            when (filter) {
                SectionFilter.ALL -> true
                SectionFilter.SELECTED -> states[it.index] != ToggleableState.Off
                SectionFilter.RESULTS -> counts[it.index] > 0
            }
        }
        if (shown.isEmpty()) {
            item(key = "sectionsEmpty") {
                Text(
                    if (filter == SectionFilter.RESULTS) "No section holds a result yet." else "No section is selected.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
        }
        items(shown, key = { "section-${it.index}-${it.start}" }) { sec ->
            SectionRow(sec, states[sec.index], counts[sec.index], enabled = !running) { vm.toggleSection(sec) }
        }
    }
}

@Composable
private fun SectionRow(sec: MemorySection, state: ToggleableState, count: Int, enabled: Boolean, onToggle: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .background(if (count > 0) cs.primaryContainer.copy(alpha = 0.35f) else Color.Transparent, RoundedCornerShape(8.dp))
            .triStateToggleable(state = state, enabled = enabled, role = Role.Checkbox, onClick = onToggle)
            .padding(vertical = 2.dp)
            .testTag("section-${sec.index}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TriStateCheckbox(state = state, onClick = null, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(sec.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${Address.format(sec.start)} – ${Address.format(sec.end)} · ${formatBytes(sec.size)}",
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (count > 0) {
            Surface(color = cs.primary, contentColor = cs.onPrimary, shape = RoundedCornerShape(50), modifier = Modifier.padding(end = 8.dp)) {
                Text(if (count > 999) "999+" else "$count", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
            }
        }
    }
}

/**
 * The sections side by side in address order (equal widths: the order and the selection matter here, not the sizes):
 * searched ones filled, partly searched ones half-filled, sections holding results marked underneath.
 */
@Composable
private fun MemoryBar(list: List<MemorySection>, states: List<ToggleableState>, counts: SectionCounts, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    val on = cs.primary
    val off = cs.surfaceVariant
    val hit = cs.tertiary
    val searched = states.count { it != ToggleableState.Off }
    Canvas(modifier.height(18.dp).semantics { contentDescription = "Memory map: $searched of ${list.size} sections searched" }) {
        val w = size.width / list.size
        val barH = size.height * 0.62f
        val gap = if (w > 4f) 1.5f else 0f
        list.forEachIndexed { i, _ ->
            val x = i * w
            val color = when (states[i]) {
                ToggleableState.On -> on
                ToggleableState.Indeterminate -> on.copy(alpha = 0.45f)
                ToggleableState.Off -> off
            }
            drawRect(color, topLeft = Offset(x, 0f), size = Size((w - gap).coerceAtLeast(0.5f), barH))
            if (counts[i] > 0) drawRect(hit, topLeft = Offset(x, barH + 2f), size = Size((w - gap).coerceAtLeast(2f), size.height - barH - 2f))
        }
    }
}

@Composable
private fun ResultRowView(row: ResultRow, region: String, onAdd: () -> Unit, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().testTag("result-" + Address.format(row.address)).clickable(onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1.3f)) {
            Text(Address.format(row.address), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
            Text(region, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        Column(Modifier.weight(1f)) {
            val cur = row.current?.let { ValueCodec.format(row.type, it) } ?: "?"
            Text(cur, fontFamily = FontFamily.Monospace, color = if (row.changed) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface)
            Text("prev ${ValueCodec.format(row.type, row.previous)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onAdd, modifier = Modifier.testTag("add-" + Address.format(row.address))) {
            Icon(Icons.Filled.Add, contentDescription = "Add to address list")
        }
    }
}

private fun plural(n: Long, word: String): String = "$n $word" + if (n == 1L) "" else "s"

private fun formatMs(ms: Long): String = if (ms < 1000) "$ms ms" else "%.1f s".format(ms / 1000.0)

private fun formatBytes(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "%.1f KiB".format(b / 1024.0)
    else -> "%.1f MiB".format(b / 1048576.0)
}

private fun Long.formatProgress(stage: String): String =
    if (stage == "Refining") "$this" else "${this / (1024 * 1024)} MiB"
