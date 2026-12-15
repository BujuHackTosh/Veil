package dev.veil.installer

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.net.Inet4Address
import java.util.concurrent.Executors

/** A TV that announced wireless debugging on the network: its address and port. */
data class Found(val name: String, val host: String, val port: Int, val id: String = "") {
    val address get() = "$host:$port"
}

/**
 * Finds TVs on the Wi-Fi the way "adb mdns services" does. Android TVs announce
 * "_adb-tls-pairing._tcp" while "Pair device with pairing code" is open, and "_adb-tls-connect._tcp"
 * while wireless debugging is on.
 */
object Discovery {
    const val PAIRING = "_adb-tls-pairing._tcp"
    const val CONNECT = "_adb-tls-connect._tcp"

    fun find(context: Context, type: String): Flow<Found> = callbackFlow {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        // Some phones drop multicast packets unless an app holds this lock.
        val lock = wifi.createMulticastLock("veil-installer").apply { setReferenceCounted(false); acquire() }
        // Android can only resolve one service at a time (before Android 14), so resolves queue up here.
        val resolver = Executors.newSingleThreadExecutor()
        val own = runCatching {
            java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.mapNotNull { it.hostAddress }.toSet()
        }.getOrDefault(emptySet())
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { close() }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                resolver.execute { try {
                    val done = java.util.concurrent.CountDownLatch(1)
                    @Suppress("DEPRECATION")
                    nsd.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) { done.countDown() }
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = info.host
                            val addr = host?.hostAddress ?: ""
                            // Skip this phone itself (it announces the same services when its own Wireless debugging is on).
                            // Veil's companion says which TV it is (a random ID) in its TXT record.
                            val id = runCatching { info.attributes["id"]?.let { String(it, Charsets.UTF_8) } }.getOrNull().orEmpty()
                            if (host is Inet4Address && addr !in own) trySend(Found(info.serviceName, addr, info.port, id))
                            Trace.add("mDNS $type: ${info.serviceName} at $addr:${info.port}${if (addr in own) " (this phone, skipped)" else ""}")
                            done.countDown()
                        }
                    })
                    done.await(5, java.util.concurrent.TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    // The search ended (the TV was found) while this one was still being looked up: fine.
                } catch (e: Throwable) {
                    Trace.error("mDNS resolve failed", e)
                } }
            }
        }
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose {
            runCatching { nsd.stopServiceDiscovery(listener) }
            resolver.shutdownNow()
            runCatching { lock.release() }
        }
    }
}
