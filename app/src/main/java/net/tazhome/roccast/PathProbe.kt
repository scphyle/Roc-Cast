package net.tazhome.roccast

import android.util.Log
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Measures the network paths to a receiver that answers on several addresses (for
 * example wired and Wi-Fi on the same LAN). Roc receivers never reply to anything, so
 * this uses the system `ping`, which ordinary apps may run on Android.
 */
object PathProbe {

    class Result(val addr: String, val avgMs: Float, val jitterMs: Float, val lossPct: Int) {
        /** Lower is better: loss dominates, then latency, then jitter. */
        val score: Float get() = lossPct * 50f + avgMs + 2 * jitterMs
        override fun toString() = "$addr avg %.1f ms, jitter %.1f ms, loss %d%%".format(avgMs, jitterMs, lossPct)
    }

    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    private val LOSS = Regex("""(\d+(?:\.\d+)?)% packet loss""")
    private val RTT = Regex("""= ([\d.]+)/([\d.]+)/([\d.]+)/([\d.]+) ms""")

    /** Ping one address 8 times, 200 ms apart (about 1.5 s). Blocking. */
    fun probe(addr: String): Result = try {
        // Only ever a dotted IPv4 address: never something ping could read as an option
        require(IPV4.matches(addr)) { "not an IPv4 address: $addr" }
        val p = ProcessBuilder("ping", "-c", "8", "-i", "0.2", "-W", "1", "-q", addr)
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(5, TimeUnit.SECONDS)
        val loss = LOSS.find(out)?.groupValues?.get(1)?.toFloat()?.toInt() ?: 100
        val rtt = RTT.find(out)?.groupValues
        Result(addr, rtt?.get(2)?.toFloat() ?: 999f, rtt?.get(4)?.toFloat() ?: 999f, loss)
    } catch (e: Exception) {
        Log.w("RocCast", "ping $addr failed", e)
        Result(addr, 999f, 999f, 100)
    }

    /** Probe all addresses in parallel; best first. Blocking (about 1.5 s). */
    fun rank(addrs: Collection<String>): List<Result> {
        val results = arrayOfNulls<Result>(addrs.size)
        addrs.mapIndexed { i, a -> thread(name = "ping-$a") { results[i] = probe(a) } }
            .forEach { it.join(6000) }
        return results.filterNotNull().sortedBy { it.score }
    }
}
