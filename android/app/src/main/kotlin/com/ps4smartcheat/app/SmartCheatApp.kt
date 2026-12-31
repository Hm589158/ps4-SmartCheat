package com.ps4smartcheat.app

import android.app.Application
import com.ps4smartcheat.app.data.AppContainer
import com.ps4smartcheat.app.platform.AndroidPhone

class SmartCheatApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(object : AndroidPhone(this) {
            override val version: String get() = "${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE})"
            override fun onConnected(address: String) = ConnectionService.start(this@SmartCheatApp, address)
            override fun onDisconnected() = ConnectionService.stop(this@SmartCheatApp)
        })
    }
}
