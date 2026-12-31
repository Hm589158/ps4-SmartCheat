package com.ps4smartcheat.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ps4smartcheat.app.data.AppContainer
import com.ps4smartcheat.app.ui.SmartCheatRoot
import com.ps4smartcheat.core.backend.ConnectionState

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as SmartCheatApp).container
        setContent {
            SmartCheatRoot(container, onLeave = { moveTaskToBack(true) })
            NotificationPermissionOnConnect(container)
        }
    }

    override fun onStart() {
        super.onStart()
        (application as SmartCheatApp).container.onAppForeground()
    }
}

/**
 * Android 13+: the "connected" notification of the background connection service needs the notification
 * permission. Asked once, after the first successful connection (not at app start). Without it the connection is
 * still kept alive; only the notification is hidden.
 */
@androidx.compose.runtime.Composable
private fun NotificationPermissionOnConnect(container: AppContainer) {
    if (android.os.Build.VERSION.SDK_INT < 33 || android.os.Build.FINGERPRINT == "robolectric") return
    val context = androidx.compose.ui.platform.LocalContext.current
    val state by container.backend.state.collectAsStateWithLifecycle()
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { }
    androidx.compose.runtime.LaunchedEffect(state is ConnectionState.Connected) {
        if (state !is ConnectionState.Connected) return@LaunchedEffect
        val prefs = context.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE)
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted && !prefs.getBoolean("askedNotifications", false)) {
            prefs.edit().putBoolean("askedNotifications", true).apply()
            launcher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
