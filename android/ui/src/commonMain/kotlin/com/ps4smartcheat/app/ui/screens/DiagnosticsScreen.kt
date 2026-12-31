package com.ps4smartcheat.app.ui.screens

import com.ps4smartcheat.platform.hexOf
import com.ps4smartcheat.platform.fmt
import com.ps4smartcheat.app.platform.TextFile
import com.ps4smartcheat.app.platform.write
import com.ps4smartcheat.app.platform.rememberSaveFile
import com.ps4smartcheat.platform.formatLocalTime
import com.ps4smartcheat.platform.TimeStyle
import com.ps4smartcheat.platform.currentTimeMillis
import com.ps4smartcheat.app.ui.appContainer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ps4smartcheat.app.data.AppContainer
import com.ps4smartcheat.app.ui.appViewModel
import com.ps4smartcheat.app.ui.components.WrapRow
import com.ps4smartcheat.app.ui.components.KeyValue
import com.ps4smartcheat.app.ui.components.SectionCard
import com.ps4smartcheat.app.ui.components.WarningBanner
import com.ps4smartcheat.core.backend.ConnectionState
import com.ps4smartcheat.core.diag.LinkDiagnostics
import com.ps4smartcheat.core.diag.PingStats
import com.ps4smartcheat.core.logging.EventLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DiagnosticsViewModel(private val c: AppContainer) : ViewModel() {
    val connection = c.backend.state
    private val _lastCrash = MutableStateFlow(c.crashes.last())
    /** Report of the last time the app closed unexpectedly (kept on the phone only), or null. */
    val lastCrash = _lastCrash.asStateFlow()
    fun dismissCrash() { c.crashes.dismiss(); _lastCrash.value = null }
    val lines = c.log.lines
    private val _ping = MutableStateFlow<PingStats?>(null)
    val ping = _ping.asStateFlow()
    private val _pinging = MutableStateFlow(false)
    val pinging = _pinging.asStateFlow()

    fun traffic() = c.backend.traffic()
    fun idleMs() = c.backend.idleMillis()
    fun reconnects() = c.reconnectCount
    fun link() = c.scanner.linkEstimate

    val selected = c.selectedProcess
    private val _activity = MutableStateFlow<String?>(null)
    val activity = _activity.asStateFlow()
    private val _still = MutableStateFlow(false)
    /** The last activity check found no memory changes. */
    val still = _still.asStateFlow()

    /** Samples writable memory twice, one second apart (read-only) to tell a running game from a stopped one. */
    fun checkActivity() {
        val sel = c.selectedProcess.value?.takeIf { !it.exited } ?: run { _activity.value = "Select the game process first."; return }
        _activity.value = "Checking…"
        viewModelScope.launch(c.guard) {
            try {
                val regions = c.backend.getMemoryRegions(sel.pid)
                val a = com.ps4smartcheat.core.diag.ProcessActivity.probe(c.backend, sel.pid, regions)
                _still.value = a == com.ps4smartcheat.core.diag.Activity.STILL
                _activity.value = "${sel.name} (pid ${sel.pid}): ${a.label}" + if (_still.value) {
                    " A game in a pause menu can look like this too. If the game is frozen after a debugger session or a crash, try Resume."
                } else ""
                c.log.info("activity check pid ${sel.pid}: ${a.name}")
            } catch (e: com.ps4smartcheat.core.backend.BackendException) {
                _activity.value = com.ps4smartcheat.core.diag.ErrorAdvisor.diagnose(e).format()
            }
        }
    }

    /** Sends SIGCONT to the selected process (CMD_DEBUG_PROCESS_STOP state 0; no debugger session). */
    fun resumeProcess() {
        val sel = c.selectedProcess.value?.takeIf { !it.exited } ?: return
        viewModelScope.launch(c.guard) {
            try {
                com.ps4smartcheat.core.debug.DebugSession.continueProcess(c.transport, sel.pid)
                _activity.value = "Sent SIGCONT to ${sel.name}. Check again in a moment."
                _still.value = false
                c.log.info("SIGCONT sent to pid ${sel.pid}")
            } catch (e: com.ps4smartcheat.core.backend.BackendException) {
                _activity.value = com.ps4smartcheat.core.diag.ErrorAdvisor.diagnose(e).format()
            }
        }
    }

    /** Plain-text report for bug reports: connection, capabilities, counters, recent problems. No memory contents. */
    fun report(): String = buildString {
        append("PS4 SmartCheat ").append(c.phone.version).append(" diagnostic report\n")
        append("Time: ").append(formatLocalTime(currentTimeMillis(), TimeStyle.FULL)).append('\n')
        when (val st = c.backend.state.value) {
            is ConnectionState.Connected -> {
                append("Console: ").append(st.info.host).append(':').append(st.info.port).append('\n')
                append("Debugger: ").append(st.info.capabilities.brand ?: "ps4debug ${st.info.debuggerVersion}").append('\n')
                append("Firmware: ").append(st.info.firmwareText ?: "unknown").append('\n')
                append("Capability level: ").append(st.info.capabilities.capabilityLevel ?: "none").append(" (attach port: ").append(st.info.capabilities.attachPort).append(")\n")
                append("Scan auth: ").append(st.info.capabilities.scanAuthorized).append(", turbo: ").append(st.info.capabilities.turboEngines?.let { hexOf(it.toLong()) } ?: "none").append('\n')
            }
            else -> append("State: ").append(st).append('\n')
        }
        val t = c.backend.traffic()
        append("Traffic: in ").append(t.bytesIn).append(" B, out ").append(t.bytesOut).append(" B; reconnects ").append(c.reconnectCount).append('\n')
        _ping.value?.let { append("Ping: avg ").append(it.avgMs).append(" ms, failures ").append(it.failures).append('\n') }
        c.selectedProcess.value?.let { append("Process: ").append(it.name).append(" pid ").append(it.pid).append(" title ").append(it.titleId ?: "-").append(if (it.exited) " (exited)" else "").append('\n') }
        _activity.value?.let { append("Activity: ").append(it).append('\n') }
        append("\nRecent warnings/errors:\n")
        c.log.lines.value.filter { it.event.level >= EventLevel.WARN }.takeLast(50).forEach { append(it.format()).append('\n') }
    }

    fun exportReport(file: TextFile) = viewModelScope.launch(c.guard) {
        val text = report()
        try {
            if (file.write(text)) c.log.notify("Diagnostic report exported")
        } catch (e: Exception) {
            c.log.error("Report export failed: ${e.message}")
        }
    }

    /** Five CMD_VERSION round trips: read-only, no game memory is touched. */
    fun runPing() {
        if (_pinging.value || c.backend.state.value !is ConnectionState.Connected) return
        _pinging.value = true
        viewModelScope.launch(c.guard) {
            // Not on the UI thread: drawing the screen would be measured too.
            try { _ping.value = withContext(Dispatchers.Default) { LinkDiagnostics.ping(c.backend, count = 5) } } finally { _pinging.value = false }
        }
    }
}

private fun bytes(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "%.1f KiB".fmt(b / 1024.0)
    else -> "%.1f MiB".fmt(b / 1048576.0)
}

@Composable
fun DiagnosticsScreen() {
    val vm = appViewModel { DiagnosticsViewModel(it) }
    val connection by vm.connection.collectAsStateWithLifecycle()
    val ping by vm.ping.collectAsStateWithLifecycle()
    val pinging by vm.pinging.collectAsStateWithLifecycle()
    val lines by vm.lines.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val activity by vm.activity.collectAsStateWithLifecycle()
    val still by vm.still.collectAsStateWithLifecycle()
    var confirmResume by remember { androidx.compose.runtime.mutableStateOf(false) }
    val saveReport = rememberSaveFile("text/plain") { vm.exportReport(it) }
    // Re-read the counters once a second while the screen is shown.
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }

    val lastCrash by vm.lastCrash.collectAsStateWithLifecycle()
    val phone = appContainer().phone

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        lastCrash?.let { report ->
            SectionCard("The app closed unexpectedly last time", modifier = Modifier.testTag("crashCard")) {
                Text(
                    "The report below stays on this phone (nothing is sent). Copy it into a GitHub issue to help fix the problem.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(report.lines().take(8).joinToString("\n"), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                WrapRow {
                    Button(onClick = { phone.copyText("Crash report", report) }) { Text("Copy report") }
                    OutlinedButton(onClick = vm::dismissCrash, modifier = Modifier.testTag("crashDismiss")) { Text("Dismiss") }
                }
            }
        }
        SectionCard("Connection") {
            when (val st = connection) {
                is ConnectionState.Connected -> {
                    val caps = st.info.capabilities
                    KeyValue("Console", "${st.info.host}:${st.info.port}", mono = true)
                    KeyValue("Debugger", caps.brand ?: "ps4debug ${st.info.debuggerVersion}")
                    KeyValue("Firmware", st.info.firmwareText ?: "unknown")
                    KeyValue("Scan auth", if (caps.isNg) (if (caps.scanAuthorized) "granted" else "not granted") else "n/a (classic)")
                    if (caps.isNg) KeyValue(
                        "Capability level",
                        (caps.capabilityLevel ?: "none") + if (caps.attachPort) " · watchpoints ready" else " · watchpoints need 1.2",
                    )
                    KeyValue("Turbo engines", caps.turboEngines?.let { "0x" + hexOf(it.toLong()).uppercase() } ?: "none")
                }
                is ConnectionState.Reconnecting -> KeyValue("State", "Reconnecting ${st.attempt}/${st.maxAttempts}: ${st.reason}")
                is ConnectionState.Failed -> KeyValue("State", "Connection lost: ${st.message}")
                is ConnectionState.Connecting -> KeyValue("State", "Connecting…")
                ConnectionState.Disconnected -> KeyValue("State", "Not connected")
            }
            tick.let { _ ->
                val t = vm.traffic()
                KeyValue("Traffic", "in ${bytes(t.bytesIn)} · out ${bytes(t.bytesOut)}", mono = true)
                KeyValue("Idle", "${vm.idleMs() / 1000} s")
                KeyValue("Reconnects", vm.reconnects().toString())
                vm.link()?.let { KeyValue("Measured link", "RTT %.1f ms · %.1f MiB/s".fmt(it.rttMs, it.bytesPerSecond / 1048576.0)) }
            }
        }
        SectionCard("Latency test") {
            Text("Sends 5 version requests (no game memory is read).", style = MaterialTheme.typography.bodySmall)
            Button(onClick = vm::runPing, enabled = connection is ConnectionState.Connected && !pinging, modifier = Modifier.testTag("pingTest")) { Text("Run") }
            if (pinging) LinearProgressIndicator()
            ping?.let { p ->
                if (p.samples.isEmpty()) Text("No reply (${p.failures} failed).", color = MaterialTheme.colorScheme.error)
                else Text(
                    "min %.1f · avg %.1f · max %.1f ms · jitter %.1f ms".fmt(p.minMs, p.avgMs, p.maxMs, p.jitterMs ?: 0.0) +
                        if (p.failures > 0) " · ${p.failures} failed" else "",
                    fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("pingResult"),
                )
                p.avgMs?.let { if (it > 50) WarningBanner("High latency: use 5 GHz Wi-Fi or Ethernet on the PS4; Turbo Scan keeps scans on the console and is least affected.") }
            }
        }
        SectionCard("Game process") {
            Text("Checks whether the selected game is running by sampling its memory twice (read-only).", style = MaterialTheme.typography.bodySmall)
            Button(onClick = vm::checkActivity, enabled = connection is ConnectionState.Connected && selected?.exited == false, modifier = Modifier.testTag("activityCheck")) { Text("Check game activity") }
            activity?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("activityResult")) }
            val ng = (connection as? ConnectionState.Connected)?.info?.capabilities?.isNg == true
            if (still && ng) androidx.compose.material3.OutlinedButton(onClick = { confirmResume = true }) { Text("Resume process (SIGCONT)") }
        }
        SectionCard("Recent warnings and errors") {
            val recent = lines.filter { it.event.level >= EventLevel.WARN }.takeLast(15)
            if (recent.isEmpty()) Text("None.", style = MaterialTheme.typography.bodySmall)
            recent.forEach { Text(it.format(), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
            Text("Full log: Settings → Export (JSON Lines).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.material3.OutlinedButton(onClick = { saveReport("smartcheat-diagnostics.txt") }) { Text("Export diagnostic report") }
        }
    }
    if (confirmResume) com.ps4smartcheat.app.ui.components.ConfirmDialog(
        "Resume the process?",
        "Sends SIGCONT to ${selected?.name} (pid ${selected?.pid}). This only continues a process that was stopped; it does nothing to a running one.",
        "Resume", { confirmResume = false; vm.resumeProcess() }, { confirmResume = false },
    )
}
