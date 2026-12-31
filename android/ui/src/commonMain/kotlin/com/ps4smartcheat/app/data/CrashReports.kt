package com.ps4smartcheat.app.data

import com.ps4smartcheat.platform.TimeStyle
import com.ps4smartcheat.platform.currentTimeMillis
import com.ps4smartcheat.platform.delete
import com.ps4smartcheat.platform.exists
import com.ps4smartcheat.platform.formatLocalTime
import com.ps4smartcheat.platform.onUncaughtError
import com.ps4smartcheat.platform.readText
import com.ps4smartcheat.platform.writeText
import okio.Path

/**
 * Local crash reports: when the app closes because of an unexpected error, the report (time, version, thread, stack
 * trace) is written to the app's private storage before the process ends; Diagnostics shows it at the next start, to
 * copy or share by hand. Nothing is sent anywhere (no telemetry).
 */
class CrashReports(dir: Path, private val version: String) {
    private val file = dir / "last-crash.txt"

    /** Chains in front of the current default handler (which still ends the process). */
    fun install() = onUncaughtError { thread, error -> file.writeText(report(thread, error)) }

    /** The report of the last crash, or null when there is none. */
    fun last(): String? = runCatching { file.takeIf { it.exists() }?.readText()?.ifBlank { null } }.getOrNull()

    fun dismiss() { runCatching { file.delete() } }

    fun report(thread: String, error: Throwable, nowMillis: Long = currentTimeMillis()): String = buildString {
        append("PS4 SmartCheat ").append(version).append(" crashed at ").append(formatLocalTime(nowMillis, TimeStyle.FULL)).append('\n')
        append("Thread: ").append(thread).append('\n')
        // Starts with the kind of error and its message.
        append(error.stackTraceToString().lineSequence().take(MAX_LINES).joinToString("\n"))
    }

    private companion object { const val MAX_LINES = 120 }
}
