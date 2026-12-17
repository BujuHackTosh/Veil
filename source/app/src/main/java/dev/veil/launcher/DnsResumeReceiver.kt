package dev.veil.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.veil.launcher.data.PrivateDns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Turns ad blocking back on when a pause ends, even if you're inside another app. The pause only ends once
 * that worked: when the TV is offline at that moment (often the case in standby), it tries again later
 * instead of leaving ad blocking off for good.
 */
class DnsResumeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val dns = PrivateDns(context.applicationContext)
        val at = dns.resumeAt
        if (at == 0L) return
        if (at - System.currentTimeMillis() > 60_000) return // stale/early alarm; a newer pause is pending
        if (dns.isOn) { dns.clearPause(); return }
        // Offline: testing a DNS server now would only fail. Wait for the network.
        if (!dns.networkReady) { dns.retryResumeLater(); return }
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (dns.turnOnSafely()) dns.clearPause() else dns.retryResumeLater()
            } finally {
                pending.finish()
            }
        }
    }
}
