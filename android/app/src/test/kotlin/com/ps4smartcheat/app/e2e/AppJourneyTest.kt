package com.ps4smartcheat.app.e2e

import android.content.ClipboardManager
import android.os.Looper
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runAndroidComposeUiTest
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.ps4smartcheat.app.MainActivity
import com.ps4smartcheat.app.SmartCheatApp
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The journeys through the real Android app (Robolectric). Every step saves a screenshot to
 * app/build/outputs/roborazzi/ (uploaded by CI) so the UI can be reviewed.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppJourneyTest : AppJourneys() {
    private lateinit var android: AndroidComposeUiTest<MainActivity>
    private val activity get() = android.activity!!

    override fun launch(tablet: Boolean, body: () -> Unit) = runAndroidComposeUiTest<MainActivity> {
        android = this
        compose = this
        container = (activity!!.application as SmartCheatApp).container
        body()
    }

    override fun capture(name: String, raw: Boolean) {
        File(OUT).mkdirs()
        if (raw) captureScreenRoboImage("$OUT/$name.png") else compose.onRoot().captureRoboImage("$OUT/$name.png")
    }

    override fun back() = compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }

    /** Robolectric runs the main thread's queue only when asked to. */
    override fun letMainThreadWork() = shadowOf(Looper.getMainLooper()).idle()

    override fun clipboard(): String =
        activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()

    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    @Test override fun tabletLayoutShowsTabsAndWideContent() = super.tabletLayoutShowsTabsAndWideContent()

    /** Stacks of app, mock and coroutine threads while the mock server is still running (diagnoses stalls). */
    override fun dumpThreads() {
        println("E2E thread dump:")
        for ((t, st) in Thread.getAllStackTraces()) {
            val frames = st.take(25)
            if (frames.none { it.className.contains("ps4smartcheat") || it.className.contains("kotlinx.coroutines.sync") }) continue
            println("  thread ${t.name} (${t.state})")
            frames.forEach { println("    at $it") }
        }
    }

    private companion object { const val OUT = "build/outputs/roborazzi" }
}
