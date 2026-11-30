package com.ps4smartcheat.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import com.ps4smartcheat.app.BuildConfig
import com.ps4smartcheat.app.data.AppContainer
import com.ps4smartcheat.app.data.AppSettings
import com.ps4smartcheat.app.data.ThemeMode
import com.ps4smartcheat.app.ui.appViewModel
import com.ps4smartcheat.app.ui.components.ConfirmDialog
import com.ps4smartcheat.app.ui.components.LabeledSwitch
import com.ps4smartcheat.app.ui.components.SectionCard
import com.ps4smartcheat.app.ui.components.Selector
import com.ps4smartcheat.core.scan.BackendPreference

class SettingsViewModel(private val c: AppContainer) : ViewModel() {
    val settings = c.settings.settings
    val log = c.log.lines

    fun exportLog(resolver: android.content.ContentResolver, uri: android.net.Uri) {
        val text = c.log.exportJsonLines()
        viewModelScope.launch(c.guard) {
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    resolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) }
                }
                c.log.notify("Diagnostics log exported")
            } catch (e: Exception) {
                c.log.error("Log export failed: ${e.message}")
            }
        }
    }
    fun update(t: (AppSettings) -> AppSettings) = c.settings.update(t)
    fun clearLog() = c.log.clear()
    fun setFreezeInterval(ms: Long) { c.freezer.intervalMs = ms }
    val freezeInterval: Long get() = c.freezer.intervalMs
}

@Composable
private fun NumberField(label: String, value: Int, range: IntRange, onValue: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        value = text,
        onValueChange = { s ->
            text = s.filter { it.isDigit() }.take(9)
            text.toIntOrNull()?.takeIf { it in range }?.let(onValue)
        },
        label = { Text("$label (${range.first}–${range.last})") },
        isError = text.toIntOrNull()?.let { it !in range } ?: true,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Small heading inside a settings card. */
@Composable
private fun SubHeading(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
}

@Composable
fun SettingsScreen(onDiagnostics: () -> Unit = {}, onHelp: () -> Unit = {}) {
    val vm = appViewModel { SettingsViewModel(it) }
    val s by vm.settings.collectAsStateWithLifecycle()
    val log by vm.log.collectAsStateWithLifecycle()
    val resolver = androidx.compose.ui.platform.LocalContext.current.contentResolver
    val logLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/x-ndjson"),
    ) { uri -> if (uri != null) vm.exportLog(resolver, uri) }
    var confirmEditing by remember { mutableStateOf(false) }
    var confirmNonWritable by remember { mutableStateOf(false) }
    var confirmSystem by remember { mutableStateOf(false) }
    var confirmNonLocal by remember { mutableStateOf(false) }

    var showLog by rememberSaveable { mutableStateOf(false) }
    var advancedScan by rememberSaveable { mutableStateOf(false) }
    val dim = MaterialTheme.colorScheme.onSurfaceVariant

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Connection — what is needed first.
        SectionCard("Connection") {
            NumberField("Connect timeout ms", s.connectTimeoutMs, 500..60_000) { v -> vm.update { it.copy(connectTimeoutMs = v) } }
            NumberField("Read timeout ms", s.readTimeoutMs, 1_000..120_000) { v -> vm.update { it.copy(readTimeoutMs = v) } }
            LabeledSwitch(
                "Auto-select the running game", s.autoSelectGame, { v -> vm.update { it.copy(autoSelectGame = v) } },
                "After connecting, and when the same game restarts (matched by title ID and path).",
            )
            LabeledSwitch(
                "Notify on the PS4", s.ps4Notifications, { v -> vm.update { it.copy(ps4Notifications = v) } },
                "Shows \"SmartCheat: <cheat> ON/OFF\" on the TV when a cheat is switched (ps4debug-NG).",
            )
            LabeledSwitch("Query firmware version", s.queryFirmware, { v -> vm.update { it.copy(queryFirmware = v) } }, "Uses CMD_FW_VERSION when the payload supports it.")
            LabeledSwitch(
                "Allow non-local addresses", s.allowNonLocalHosts,
                { on -> if (on) confirmNonLocal = true else vm.update { it.copy(allowNonLocalHosts = false) } },
                "ps4debug has no authentication. Keep this off.",
            )
        }

        // 2. Memory editing.
        SectionCard("Memory editing") {
            Text(
                "On by default. Every write is still shown for confirmation and checked by reading it back.",
                style = MaterialTheme.typography.bodySmall, color = dim,
            )
            LabeledSwitch(
                "Enable memory editing", s.editingEnabled,
                { on -> if (on) confirmEditing = true else vm.update { it.copy(editingEnabled = false, allowSystemProcesses = false) } },
                "Off = read-only session.",
                tag = "editingSwitch",
            )
            LabeledSwitch(
                "Allow writes to non-writable regions", s.allowNonWritableRegions,
                { on -> if (on) confirmNonWritable = true else vm.update { it.copy(allowNonWritableRegions = false) } },
                "Needed for code patches and code caves.", enabled = s.editingEnabled, tag = "nonWritableSwitch",
            )
            LabeledSwitch(
                "Allow writes to system processes", s.allowSystemProcesses,
                { on -> if (on) confirmSystem = true else vm.update { it.copy(allowSystemProcesses = false) } },
                "Can crash the console; such writes show an extra warning.", enabled = s.editingEnabled,
            )
            var freeze by remember { mutableStateOf(vm.freezeInterval.toInt()) }
            NumberField("Freeze interval ms", freeze, 50..10_000) { freeze = it; vm.setFreezeInterval(it.toLong()) }
        }

        // 3. Scanning: engine, regions, limits.
        SectionCard("Scanning") {
            SubHeading("Engine")
            Selector("Backend", BackendPreference.entries, s.scanBackend, { it.label }, { b -> vm.update { it.copy(scanBackend = b) } })
            Text(
                "Automatic: Turbo Scan → server-side scan (ps4debug-NG) → Android scan, falling back when one is missing. " +
                    "Float/Double and unknown-initial-value scans use Turbo Scan too (same results as Android; the snapshot stays on the PS4); unaligned scans always run on Android.",
                style = MaterialTheme.typography.bodySmall, color = dim,
            )
            LabeledSwitch(
                "ps4debug-NG detection and auto-authentication", s.probeServerScan, { v -> vm.update { it.copy(probeServerScan = v) } },
                "CMD_BRANDING on connect, then CMD_PROC_AUTH only for ps4debug-NG.",
            )
            SubHeading("Regions")
            LabeledSwitch("Include read-only regions", s.includeReadOnlyRegions, { v -> vm.update { it.copy(includeReadOnlyRegions = v) } })
            LabeledSwitch("Include executable regions", s.includeExecutableRegions, { v -> vm.update { it.copy(includeExecutableRegions = v) } })
            LabeledSwitch("Unaligned scan (slower)", s.unalignedScan, { v -> vm.update { it.copy(unalignedScan = v) } }, "Every byte offset instead of natural alignment.")
            androidx.compose.material3.TextButton(onClick = { advancedScan = !advancedScan }, modifier = Modifier.testTag("advancedScan")) {
                Text(if (advancedScan) "Hide advanced settings" else "Advanced settings (limits, refresh, Turbo aliasing)")
            }
            if (advancedScan) {
                SubHeading("Limits")
                NumberField("Max results", s.maxResults, 1_000..5_000_000) { v -> vm.update { it.copy(maxResults = v) } }
                NumberField("Results per page", s.pageSize, 10..200) { v -> vm.update { it.copy(pageSize = v) } }
                NumberField("Read chunk KiB", s.chunkKb, 4..4096) { v -> vm.update { it.copy(chunkKb = v) } }
                NumberField("Skip regions larger than MiB (0 = no limit)", s.maxRegionMiB, 0..65_536) { v -> vm.update { it.copy(maxRegionMiB = v) } }
                Selector(
                    "Memory section size", com.ps4smartcheat.core.scan.MemorySections.PART_SIZES_MIB, s.sectionMiB,
                    { if (it == 0) "Whole regions" else "$it MiB" }, { v -> vm.update { it.copy(sectionMiB = v) } },
                )
                LabeledSwitch(
                    "Search near the last results", s.autoSelectSections, { v -> vm.update { it.copy(autoSelectSections = v) } },
                    "When a scan leaves 1–${com.ps4smartcheat.core.scan.MemorySections.AUTO_SELECT_MAX_RESULTS} results, new scans search only their memory sections and the neighbouring ones (Scanner → Memory sections).",
                )
                NumberField("Live refresh interval ms", s.monitorIntervalMs, 250..10_000) { v -> vm.update { it.copy(monitorIntervalMs = v) } }
                LabeledSwitch(
                    "Turbo page-table aliasing reads", s.turboAliasing, { v -> vm.update { it.copy(turboAliasing = v) } },
                    "Faster reads by mapping target pages into the payload. More invasive; not verified on hardware.",
                )
            }
        }

        // 4. Diagnostics: tools first, the log folded away.
        SectionCard("Diagnostics") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onDiagnostics, modifier = Modifier.testTag("openDiagnostics")) { Text("Connection diagnostics") }
                OutlinedButton(onClick = onHelp) { Text("Guide") }
            }
            Text("Event log: kept in memory only, never uploaded. Export it to attach to a problem report.", style = MaterialTheme.typography.bodySmall, color = dim)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { showLog = !showLog }, modifier = Modifier.testTag("toggleLog")) { Text(if (showLog) "Hide log" else "Show log (${log.size})") }
                OutlinedButton(onClick = { logLauncher.launch("smartcheat-log.jsonl") }) { Text("Export") }
                androidx.compose.material3.TextButton(onClick = vm::clearLog) { Text("Clear") }
            }
            if (showLog) {
                if (log.isEmpty()) Text("Empty", color = dim)
                log.takeLast(100).reversed().forEach { Text(it.format(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
            }
        }

        // 5. Appearance and about.
        SectionCard("App") {
            Selector("Theme", ThemeMode.entries, s.theme, { it.name.lowercase().replaceFirstChar { c -> c.uppercase() } }, { t -> vm.update { it.copy(theme = t) } })
            Text("PS4 SmartCheat ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE})", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Requires ps4debug-NG (port 744; by OSR, github.com/Pharaoh2k/ps4debug-NG, GPL-3.0) and runs on every firmware it " +
                    "supports (${com.ps4smartcheat.core.protocol.Ps4Firmware.range}). Core flow reported working on a PS4 (FW 11.00); " +
                    "newer features are verified against the simulated server. For offline games and homebrew on your own console.",
                style = MaterialTheme.typography.bodySmall, color = dim,
            )
            Text("Report issues: github.com/Hm589158/ps4-SmartCheat/issues", style = MaterialTheme.typography.bodySmall, color = dim)
        }
    }

    if (confirmEditing) ConfirmDialog(
        "Enable memory editing?",
        "Writes change memory of the selected process on your console. Wrong writes can crash the game or corrupt progress. " +
            "Every write is confirmed and verified; originals are kept for Restore while the app runs.",
        "Enable", { vm.update { it.copy(editingEnabled = true) }; confirmEditing = false }, { confirmEditing = false },
    )
    if (confirmNonWritable) ConfirmDialog(
        "Allow non-writable regions?", "Patching code or read-only data can crash the game.", "Allow",
        { vm.update { it.copy(allowNonWritableRegions = true) }; confirmNonWritable = false }, { confirmNonWritable = false },
    )
    if (confirmSystem) ConfirmDialog(
        "Allow system process writes?", "Writing to system processes can crash or hang the console and is never needed for games.", "Allow",
        { vm.update { it.copy(allowSystemProcesses = true) }; confirmSystem = false }, { confirmSystem = false },
    )
    if (confirmNonLocal) ConfirmDialog(
        "Allow non-local addresses?", "Only use this for unusual local setups (e.g. VPN to your own network). Never expose ps4debug to the internet.", "Allow",
        { vm.update { it.copy(allowNonLocalHosts = true) }; confirmNonLocal = false }, { confirmNonLocal = false },
    )
}
