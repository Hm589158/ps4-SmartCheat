package com.ps4smartcheat.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.StateFlow
import kotlin.reflect.KProperty

/**
 * The text of an input field that a view model keeps in [source] and changes with [store]:
 * `var host by typedText(vm.host, vm::setHost)`.
 *
 * What is typed shows at once. Collecting [source] alone brings it back a moment later, and a frame drawn in between
 * puts the old text into the field: letters typed fast get lost or deleted ones return.
 */
@Composable
fun typedText(source: StateFlow<String>, store: (String) -> Unit): TypedText {
    val text = remember(source) { TypedText(source, store) }
    LaunchedEffect(text) { text.follow() }
    return text
}

@Stable
class TypedText internal constructor(private val source: StateFlow<String>, private val store: (String) -> Unit) {
    private var shown by mutableStateOf(source.value)

    operator fun getValue(thisRef: Any?, property: KProperty<*>): String = shown

    /** The view model may clean up what was typed (spaces, letters in a number), so its text is the one to show. */
    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: String) {
        store(value)
        shown = source.value
    }

    /** Changes the view model makes itself. The newest text counts: the one delivered may be older than what is typed. */
    internal suspend fun follow() {
        source.collect { shown = source.value }
    }
}
