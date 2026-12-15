package dev.veil.launcher

import android.app.Application
import dev.veil.launcher.data.Config

/** Loads the settings stored on the TV before any activity, dream, service or receiver starts. */
class VeilApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Config.init(this)
        dev.veil.launcher.data.Store.init(this)
        // The phone companion answers paired phones whenever Veil runs.
        dev.veil.launcher.companion.CompanionServer.start(this)
    }
}
