package com.ps4smartcheat.app.platform

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import okio.Path

/** What the shared app needs from the phone it runs on. One implementation for Android, one for iOS. */
interface Phone {
    /** Version shown in Settings and written into reports, e.g. "1.0.19 (release)". */
    val version: String
    /** Private files that stay: cheats, address lists, saved results. */
    val filesDir: Path
    /** Private files the system may delete. */
    val cacheDir: Path

    fun preferences(name: String): Preferences

    /** Puts [text] on the clipboard. Returns false when that is not possible. */
    fun copyText(label: String, text: String): Boolean

    /**
     * True when the connection survives leaving the app (Android's foreground service). False when the system stops the
     * app a few seconds later (iOS): the app then cleans up in time, see `AppContainer.onAppBackground`.
     */
    val runsInBackground: Boolean

    /** What to check on this phone when the PS4 cannot be reached at all, or null when nothing on the phone blocks it. */
    val unreachableHint: String? get() = null

    /** Connected to [address]: keep the link alive as far as the system allows. */
    fun onConnected(address: String)
    fun onDisconnected()
}

/** Small named key-value store. */
interface Preferences {
    fun getString(key: String, default: String?): String?
    fun getInt(key: String, default: Int): Int
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putString(key: String, value: String)
    fun putInt(key: String, value: Int)
    fun putBoolean(key: String, value: Boolean)
}

/** A text file the user picked. */
interface TextFile {
    /** Replaces the content; [content] runs on a background thread. False when the user cancelled after all. */
    suspend fun write(content: (Appendable) -> Unit): Boolean

    /** The content as UTF-8; fails when the file is larger than [maxBytes]. */
    suspend fun read(maxBytes: Int): String
}

suspend fun TextFile.write(text: String): Boolean = write { it.append(text) }

/** Asks where to save a file. The result starts the dialog with a suggested name; [onPicked] is not called on cancel. */
@Composable
expect fun rememberSaveFile(mimeType: String, onPicked: (TextFile) -> Unit): (suggestedName: String) -> Unit

/** Asks for a text or JSON file to open. */
@Composable
expect fun rememberOpenFile(onPicked: (TextFile) -> Unit): () -> Unit

/** The system's "back" (button or gesture) while [enabled]. */
@Composable
expect fun BackHandler(enabled: Boolean = true, onBack: () -> Unit)

/** The keyboard for a value of the game: digits with sign and decimal point for a [float], also letters (0x…) otherwise. */
expect fun valueKeyboard(float: Boolean): KeyboardOptions
