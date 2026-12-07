package net.tazhome.roccast

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.core.content.edit

/** User settings that outlive a cast: local mute, per-receiver delay, chosen network paths. */
object CastSettings {

    private const val PREFS = "cast"
    const val MAX_DELAY_MS = 1000

    /**
     * Store-screenshot mode, debug builds only (`adb shell am start -n
     * net.tazhome.roccast/.MainActivity --ez demo true`): sample receivers instead of
     * the real network, and a pretend cast. Nothing is sent or saved.
     */
    var demo = false
        private set
    fun enableDemo(c: Context) {
        demo = c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    }
    val DEMO_RECEIVERS = listOf(
        Receiver("Living Room", "192.168.1.50", 10001, listOf("192.168.1.50", "192.168.1.61"), 3.2f),
        Receiver("Kitchen", "192.168.1.52", 10001),
    )
    private val DEMO_DELAYS = mapOf("Kitchen" to 120)

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Mute the phone's own media output (speaker, Bluetooth, wired) while casting. */
    fun muteLocal(c: Context): Boolean = prefs(c).getBoolean("muteLocal", true)
    fun setMuteLocal(c: Context, on: Boolean) = prefs(c).edit { putBoolean("muteLocal", on) }

    /** Extra delay for one receiver, to line it up with other speakers or a screen. */
    fun delayMs(c: Context, receiver: String): Int =
        if (demo) DEMO_DELAYS[receiver] ?: 0 else prefs(c).getInt("delay:$receiver", 0)
    fun setDelayMs(c: Context, receiver: String, ms: Int) {
        if (demo) return
        val v = ms.coerceIn(0, MAX_DELAY_MS)
        prefs(c).edit { putInt("delay:$receiver", v) }
        if (CastService.currentReceiver == receiver) CastService.setLiveDelayMs(v)
    }

    /** Receivers this phone has cast to, for the per-receiver settings. */
    fun knownReceivers(c: Context): List<String> =
        if (demo) DEMO_RECEIVERS.map { it.name }.sorted() else
        prefs(c).getStringSet("known", emptySet())!!.sorted()
    fun addKnownReceiver(c: Context, name: String) {
        val s = prefs(c).getStringSet("known", emptySet())!!.toMutableSet()
        if (s.add(name)) prefs(c).edit { putStringSet("known", s) }
    }
    fun forgetKnownReceivers(c: Context) = prefs(c).edit {
        prefs(c).all.keys.filter { it.startsWith("delay:") || it.startsWith("path:") }.forEach { remove(it) }
        remove("known")
    }

    /** Fastest address found for a receiver with several, keyed to that address set. */
    class Path(val addr: String, val rttMs: Float, val candidates: Set<String>)

    fun path(c: Context, receiver: String): Path? {
        val raw = prefs(c).getString("path:$receiver", null) ?: return null
        val parts = raw.split("|")
        if (parts.size != 3) return null
        return Path(parts[0], parts[1].toFloatOrNull() ?: return null,
            parts[2].split(",").filter { it.isNotEmpty() }.toSet())
    }
    fun savePath(c: Context, receiver: String, p: Path) = prefs(c).edit {
        putString("path:$receiver", "${p.addr}|${p.rttMs}|${p.candidates.sorted().joinToString(",")}")
    }
    fun clearPaths(c: Context) = prefs(c).edit {
        prefs(c).all.keys.filter { it.startsWith("path:") }.forEach { remove(it) }
    }
}
