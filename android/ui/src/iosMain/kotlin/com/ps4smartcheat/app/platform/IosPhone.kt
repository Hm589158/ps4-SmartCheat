@file:OptIn(ExperimentalForeignApi::class, ExperimentalComposeUiApi::class)

package com.ps4smartcheat.app.platform

import com.ps4smartcheat.app.ui.components.ExactText
import platform.UIKit.UIKeyboardTypeNumbersAndPunctuation
import androidx.compose.ui.text.input.PlatformImeOptions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import com.ps4smartcheat.platform.createDirectories
import com.ps4smartcheat.platform.delete
import com.ps4smartcheat.platform.fileSize
import com.ps4smartcheat.platform.ioDispatcher
import com.ps4smartcheat.platform.outputStream
import com.ps4smartcheat.platform.readText
import com.ps4smartcheat.platform.temporaryDirectory
import com.ps4smartcheat.platform.use
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSBundle
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSNumber
import platform.Foundation.NSSearchPathDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIPasteboard
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UniformTypeIdentifiers.UTTypeData
import platform.UniformTypeIdentifiers.UTTypeJSON
import platform.UniformTypeIdentifiers.UTTypeText
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.coroutines.resume

/** [Phone] on iPhone and iPad. */
class IosPhone : Phone {
    override val version: String =
        NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "development"
    override val filesDir: Path = directory(NSApplicationSupportDirectory)
    override val cacheDir: Path = directory(NSCachesDirectory)

    /** iOS suspends an app a few seconds after it leaves the screen, and its sockets with it. */
    override val runsInBackground: Boolean get() = false

    /** iOS asks for this permission at the first connection, which it blocks until the question is answered. */
    override val unreachableHint: String =
        "On iPhone: allow SmartCheat to use the local network (iOS asks once; later in Settings → Privacy & Security → " +
            "Local Network), then connect again."

    override fun preferences(name: String): Preferences = IosPreferences(name)

    override fun copyText(label: String, text: String): Boolean {
        UIPasteboard.generalPasteboard.string = text
        return true
    }

    /** The screen stays on while connected: when it goes dark, iOS suspends the app and the link is lost. */
    override fun onConnected(address: String) = keepScreenOn(true)
    override fun onDisconnected() = keepScreenOn(false)

    private fun keepScreenOn(on: Boolean) = dispatch_async(dispatch_get_main_queue()) {
        UIApplication.sharedApplication.idleTimerDisabled = on
    }

    private fun directory(kind: NSSearchPathDirectory): Path =
        (NSSearchPathForDirectoriesInDomains(kind, NSUserDomainMask, true).first() as String).toPath().also { it.createDirectories() }
}

private class IosPreferences(private val name: String) : Preferences {
    private val store = NSUserDefaults.standardUserDefaults
    private fun key(k: String) = "$name.$k"

    override fun getString(key: String, default: String?): String? = store.stringForKey(key(key)) ?: default
    override fun getInt(key: String, default: Int): Int = (store.objectForKey(key(key)) as? NSNumber)?.intValue ?: default
    override fun getBoolean(key: String, default: Boolean): Boolean = (store.objectForKey(key(key)) as? NSNumber)?.boolValue ?: default
    override fun putString(key: String, value: String) = store.setObject(value, key(key))
    override fun putInt(key: String, value: Int) = store.setInteger(value.toLong(), key(key))
    override fun putBoolean(key: String, value: Boolean) = store.setBool(value, key(key))
}

/** The view controller on top, where a system dialog can be shown. */
private fun topViewController(): UIViewController? {
    val windows = UIApplication.sharedApplication.windows.filterIsInstance<UIWindow>()
    var top = (windows.firstOrNull { it.isKeyWindow() } ?: windows.firstOrNull())?.rootViewController
    while (true) top = top?.presentedViewController ?: return top
}

/** UIKit keeps its delegates weakly; this one lives here until the dialog closes. */
private var openPicker: PickerDelegate? = null

private class PickerDelegate(private val onDone: (NSURL?) -> Unit) : NSObject(), UIDocumentPickerDelegateProtocol {
    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) = finish(didPickDocumentsAtURLs.firstOrNull() as? NSURL)
    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = finish(null)
    private fun finish(url: NSURL?) {
        openPicker = null
        onDone(url)
    }
}

private fun show(picker: UIDocumentPickerViewController, onDone: (NSURL?) -> Unit) {
    val top = topViewController() ?: return onDone(null)
    val delegate = PickerDelegate(onDone)
    openPicker = delegate
    picker.delegate = delegate
    top.presentViewController(picker, animated = true, completion = null)
}

/** iOS exports a finished file: the text is written to a temporary one first, then the system asks where to put it. */
private class ExportedFile(private val name: String) : TextFile {
    override suspend fun write(content: (Appendable) -> Unit): Boolean {
        val file = temporaryDirectory / "export" / name.replace('/', '_')
        withContext(ioDispatcher) {
            file.parent!!.createDirectories()
            val out = Utf8Appendable(file)
            out.use(content)
        }
        try {
            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { c ->
                    show(UIDocumentPickerViewController(forExportingURLs = listOf(NSURL.fileURLWithPath(file.toString())), asCopy = true)) { c.resume(it != null) }
                }
            }
        } finally {
            file.delete()
        }
    }

    override suspend fun read(maxBytes: Int): String = throw UnsupportedOperationException()
}

private class PickedFile(private val file: Path) : TextFile {
    override suspend fun write(content: (Appendable) -> Unit): Boolean = throw UnsupportedOperationException()
    override suspend fun read(maxBytes: Int): String = withContext(ioDispatcher) {
        try {
            require(file.fileSize() <= maxBytes) { "The file is too large" }
            file.readText()
        } finally {
            file.delete() // the system's copy for this app
        }
    }
}

/** Collects text and writes it to [file] in blocks. */
private class Utf8Appendable(file: Path) : Appendable {
    private val out = file.outputStream()
    private val text = StringBuilder()

    override fun append(value: Char): Appendable = apply { text.append(value); flushIfLarge() }
    override fun append(value: CharSequence?): Appendable = apply { text.append(value); flushIfLarge() }
    override fun append(value: CharSequence?, startIndex: Int, endIndex: Int): Appendable = apply { text.append(value, startIndex, endIndex); flushIfLarge() }

    private fun flushIfLarge() {
        // Never between the two halves of a surrogate pair.
        if (text.length >= 64 * 1024 && !text.last().isHighSurrogate()) flush()
    }

    private fun flush() {
        out.write(text.toString().encodeToByteArray())
        text.clear()
    }

    fun use(content: (Appendable) -> Unit) = out.use { content(this); flush() }
}

@Composable
actual fun rememberSaveFile(mimeType: String, onPicked: (TextFile) -> Unit): (suggestedName: String) -> Unit {
    val picked = rememberUpdatedState(onPicked)
    return { name -> picked.value(ExportedFile(name)) }
}

@Composable
actual fun rememberOpenFile(onPicked: (TextFile) -> Unit): () -> Unit {
    val picked = rememberUpdatedState(onPicked)
    return {
        show(UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeJSON, UTTypeText, UTTypeData), asCopy = true)) { url ->
            url?.path?.let { picked.value(PickedFile(it.toPath())) }
        }
    }
}

@Composable
actual fun BackHandler(enabled: Boolean, onBack: () -> Unit) = androidx.compose.ui.backhandler.BackHandler(enabled, onBack)

/** The decimal pad of an iPhone has no minus and, depending on the region, a comma. This one has digits, signs and a key for letters. */
actual fun valueKeyboard(float: Boolean): KeyboardOptions =
    ExactText.copy(platformImeOptions = PlatformImeOptions { keyboardType(UIKeyboardTypeNumbersAndPunctuation) })
