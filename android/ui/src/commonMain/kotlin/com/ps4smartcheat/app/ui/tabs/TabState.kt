package com.ps4smartcheat.app.ui.tabs

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import com.ps4smartcheat.app.platform.Preferences
import com.ps4smartcheat.core.tabs.TabSpec
import com.ps4smartcheat.core.tabs.Tool
import com.ps4smartcheat.core.tabs.ToolArgs
import com.ps4smartcheat.platform.Lock
import com.ps4smartcheat.platform.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Remembers the open tabs (tool, order, active tab) across app restarts, but not their arguments: addresses belong to
 * the game session they were opened in, and after an app restart the game may be another one or have restarted (a
 * restored Code cave tab at an old address would read, and offer to build at, whatever is there now). The tool comes
 * back empty. A tool's work (scan results, a running watch…) lives in its view model and app-wide state.
 */
class TabStore(private val prefs: Preferences) {
    fun load(): Pair<List<TabSpec>, String?> = try {
        val root = Json.parseToJsonElement(prefs.getString(KEY, null) ?: "{\"tabs\":[]}").jsonObject
        val list = root.getValue("tabs").jsonArray.mapNotNull { e ->
            val o = e.jsonObject
            val tool = Tool.entries.firstOrNull { it.name == o["tool"]?.jsonPrimitive?.content } ?: return@mapNotNull null
            TabSpec(o.getValue("id").jsonPrimitive.content, tool, ToolArgs())
        }.distinctBy { it.id }
        list to root["active"]?.jsonPrimitive?.content?.ifBlank { null }
    } catch (e: Exception) {
        emptyList<TabSpec>() to null // unreadable: start with the default tabs
    }

    fun save(tabs: List<TabSpec>, active: String?) {
        val list = JsonArray(tabs.map { t -> buildJsonObject { put("id", t.id); put("tool", t.tool.name) } })
        prefs.putString(KEY, buildJsonObject { put("tabs", list); put("active", active ?: "") }.toString())
    }

    private companion object { const val KEY = "tabs-v1" }
}

/**
 * One [ViewModelStore] per tab, kept for the life of the app process (also across screen rotation), so a tab's view
 * models survive switching to other tabs. Cleared when the tab is closed.
 */
class TabViewModelStores {
    private val lock = Lock()
    private val stores = HashMap<String, ViewModelStore>()

    fun owner(id: String): ViewModelStoreOwner {
        val store = lock.withLock { stores.getOrPut(id) { ViewModelStore() } }
        return object : ViewModelStoreOwner { override val viewModelStore: ViewModelStore = store }
    }

    /** Clears the tab's view models (their onCleared runs: e.g. a watch session is released). */
    fun clear(id: String) { lock.withLock { stores.remove(id) }?.clear() }
}
