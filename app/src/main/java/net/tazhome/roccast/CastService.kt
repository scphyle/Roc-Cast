package net.tazhome.roccast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.rocstreaming.roctoolkit.ChannelSet
import org.rocstreaming.roctoolkit.ClockSource
import org.rocstreaming.roctoolkit.Endpoint
import org.rocstreaming.roctoolkit.FecEncoding
import org.rocstreaming.roctoolkit.FrameEncoding
import org.rocstreaming.roctoolkit.Interface
import org.rocstreaming.roctoolkit.RocContext
import org.rocstreaming.roctoolkit.RocSender
import org.rocstreaming.roctoolkit.RocSenderConfig
import org.rocstreaming.roctoolkit.Slot

/**
 * Captures other apps' audio (AudioPlaybackCapture) and streams it to a Roc receiver.
 * One receiver, FEC off, plain RTP. Optional per-receiver delay and local mute; follows
 * the receiver to a new address and stops if Wi-Fi goes away.
 */
class CastService : Service() {

    companion object {
        const val ACTION_START = "net.tazhome.roccast.START"
        const val ACTION_STOP = "net.tazhome.roccast.STOP"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_RESULT_DATA = "resultData"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_NAME = "name"

        /** Name of the receiver being cast to, while casting. */
        @Volatile var currentReceiver: String? = null
            private set

        private const val TAG = "RocCast"
        private const val CHANNEL_ID = "cast"
        private const val NOTIF_ID = 1

        // roc 0.2 sends AVP_L16, which is fixed at 44.1 kHz. Capturing at 44.1 kHz lets
        // Android's audio server do the rate conversion so roc doesn't resample on our
        // thread (at 48 kHz that cost almost the whole 5 ms budget per chunk).
        private const val SAMPLE_RATE = 44_100
        private const val CHANNELS = 2
        // 5 ms of audio per write: small chunks keep latency down
        private const val FRAMES_PER_CHUNK = SAMPLE_RATE / 200
        private const val PACKET_LENGTH_NS = 5_000_000L
        // Backlog detection: a read that returns in under INSTANT_READ_NS found its data
        // already waiting. Capture arrives in bursts, so a few in a row is normal; this
        // many in a row (40 ms of audio) means we have fallen behind, and we drain.
        private const val INSTANT_READ_NS = 500_000L
        private const val BACKLOG_READS = 8

        /** Cast volume steps. Hardware volume keys move one step per press. */
        const val VOLUME_STEPS = 25
        const val PREF_VOLUME_STEP = "volumeStep"
        private const val VOLUME_RANGE_DB = 40f

        /** Linear gain applied to samples before sending. Derived from [volumeStep]. */
        @Volatile private var gain: Float = stepToGain(18)

        private val _volumeStep = MutableStateFlow(18)
        /** Current cast volume step, 0..[VOLUME_STEPS]. Observed by the UI. */
        val volumeStepFlow: StateFlow<Int> = _volumeStep.asStateFlow()
        val volumeStep: Int get() = _volumeStep.value

        /** Live volume provider while casting, so UI changes show in the system panel. */
        @Volatile private var volumeProvider: VolumeProvider? = null

        /** Set the cast volume from the app UI or from the volume keys. */
        fun setVolumeStep(context: Context, step: Int) {
            val s = step.coerceIn(0, VOLUME_STEPS)
            _volumeStep.value = s
            gain = stepToGain(s)
            volumeProvider?.let { if (it.currentVolume != s) it.currentVolume = s }
            context.getSharedPreferences("cast", Context.MODE_PRIVATE)
                .edit().putInt(PREF_VOLUME_STEP, s).apply()
        }

        /** Load the saved volume step (call before casting starts). */
        fun loadVolume(context: Context) {
            val s = context.getSharedPreferences("cast", Context.MODE_PRIVATE)
                .getInt(PREF_VOLUME_STEP, 18).coerceIn(0, VOLUME_STEPS)
            _volumeStep.value = s
            gain = stepToGain(s)
        }

        /** Step 0 is silence; the rest spread evenly over [VOLUME_RANGE_DB] dB up to 0 dB. */
        private fun stepToGain(step: Int): Float {
            if (step <= 0) return 0f
            val db = -VOLUME_RANGE_DB * (1f - step.toFloat() / VOLUME_STEPS)
            return Math.pow(10.0, db / 20.0).toFloat()
        }

        // Per-receiver delay, applied with a ring buffer in the send loop
        private const val MAX_DELAY_FRAMES = SAMPLE_RATE * CastSettings.MAX_DELAY_MS / 1000
        @Volatile private var delayFrames = 0

        /** Change the delay of the receiver being cast to, live. */
        fun setLiveDelayMs(ms: Int) {
            delayFrames = (ms.coerceIn(0, CastSettings.MAX_DELAY_MS) * SAMPLE_RATE / 1000)
        }

        /** How long Wi-Fi may be gone before the cast stops (covers roaming). */
        private const val NETWORK_GRACE_MS = 8_000L

        private val _running = MutableStateFlow(false)
        /** Whether a cast is active. Observed by the UI. */
        val runningFlow: StateFlow<Boolean> = _running.asStateFlow()
        val isRunning: Boolean get() = _running.value
    }

    private var projection: MediaProjection? = null
    private var record: AudioRecord? = null
    private var rocContext: RocContext? = null
    private var sender: RocSender? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var worker: Thread? = null
    private var session: MediaSession? = null
    @Volatile private var stopping = false

    private val main = Handler(Looper.getMainLooper())
    private var senderConfig: RocSenderConfig? = null
    private val senderLock = Any()
    private var currentHost: String? = null
    private var currentPort = 0

    private var mutedByUs = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val lanNetworks = mutableSetOf<Network>()
    private val stopForNetwork = Runnable {
        Log.w(TAG, "Wi-Fi gone for ${NETWORK_GRACE_MS / 1000} s, stopping")
        stopCast("Cast stopped: Wi-Fi disconnected")
    }
    private var follower: ReceiverDiscovery? = null
    private var receiverOffline = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCast()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (isRunning) return START_NOT_STICKY
                currentReceiver = intent.getStringExtra(EXTRA_NAME)
                    ?: intent.getStringExtra(EXTRA_HOST)
                // Must be in the foreground BEFORE getMediaProjection() on Android 14+
                startForegroundWithNotification()
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val host = intent.getStringExtra(EXTRA_HOST) ?: return failStart("no host")
                val port = intent.getIntExtra(EXTRA_PORT, 10001)
                if (data == null) return failStart("no projection consent")
                startCast(resultCode, data, host, port)
            }
        }
        return START_NOT_STICKY
    }

    private fun failStart(reason: String): Int {
        Log.e(TAG, "Can't start: $reason")
        stopCast()
        return START_NOT_STICKY
    }

    private fun startCast(resultCode: Int, data: Intent, host: String, port: Int) {
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val mp = mpm.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("getMediaProjection returned null")
            projection = mp
            // Android 14+ requires a callback before using the projection
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopCast() }
            }, null)

            // --- Capture: other apps' media/game audio, not the mic ---
            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mp)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_FLOAT
            )
            @Suppress("MissingPermission") // RECORD_AUDIO is requested in MainActivity
            val rec = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf * 2)
                .setAudioPlaybackCaptureConfig(captureConfig)
                .build()
            record = rec
            Log.i(TAG, "AudioRecord minBuf=${minBuf / (4 * CHANNELS) * 1000 / SAMPLE_RATE} ms, " +
                "buffer=${rec.bufferSizeInFrames * 1000 / SAMPLE_RATE} ms")

            // --- Roc sender: plain RTP, no FEC (matches Ubuntu receivers) ---
            val ctx = RocContext()
            rocContext = ctx
            val config = RocSenderConfig.builder()
                .frameSampleRate(SAMPLE_RATE)
                .frameChannels(ChannelSet.STEREO)
                .frameEncoding(FrameEncoding.PCM_FLOAT)
                .fecEncoding(FecEncoding.DISABLE)
                // Audio comes from a real-time source (AudioRecord), so we pace the
                // sender ourselves instead of letting write() block on Roc's clock.
                .clockSource(ClockSource.EXTERNAL)
                // Packet length in nanoseconds. Try 2.5 ms (2_500_000) when tuning latency.
                .packetLength(PACKET_LENGTH_NS)
                .build()
            senderConfig = config
            val snd = openSender(host, port)
            sender = snd
            currentHost = host
            currentPort = port

            // --- Keep Wi-Fi awake between packets ---
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "RocCast").apply {
                setReferenceCounted(false)
                acquire()
            }

            startVolumeSession()
            currentReceiver?.let { name ->
                setLiveDelayMs(CastSettings.delayMs(this, name))
                CastSettings.addKnownReceiver(this, name)
            }
            if (CastSettings.muteLocal(this)) muteLocalOutput()
            // Nice to have: never let it block a cast
            runCatching { watchNetwork() }.onFailure { Log.w(TAG, "Can't watch Wi-Fi", it) }
            currentReceiver?.takeIf { it != host }?.let { followReceiver(it) }

            stopping = false
            _running.value = true
            CastControls.refreshSurfaces(this)
            rec.startRecording()
            worker = Thread({ pump(rec) }, "roc-cast-pump").also { it.start() }
            Log.d(TAG, "Casting to $host:$port, delay ${delayFrames * 1000 / SAMPLE_RATE} ms")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start cast", e)
            stopCast()
        }
    }

    /**
     * Capture loop: read 5 ms chunks, apply cast volume, send. Drains AudioRecord when
     * a backlog builds up, so we always send the newest audio.
     */
    private fun pump(rec: AudioRecord) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buf = FloatArray(FRAMES_PER_CHUNK * CHANNELS)
        val out = FloatArray(FRAMES_PER_CHUNK * CHANNELS)
        val scratch = FloatArray(FRAMES_PER_CHUNK * CHANNELS)
        var instantReads = 0

        // Delay line: every sample goes in, the one from delayFrames ago comes out
        val ring = FloatArray((MAX_DELAY_FRAMES + FRAMES_PER_CHUNK) * CHANNELS)
        var w = 0
        var peak = 0f

        // Stats, logged every 10 s
        var nextStats = System.nanoTime() + 10_000_000_000L
        var drains = 0
        var drainedFrames = 0L
        var maxInstant = 0
        var maxWriteNs = 0L

        while (!stopping) {
            val t0 = System.nanoTime()
            val n = rec.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
            val readNs = System.nanoTime() - t0
            if (n <= 0) {
                if (n < 0) Log.w(TAG, "AudioRecord.read error $n")
                continue
            }

            if (readNs < INSTANT_READ_NS) {
                instantReads++
                maxInstant = maxOf(maxInstant, instantReads)
                if (instantReads >= BACKLOG_READS) {
                    // Behind: throw away everything already queued, keep this chunk
                    var d: Int
                    do {
                        d = rec.read(scratch, 0, scratch.size, AudioRecord.READ_NON_BLOCKING)
                        if (d > 0) drainedFrames += d / CHANNELS
                    } while (d == scratch.size && !stopping)
                    drains++
                    instantReads = 0
                }
            } else {
                instantReads = 0
            }

            val v = gain
            val lag = delayFrames * CHANNELS
            for (i in 0 until n) {
                val x = buf[i]
                if (x > peak) peak = x else if (-x > peak) peak = -x
                ring[w] = x * v
                var r = w - lag
                if (r < 0) r += ring.size
                out[i] = ring[r]
                if (++w == ring.size) w = 0
            }
            try {
                val w0 = System.nanoTime()
                synchronized(senderLock) {
                    val snd = sender ?: return@synchronized
                    if (n == out.size) snd.write(out) else snd.write(out.copyOf(n))
                }
                maxWriteNs = maxOf(maxWriteNs, System.nanoTime() - w0)
            } catch (e: Exception) {
                Log.w(TAG, "Roc write failed", e)
            }

            val now = System.nanoTime()
            if (now >= nextStats) {
                nextStats = now + 10_000_000_000L
                val peakDb = if (peak > 0f) 20 * Math.log10(peak.toDouble()) else -120.0
                Log.d(TAG, "last 10 s: peak %.1f dBFS, %d drains (%d ms dropped), longest instant run %d, max write %.2f ms"
                    .format(peakDb, drains, drainedFrames * 1000 / SAMPLE_RATE, maxInstant, maxWriteNs / 1e6))
                drains = 0; drainedFrames = 0; maxInstant = 0; maxWriteNs = 0; peak = 0f
            }
        }
    }

    private fun openSender(host: String, port: Int): RocSender {
        val snd = RocSender(rocContext!!, senderConfig!!)
        snd.connect(Slot.DEFAULT, Interface.AUDIO_SOURCE, Endpoint("rtp://$host:$port"))
        return snd
    }

    /** Point the running cast at a new address without stopping it. */
    private fun retarget(host: String, port: Int) {
        if (host == currentHost && port == currentPort) return
        try {
            val fresh = openSender(host, port)
            val old = synchronized(senderLock) { sender.also { sender = fresh } }
            runCatching { old?.close() }
            Log.d(TAG, "Receiver moved: now sending to $host:$port")
            currentHost = host
            currentPort = port
        } catch (e: Exception) {
            Log.w(TAG, "Can't switch to $host:$port", e)
        }
    }

    /**
     * Silence the phone's own media output (speaker, Bluetooth, wired) while casting.
     * Playback capture taps the audio before the output volume, so the cast keeps going.
     */
    private fun muteLocalOutput() {
        val am = getSystemService(AudioManager::class.java)
        if (am.isStreamMute(AudioManager.STREAM_MUSIC)) return
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        mutedByUs = true
        Log.i(TAG, "Phone media output muted while casting")
    }

    private fun restoreLocalOutput() {
        if (!mutedByUs) return
        mutedByUs = false
        val am = getSystemService(AudioManager::class.java)
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
    }

    /** Stop the cast if the phone loses Wi-Fi (or Ethernet) for longer than a roam. */
    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.post {
                    lanNetworks += network
                    main.removeCallbacks(stopForNetwork)
                }
            }
            override fun onLost(network: Network) {
                main.post {
                    lanNetworks -= network
                    if (lanNetworks.isEmpty() && isRunning) {
                        Log.w(TAG, "Wi-Fi lost, waiting ${NETWORK_GRACE_MS / 1000} s")
                        updateNotification("Wi-Fi lost, waiting for it to come back")
                        main.postDelayed(stopForNetwork, NETWORK_GRACE_MS)
                    }
                }
            }
        }
        networkCallback = cb
        cm.registerNetworkCallback(request, cb)
    }

    /** Keep watching the receiver: note when it vanishes, follow it to a new address. */
    private fun followReceiver(name: String) {
        follower = ReceiverDiscovery(this) { list ->
            val r = list.firstOrNull { it.name == name }
            if (r == null) {
                if (!receiverOffline) {
                    receiverOffline = true
                    Log.w(TAG, "$name no longer announced on the network")
                    updateNotification("$name is not answering on the network")
                }
            } else {
                if (receiverOffline) {
                    receiverOffline = false
                    updateNotification(null)
                }
                retarget(r.host, r.port)
            }
        }.also { it.start() }
    }

    /**
     * A remote-playback MediaSession: while it is active, Android routes the hardware
     * volume keys to [VolumeProvider] and shows a cast volume slider in the volume panel.
     */
    private fun startVolumeSession() {
        loadVolume(this)
        val provider = object : VolumeProvider(
            VOLUME_CONTROL_ABSOLUTE, VOLUME_STEPS, volumeStep
        ) {
            override fun onSetVolumeTo(volume: Int) {
                setVolumeStep(this@CastService, volume)
            }
            override fun onAdjustVolume(direction: Int) {
                if (direction != 0) setVolumeStep(this@CastService, volumeStep + direction)
            }
        }
        volumeProvider = provider
        session = MediaSession(this, "RocCast").apply {
            setPlaybackToRemote(provider)
            setPlaybackState(
                PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                    .setActions(PlaybackState.ACTION_STOP)
                    .build()
            )
            setCallback(object : MediaSession.Callback() {
                override fun onStop() { stopCast() }
            })
            isActive = true
        }
    }

    private fun stopCast(reason: String? = null) {
        stopping = true
        main.removeCallbacks(stopForNetwork)
        follower?.stop()
        follower = null
        networkCallback?.let {
            runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        }
        networkCallback = null
        lanNetworks.clear()
        receiverOffline = false
        restoreLocalOutput()
        volumeProvider = null
        runCatching { session?.isActive = false }
        runCatching { session?.release() }
        session = null
        worker?.join(500)
        worker = null
        runCatching { record?.stop() }
        runCatching { record?.release() }
        record = null
        synchronized(senderLock) {
            runCatching { sender?.close() }
            sender = null
        }
        currentHost = null
        runCatching { rocContext?.close() }
        rocContext = null
        runCatching { wifiLock?.release() }
        wifiLock = null
        runCatching { projection?.stop() }
        projection = null
        _running.value = false
        currentReceiver = null
        CastControls.refreshSurfaces(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        reason?.let { postStoppedNotice(it) }
        stopSelf()
    }

    override fun onDestroy() {
        if (isRunning) stopCast()
        super.onDestroy()
    }

    private fun startForegroundWithNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Casting", NotificationManager.IMPORTANCE_LOW)
        )
        startForeground(NOTIF_ID, buildNotification(null), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    /** Refresh the ongoing notification; [warning] replaces the normal text. */
    private fun updateNotification(warning: String?) {
        if (!isRunning) return
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(warning))
    }

    private fun buildNotification(warning: String?): Notification {
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, CastService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cast_connected)
            .setContentTitle("Casting audio")
            .setContentText(warning ?: currentReceiver?.let { "Sending this phone's audio to $it" }
                ?: "Sending this phone's audio over Roc")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "Stop", stopIntent).build())
            .build()
    }

    /** A dismissable note after the cast stopped on its own. */
    private fun postStoppedNotice(text: String) {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        getSystemService(NotificationManager::class.java).notify(
            NOTIF_ID + 1,
            Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_cast)
                .setContentTitle(text)
                .setContentIntent(openIntent)
                .setAutoCancel(true)
                .build()
        )
    }
}
