package com.ps4smartcheat.app.ui.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType

/** Text that counts as typed, in any language: the keyboard must not correct it (an iPhone does so by default). */
val ExactText = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false)

/** Addresses, bytes, assembly and IDs: like [ExactText], with Latin letters and plain quotes and dashes. */
val CodeText = ExactText.copy(keyboardType = KeyboardType.Ascii)
