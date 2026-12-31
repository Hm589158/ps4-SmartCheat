package com.ps4smartcheat.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.ps4smartcheat.app.ui.components.LocalOpenTool
import com.ps4smartcheat.app.ui.screens.AddressesScreen
import com.ps4smartcheat.app.ui.screens.CheatsScreen
import com.ps4smartcheat.app.ui.screens.CodeScreen
import com.ps4smartcheat.app.ui.screens.ConnectionScreen
import com.ps4smartcheat.app.ui.screens.DebuggerScreen
import com.ps4smartcheat.app.ui.screens.DiagnosticsScreen
import com.ps4smartcheat.app.ui.screens.EditorScreen
import com.ps4smartcheat.app.ui.screens.HelpScreen
import com.ps4smartcheat.app.ui.screens.HexViewerScreen
import com.ps4smartcheat.app.ui.screens.InjectScreen
import com.ps4smartcheat.app.ui.screens.PatternSearchScreen
import com.ps4smartcheat.app.ui.screens.PointerScanScreen
import com.ps4smartcheat.app.ui.screens.ProcessesScreen
import com.ps4smartcheat.app.ui.screens.ScannerScreen
import com.ps4smartcheat.app.ui.screens.SettingsScreen
import com.ps4smartcheat.app.ui.screens.WatchScreen
import com.ps4smartcheat.app.ui.tabs.TabCountButton
import com.ps4smartcheat.app.ui.tabs.TabOverview
import com.ps4smartcheat.app.ui.tabs.TabStrip
import com.ps4smartcheat.app.ui.tabs.ToolLauncher
import com.ps4smartcheat.core.backend.ConnectionState
import com.ps4smartcheat.core.tabs.TabSpec
import com.ps4smartcheat.core.tabs.Tool
import com.ps4smartcheat.core.tabs.ToolArgs
import com.ps4smartcheat.app.platform.BackHandler
import com.ps4smartcheat.app.data.AppContainer

/** The whole app: theme, tabs and tools. [onLeave] is called when "back" has nothing left to go back to. */
@Composable
fun SmartCheatRoot(container: AppContainer, onLeave: () -> Unit = {}) {
    CompositionLocalProvider(LocalAppContainer provides container) {
        val settings by container.settings.settings.collectAsStateWithLifecycle()
        SmartCheatTheme(settings.theme) { AppRoot(onLeave) }
    }
}

/** What the content area shows besides the active tab. */
private enum class Page { TAB, NEW_TAB, OVERVIEW }

/**
 * The app window, organised like a browser: a toolbar, a strip of tool tabs, and the active tab's tool. Tools open in
 * their own tab (a single-instance tool such as the scanner is switched to instead); every tab keeps its state and view
 * models while another tab is shown, and all tabs share the app's one PS4 connection and selected process.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppRoot(onLeave: () -> Unit) {
    val container = appContainer()
    val tabs = container.tabs
    val list by tabs.tabs.collectAsStateWithLifecycle()
    val activeId by tabs.activeId.collectAsStateWithLifecycle()
    val active = list.firstOrNull { it.id == activeId } ?: list.first()
    val connection by container.backend.state.collectAsStateWithLifecycle()
    val selected by container.selectedProcess.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var page by rememberSaveable { mutableStateOf(Page.TAB) }
    val holder = rememberSaveableStateHolder()
    val open: (Tool, ToolArgs) -> Unit = { tool, args -> page = Page.TAB; tabs.open(tool, args) }

    LaunchedEffect(Unit) {
        container.log.messages.collect { snackbar.showSnackbar(it) }
    }
    // After an unexpected close: say so once, with the way to the report (it stays on the phone).
    LaunchedEffect(Unit) {
        if (container.crashes.last() != null) {
            val r = snackbar.showSnackbar(
                "The app closed unexpectedly last time. The report is in Diagnostics.",
                actionLabel = "Open", duration = androidx.compose.material3.SnackbarDuration.Long,
            )
            if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) open(Tool.DIAGNOSTICS, ToolArgs())
        }
    }
    // Forget the saved UI state of closed tabs (their view models are cleared by the tab manager).
    val known = remember { mutableSetOf<String>() }
    LaunchedEffect(list) {
        val ids = list.map { it.id }.toSet()
        (known - ids).forEach { holder.removeState(it) }
        known.clear(); known.addAll(ids)
    }
    // Back: leave the new-tab page / overview, else return to the tab used before; else leave the app.
    BackHandler {
        when {
            page != Page.TAB -> page = Page.TAB
            !tabs.back() -> onLeave()
        }
    }

    // The keyboard takes its space from the bottom, so the toolbar and the tabs stay where they are and the text field in
    // use is scrolled into view. On a phone held sideways only the tool itself still fits above the keyboard.
    val density = LocalDensity.current
    val typing = WindowInsets.ime.getBottom(density) > 0
    val cramped = typing && with(density) { LocalWindowInfo.current.containerSize.height.toDp() } < 480.dp
    Scaffold(
        modifier = Modifier.background(MaterialTheme.colorScheme.background).imePadding(),
        topBar = {
            if (!cramped) Column {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                when (page) { Page.TAB -> active.tool.title; Page.NEW_TAB -> "New tab"; Page.OVERVIEW -> "Tabs" },
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            ConnectionLine(connection, selected)
                        }
                    },
                    actions = {
                        // Every tool is on the new-tab page (+); only Settings and the tab counter stay here.
                        val tool = active.tool.takeIf { page == Page.TAB }
                        if (tool != Tool.SETTINGS) {
                            IconButton(onClick = { open(Tool.SETTINGS, ToolArgs()) }) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
                        }
                        TabCountButton(list.size) { page = if (page == Page.OVERVIEW) Page.TAB else Page.OVERVIEW }
                    },
                )
                TabStrip(
                    tabs = list,
                    activeId = if (page == Page.TAB) active.id else "",
                    onSelect = { page = Page.TAB; tabs.focus(it) },
                    onClose = { tabs.close(it) },
                    onMoveTo = { id, i -> tabs.moveTo(id, i) },
                    onDuplicate = { page = Page.TAB; tabs.duplicate(it) },
                    onCloseOthers = { page = Page.TAB; tabs.closeOthers(it) },
                    onNewTab = { page = Page.NEW_TAB },
                )
                HorizontalDivider()
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.fillMaxWidth().widthIn(max = 900.dp).fillMaxSize().testTag("tabContent")) {
                when (page) {
                    Page.NEW_TAB -> ToolLauncher(
                        openTools = list.map { it.tool }.toSet(),
                        onOpen = { t -> page = Page.TAB; tabs.open(t, ToolArgs(), reuse = false) },
                        onCancel = { page = Page.TAB },
                    )
                    Page.OVERVIEW -> TabOverview(
                        tabs = list,
                        activeId = active.id,
                        onSelect = { page = Page.TAB; tabs.focus(it) },
                        onClose = { tabs.close(it) },
                        onMove = { id, d -> tabs.move(id, d) },
                        onNewTab = { page = Page.NEW_TAB },
                        onCloseOthers = { tabs.closeOthers(it) },
                    )
                    Page.TAB -> key(active.id) {
                        val owner = remember(active.id) { container.tabStores.owner(active.id) }
                        holder.SaveableStateProvider(active.id) {
                            CompositionLocalProvider(LocalViewModelStoreOwner provides owner, LocalOpenTool provides { t -> open(t, ToolArgs()) }) {
                                ToolScreen(active, open)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Connection state under the title: a coloured dot (green connected, amber in progress, red lost) and the details. */
@Composable
private fun ConnectionLine(connection: ConnectionState, selected: com.ps4smartcheat.app.data.SelectedProcess?) {
    val cs = MaterialTheme.colorScheme
    val (dot, text) = when (connection) {
        is ConnectionState.Connected -> Color(0xFF3FB950) to connection.info.host +
            (selected?.let { " · ${it.name} (${it.pid})" + if (it.exited) " — exited" else "" } ?: " · no game selected")
        is ConnectionState.Connecting -> Color(0xFFD29922) to "Connecting…"
        is ConnectionState.Reconnecting -> Color(0xFFD29922) to "Reconnecting ${connection.attempt}/${connection.maxAttempts}…"
        is ConnectionState.Failed -> cs.error to "Connection lost"
        ConnectionState.Disconnected -> cs.outline to "Not connected"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(if (selected?.exited == true) Color(0xFFD29922) else dot, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("connectionLine"))
    }
}

/** The tool of one tab. Links to other tools ("view memory", "disassemble"…) open them in a tab. */
@Composable
private fun ToolScreen(tab: TabSpec, open: (Tool, ToolArgs) -> Unit) {
    val a = tab.args
    val at = { tool: Tool -> { address: Long -> open(tool, ToolArgs(address = address)) } }
    when (tab.tool) {
        Tool.CONNECT -> ConnectionScreen(onConnected = { open(Tool.PROCESSES, ToolArgs()) })
        Tool.PROCESSES -> ProcessesScreen(onOpenScanner = { open(Tool.SCANNER, ToolArgs()) })
        Tool.SCANNER -> ScannerScreen(
            onEdit = { address, type -> open(Tool.EDITOR, ToolArgs(address = address, type = type)) },
            onPatternSearch = { open(Tool.PATTERN, ToolArgs()) },
        )
        Tool.ADDRESSES -> AddressesScreen(
            onEdit = { address, type -> open(Tool.EDITOR, ToolArgs(address = address, type = type)) },
            onViewMemory = at(Tool.HEX),
            onPointerScan = { address, type -> open(Tool.POINTER, ToolArgs(address = address, type = type)) },
            onWatch = { address, size, writes -> open(Tool.WATCH, ToolArgs(address = address, size = size, writes = writes)) },
        )
        Tool.CHEATS -> CheatsScreen()
        Tool.EDITOR -> EditorScreen(a.address, a.type, onViewMemory = at(Tool.HEX))
        Tool.HEX -> HexViewerScreen(
            a.address,
            onOpenEditor = { address -> open(Tool.EDITOR, ToolArgs(address = address)) },
            onDisassemble = at(Tool.CODE),
        )
        Tool.CODE -> CodeScreen(
            a.address,
            onViewMemory = at(Tool.HEX),
            onWatch = { address, size, writes -> open(Tool.WATCH, ToolArgs(address = address, size = size, writes = writes)) },
            onInject = at(Tool.INJECT),
            onDebug = at(Tool.DEBUGGER),
        )
        Tool.INJECT -> InjectScreen(a.address, onOpenCode = at(Tool.CODE))
        Tool.WATCH -> WatchScreen(a.address, a.size, a.writes, onOpenCode = at(Tool.CODE))
        Tool.DEBUGGER -> DebuggerScreen(a.address, onOpenCode = at(Tool.CODE))
        Tool.POINTER -> PointerScanScreen(a.address, a.type)
        Tool.PATTERN -> PatternSearchScreen(onOpen = at(Tool.HEX))
        Tool.SETTINGS -> SettingsScreen(onDiagnostics = { open(Tool.DIAGNOSTICS, ToolArgs()) }, onHelp = { open(Tool.HELP, ToolArgs()) })
        Tool.DIAGNOSTICS -> DiagnosticsScreen()
        Tool.HELP -> HelpScreen()
    }
}
