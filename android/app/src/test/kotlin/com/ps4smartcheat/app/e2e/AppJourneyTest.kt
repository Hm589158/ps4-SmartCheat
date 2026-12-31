package com.ps4smartcheat.app.e2e

import android.content.ClipboardManager
import android.os.Looper
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runAndroidComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.ps4smartcheat.app.MainActivity
import com.ps4smartcheat.app.SmartCheatApp
import com.ps4smartcheat.core.tabs.Tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    /** What the phone tells the app when its keyboard opens ([height] dp) or closes (0). */
    private fun keyboard(height: Int) {
        val px = (height * activity.resources.displayMetrics.density).toInt()
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px))
            .setVisible(WindowInsetsCompat.Type.ime(), height > 0).build()
        compose.runOnUiThread { ViewCompat.dispatchApplyWindowInsets(activity.window.decorView, insets) }
        compose.waitForIdle()
    }

    private fun typeAboveTheKeyboard(screen: Int, keyboard: Int, toolbar: Boolean) {
        tab(Tool.EDITOR.label)
        waitTag("newValue")
        tag("newValue").performScrollTo().performClick()
        val before = tag("newValue").getUnclippedBoundsInRoot()
        keyboard(keyboard)
        shot("71_keyboard_$screen")
        val field = tag("newValue").getUnclippedBoundsInRoot()
        tag("newValue").assertIsFocused()
        assertTrue("field at ${before.top}..${before.bottom}, then ${field.top}..${field.bottom}", field.top >= 0.dp && field.bottom <= (screen - keyboard).dp)
        val tabs = compose.onAllNodesWithTag("tabStrip", useUnmergedTree = true).fetchSemanticsNodes().size
        assertEquals(if (toolbar) 1 else 0, tabs)
        keyboard(0)
        tag("tabStrip").assertIsDisplayed()
    }

    @Test fun theKeyboardLeavesTheFieldAndTheTabsInSight() = journey { typeAboveTheKeyboard(screen = 891, keyboard = 400, toolbar = true) }

    /** Held sideways the toolbar and the tabs make room while the keyboard is open. */
    @Config(qualifiers = "w891dp-h411dp-land-xxhdpi")
    @Test fun theKeyboardLeavesTheFieldInSightOnAPhoneHeldSideways() = journey { typeAboveTheKeyboard(screen = 411, keyboard = 220, toolbar = false) }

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
