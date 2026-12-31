package com.ps4smartcheat.app.e2e

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ps4smartcheat.app.data.AppContainer
import com.ps4smartcheat.core.tabs.Tool
import com.ps4smartcheat.core.util.Address
import com.ps4smartcheat.mockserver.DemoGame
import com.ps4smartcheat.app.platform.Phone
import com.ps4smartcheat.app.platform.Preferences
import com.ps4smartcheat.app.ui.SmartCheatRoot
import com.ps4smartcheat.platform.ConcurrentMap
import com.ps4smartcheat.platform.createDirectories
import com.ps4smartcheat.platform.fileSystem
import com.ps4smartcheat.platform.randomId
import com.ps4smartcheat.platform.temporaryDirectory
import com.ps4smartcheat.platform.writeBytes
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.Path
import org.jetbrains.skia.Image
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The journeys with the renderer of the iOS app, without a window: on the iOS simulator and, faster to run while
 * working on the app, on a computer. The app is the shared one ([SmartCheatRoot]); the phone below it is [TestPhone].
 */
@OptIn(ExperimentalTestApi::class)
abstract class SkiaJourneys(private val screenshots: Path?, private val phone: Size = Size(786f, 1704f)) : AppJourneys() { // iPhone 15
    private lateinit var skia: SkikoComposeUiTest

    override fun launch(tablet: Boolean, body: () -> Unit) {
        val dir = temporaryDirectory / "journey-${randomId()}"
        val size = if (tablet) Size(2360f, 1640f) else phone // iPad Air
        runSkikoComposeUiTest(size, Density(2f)) {
            skia = this
            compose = this
            container = AppContainer(TestPhone(dir))
            val screen = runOnUiThread { OpenScreen() }
            setContent { CompositionLocalProvider(LocalLifecycleOwner provides screen) { SmartCheatRoot(container) } }
            try {
                body()
            } finally {
                runBlocking { container.backend.disconnect() }
                container.appScope.cancel()
                fileSystem.deleteRecursively(dir)
            }
        }
    }

    override fun capture(name: String, raw: Boolean) {
        val file = (screenshots ?: return) / "$name.png"
        screenshots.createDirectories()
        file.writeBytes(Image.makeFromBitmap(skia.captureToImage().asSkiaBitmap()).encodeToData()!!.bytes)
    }

    /** The phone's back gesture is not part of this scene; what it does is `TabManager.back`. */
    override fun back() { container.tabs.back() }

    override fun clipboard(): String = (container.phone as TestPhone).clipboard!!

    /** iOS stops the app soon after it leaves the screen: frozen values are released and the game is let go before. */
    @Test fun leavingTheAppReleasesTheGame() = journey {
        connect()
        waitText("eboot.bin (77)")
        val coins = Address.format(DemoGame.COINS_ADDRESS)

        step("freeze a value")
        tab("Addresses")
        press("addManual")
        waitTag("watchAddress")
        tag("watchAddress").performTextInput(coins)
        press("watchAdd")
        waitTag("watchValue-$COINS_LABEL")
        compose.onAllNodesWithText(COINS_LABEL)[0].performClick()
        waitTag("freeze-$COINS_LABEL")
        press("freeze-$COINS_LABEL")
        waitUntil(20_000) { container.freezer.frozen.value.isNotEmpty() }

        step("arm a watchpoint")
        tab(Tool.WATCH.label)
        waitTag("wpAddress")
        waitTag("keepAppOpen")
        tag("wpAddress").performTextInput(coins)
        press("wpStart")
        confirmDialog()
        waitText("Watching")
        waitMock { server.debugAttached }

        step("leave the app")
        val left = container.appScope.launch { container.onAppBackground() }
        waitUntil(20_000) { left.isCompleted }
        assertEquals(false, server.debugAttached || server.gamePaused)
        assertTrue(container.freezer.frozen.value.isEmpty())

        step("return")
        container.onAppForeground()
        waitText("debugger detached")
        waitText("eboot.bin (77)")
        shot("70_returned_to_the_app")
    }
}

/** The app is on the screen (in the app itself its view controller says so). */
private class OpenScreen : LifecycleOwner {
    override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
}

/** A phone without a system around it: files below [dir], preferences and clipboard in memory. */
class TestPhone(dir: Path) : Phone {
    override val version: String get() = "test"
    override val filesDir: Path = (dir / "files").also { it.createDirectories() }
    override val cacheDir: Path = (dir / "cache").also { it.createDirectories() }
    override val runsInBackground: Boolean get() = false
    var clipboard: String? = null
        private set

    override fun preferences(name: String): Preferences = MemoryPreferences()
    override fun copyText(label: String, text: String): Boolean { clipboard = text; return true }
    override fun onConnected(address: String) {}
    override fun onDisconnected() {}
}

private class MemoryPreferences : Preferences {
    private val values = ConcurrentMap<String, Any>()
    override fun getString(key: String, default: String?): String? = values[key] as? String ?: default
    override fun getInt(key: String, default: Int): Int = values[key] as? Int ?: default
    override fun getBoolean(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
    override fun putString(key: String, value: String) { values[key] = value }
    override fun putInt(key: String, value: Int) { values[key] = value }
    override fun putBoolean(key: String, value: Boolean) { values[key] = value }
}
