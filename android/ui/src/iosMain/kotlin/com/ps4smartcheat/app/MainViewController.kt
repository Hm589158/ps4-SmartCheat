package com.ps4smartcheat.app

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.uikit.OnFocusBehavior
import androidx.compose.ui.window.ComposeUIViewController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ps4smartcheat.app.data.AppContainer
import com.ps4smartcheat.app.data.ThemeMode
import com.ps4smartcheat.app.platform.IosPhone
import com.ps4smartcheat.app.ui.SmartCheatRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow

/** The iOS counterpart of Android's Application class: one container for the whole process. */
private object IosApp {
    val container = AppContainer(IosPhone())

    init {
        observe(UIApplicationDidEnterBackgroundNotification) { leaveScreen() }
        observe(UIApplicationWillEnterForegroundNotification) { container.onAppForeground() }
    }

    private fun observe(name: String?, action: () -> Unit) {
        NSNotificationCenter.defaultCenter.addObserverForName(name, `object` = null, queue = NSOperationQueue.mainQueue) { action() }
    }

    /** iOS stops the app a few seconds from now; asks for the time to let go of the game first. */
    private fun leaveScreen() {
        val app = UIApplication.sharedApplication
        var task = UIBackgroundTaskInvalid
        fun end() {
            if (task == UIBackgroundTaskInvalid) return
            app.endBackgroundTask(task)
            task = UIBackgroundTaskInvalid
        }
        task = app.beginBackgroundTaskWithName("Release the game") { end() }
        container.appScope.launch(Dispatchers.Main) {
            try { container.onAppBackground() } finally { end() }
        }
    }
}

/** The whole app as a view controller; the Swift shell in /ios shows it. */
@Suppress("FunctionName", "unused")
fun MainViewController(): UIViewController = ComposeUIViewController(
    // AppRoot makes room for the keyboard. The default moves the whole window up instead: the toolbar left the screen and
    // the tabs with their close buttons came to lie under the status bar.
    configure = { onFocusBehavior = OnFocusBehavior.DoNothing },
) {
    val container = IosApp.container
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    // The keyboard, the status bar and the file dialogs follow the app's theme.
    LaunchedEffect(settings.theme) {
        val style = when (settings.theme) {
            ThemeMode.DARK -> UIUserInterfaceStyle.UIUserInterfaceStyleDark
            ThemeMode.LIGHT -> UIUserInterfaceStyle.UIUserInterfaceStyleLight
            ThemeMode.SYSTEM -> UIUserInterfaceStyle.UIUserInterfaceStyleUnspecified
        }
        UIApplication.sharedApplication.windows.forEach { (it as? UIWindow)?.overrideUserInterfaceStyle = style }
    }
    // The number pad has no key that hides it: a tap next to the text field does.
    val focus = LocalFocusManager.current
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }) {
        SmartCheatRoot(container)
    }
}
