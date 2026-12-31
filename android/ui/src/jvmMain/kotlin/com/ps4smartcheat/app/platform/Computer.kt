package com.ps4smartcheat.app.platform

import com.ps4smartcheat.app.ui.components.ExactText
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import com.ps4smartcheat.platform.ConcurrentMap

/** Files the app saves and opens on a computer, where only tests run it. */
object ComputerFiles {
    val saved = ConcurrentMap<String, String>()
    var toOpen: String? = null
}

@Composable
actual fun rememberSaveFile(mimeType: String, onPicked: (TextFile) -> Unit): (suggestedName: String) -> Unit = { name ->
    onPicked(object : TextFile {
        override suspend fun write(content: (Appendable) -> Unit): Boolean { ComputerFiles.saved[name] = buildString(content); return true }
        override suspend fun read(maxBytes: Int): String = throw UnsupportedOperationException()
    })
}

@Composable
actual fun rememberOpenFile(onPicked: (TextFile) -> Unit): () -> Unit = {
    ComputerFiles.toOpen?.let { text ->
        onPicked(object : TextFile {
            override suspend fun write(content: (Appendable) -> Unit): Boolean = throw UnsupportedOperationException()
            override suspend fun read(maxBytes: Int): String = text
        })
    }
}

@Composable
actual fun BackHandler(enabled: Boolean, onBack: () -> Unit) {}

actual fun valueKeyboard(float: Boolean): KeyboardOptions = if (float) KeyboardOptions(keyboardType = KeyboardType.Decimal) else ExactText
