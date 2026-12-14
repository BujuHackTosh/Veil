package dev.veil.installer

import android.app.Application
import org.conscrypt.Conscrypt
import java.security.Security

class InstallerApp : Application() {
    /** One install at a time, kept here so it survives screen rotation. */
    val installer by lazy { Installer(this) }

    override fun onCreate() {
        super.onCreate()
        Trace.catchCrashes(filesDir)
        // Wireless-debugging pairing needs TLS 1.3 with key export, which only this Conscrypt has on every Android.
        Security.insertProviderAt(Conscrypt.newProvider(), 1)
    }
}
