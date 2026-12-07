package net.tazhome.roccast

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executor
import kotlin.concurrent.thread

/**
 * A Roc receiver found on the LAN. [host] is the address to send to: when the receiver
 * answers on several [addresses], the fastest path measured by [PathProbe].
 */
data class Receiver(
    val name: String,
    val host: String,
    val port: Int,
    val addresses: List<String> = listOf(host),
    /** Round trip of the chosen path, when several were measured. */
    val rttMs: Float? = null,
)

/**
 * Finds Roc receivers via mDNS / DNS-SD. Receivers announce [SERVICE_TYPE] (for example
 * an Avahi service file next to PipeWire's roc-source), with the source port as the
 * service port. Results are delivered on the main thread.
 */
class ReceiverDiscovery(
    context: Context,
    private val onChange: (List<Receiver>) -> Unit,
) {
    companion object {
        const val SERVICE_TYPE = "_roc._udp"
        private const val TAG = "RocCast"
    }

    private val app = context.applicationContext
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { main.post(it) }

    private val ports = mutableMapOf<String, Int>()
    /** Every IPv4 address seen per receiver; Avahi may report them one at a time. */
    private val addrs = mutableMapOf<String, LinkedHashSet<String>>()
    private val probing = mutableSetOf<String>()
    private val infoCallbacks = mutableMapOf<String, NsdManager.ServiceInfoCallback>()
    private var listener: NsdManager.DiscoveryListener? = null

    fun start() {
        if (listener != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                Log.d(TAG, "mDNS: searching for $serviceType")
            }
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "mDNS: discovery failed ($errorCode)")
                main.post { listener = null }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post { resolve(info) }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                main.post { remove(info.serviceName) }
            }
        }
        listener = l
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
    }

    fun stop() {
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
        if (Build.VERSION.SDK_INT >= 34) {
            infoCallbacks.values.forEach { runCatching { nsd.unregisterServiceInfoCallback(it) } }
        }
        infoCallbacks.clear()
        addrs.clear()
        ports.clear()
    }

    private fun resolve(info: NsdServiceInfo) {
        val name = info.serviceName
        if (Build.VERSION.SDK_INT >= 34) {
            if (name in infoCallbacks) return
            // Keeps following the service, so address or port changes update the list
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    Log.w(TAG, "mDNS: can't resolve $name ($errorCode)")
                    infoCallbacks.remove(name)
                }
                override fun onServiceUpdated(si: NsdServiceInfo) = add(name, si.port, si.hostAddresses)
                override fun onServiceLost() = remove(name)
                override fun onServiceInfoCallbackUnregistered() {}
            }
            infoCallbacks[name] = cb
            nsd.registerServiceInfoCallback(info, mainExecutor, cb)
        } else {
            @Suppress("DEPRECATION")
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "mDNS: can't resolve $name ($errorCode)")
                }
                override fun onServiceResolved(si: NsdServiceInfo) {
                    @Suppress("DEPRECATION")
                    val host = si.host ?: return
                    main.post { add(name, si.port, listOf(host)) }
                }
            })
        }
    }

    private fun add(name: String, port: Int, found: List<InetAddress>) {
        if (listener == null) return
        // Receivers listen on 0.0.0.0; IPv4 keeps the roc endpoint simple
        val v4 = found.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
        val set = addrs.getOrPut(name) { LinkedHashSet() }
        val changed = set.addAll(v4) || ports[name] != port
        ports[name] = port
        if (!changed || set.isEmpty()) return
        Log.d(TAG, "mDNS: $name at ${set.joinToString()} port $port")
        if (set.size > 1) maybeProbe(name, set.toSet())
        emit()
    }

    /** Several addresses: measure them once per address set, in the background. */
    private fun maybeProbe(name: String, candidates: Set<String>) {
        val saved = CastSettings.path(app, name)
        if (saved != null && saved.candidates == candidates) return
        if (!probing.add(name)) return
        thread(name = "path-probe") {
            val ranked = PathProbe.rank(candidates)
            ranked.forEach { Log.d(TAG, "path $name: $it") }
            val best = ranked.firstOrNull()?.takeIf { it.lossPct < 100 }
            main.post {
                probing.remove(name)
                if (best != null) {
                    CastSettings.savePath(app, name, CastSettings.Path(best.addr, best.avgMs, candidates))
                    Log.d(TAG, "path $name: using ${best.addr}")
                }
                // The address set may have grown while we were measuring
                val now = addrs[name]?.toSet()
                if (now != null && now != candidates && now.size > 1) maybeProbe(name, now)
                emit()
            }
        }
    }

    private fun remove(name: String) {
        if (addrs.remove(name) != null) {
            Log.d(TAG, "mDNS: lost $name")
            ports.remove(name)
            emit()
        }
        if (Build.VERSION.SDK_INT >= 34) {
            infoCallbacks.remove(name)?.let { runCatching { nsd.unregisterServiceInfoCallback(it) } }
        }
    }

    private fun emit() {
        if (listener == null) return
        val list = addrs.mapNotNull { (name, set) ->
            if (set.isEmpty()) return@mapNotNull null
            val all = set.toList()
            // Use the measured path as soon as any address from the tested set shows up:
            // Avahi often reports the receiver's addresses one at a time, a minute apart
            val path = CastSettings.path(app, name)?.takeIf { p ->
                p.candidates.size > 1 && set.all { it in p.candidates }
            }
            Receiver(name, path?.addr ?: all.first(), ports[name] ?: 10001, all, path?.rttMs)
        }
        onChange(list)
    }
}
