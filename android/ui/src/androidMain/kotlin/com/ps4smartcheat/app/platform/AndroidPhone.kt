package com.ps4smartcheat.app.platform

import com.ps4smartcheat.app.ui.components.ExactText
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Path
import okio.Path.Companion.toOkioPath
import java.io.ByteArrayOutputStream

/** [Phone] on Android; the application adds its version and the connection service. */
abstract class AndroidPhone(private val context: Context) : Phone {
    override val filesDir: Path = context.filesDir.toOkioPath()
    override val cacheDir: Path = context.cacheDir.toOkioPath()
    override val runsInBackground: Boolean get() = true

    override fun preferences(name: String): Preferences = AndroidPreferences(context.getSharedPreferences(name, Context.MODE_PRIVATE))

    override fun copyText(label: String, text: String): Boolean {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return false
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        return true
    }
}

private class AndroidPreferences(private val prefs: SharedPreferences) : Preferences {
    override fun getString(key: String, default: String?): String? = prefs.getString(key, default)
    override fun getInt(key: String, default: Int): Int = prefs.getInt(key, default)
    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)
    override fun putString(key: String, value: String) = prefs.edit().putString(key, value).apply()
    override fun putInt(key: String, value: Int) = prefs.edit().putInt(key, value).apply()
    override fun putBoolean(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()
}

private class UriTextFile(private val resolver: ContentResolver, private val uri: Uri) : TextFile {
    override suspend fun write(content: (Appendable) -> Unit): Boolean = withContext(Dispatchers.IO) {
        resolver.openOutputStream(uri, "wt")!!.bufferedWriter().use(content)
        true
    }

    override suspend fun read(maxBytes: Int): String = withContext(Dispatchers.IO) {
        resolver.openInputStream(uri)!!.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                require(out.size() <= maxBytes) { "The file is too large" }
            }
            out.toString("UTF-8")
        }
    }
}

@Composable
actual fun rememberSaveFile(mimeType: String, onPicked: (TextFile) -> Unit): (suggestedName: String) -> Unit {
    val resolver = LocalContext.current.contentResolver
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mimeType)) { uri ->
        if (uri != null) onPicked(UriTextFile(resolver, uri))
    }
    return { name -> launcher.launch(name) }
}

@Composable
actual fun rememberOpenFile(onPicked: (TextFile) -> Unit): () -> Unit {
    val resolver = LocalContext.current.contentResolver
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPicked(UriTextFile(resolver, uri))
    }
    return { launcher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
}

@Composable
actual fun BackHandler(enabled: Boolean, onBack: () -> Unit) = androidx.activity.compose.BackHandler(enabled, onBack)

actual fun valueKeyboard(float: Boolean): KeyboardOptions = if (float) KeyboardOptions(keyboardType = KeyboardType.Decimal) else ExactText
