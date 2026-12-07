package net.tazhome.roccast

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

/**
 * Invisible activity behind the Quick Settings tile and the widget: asks for any
 * missing permissions and the capture consent, then casts to the last receiver.
 * Android requires that consent for every cast, so this can't be skipped.
 */
class QuickCastActivity : ComponentActivity() {

    private var target: Receiver? = null
    /** mDNS name to look for (last receiver, or the one picked in the app). */
    private var wantedName: String? = null
    private var discovery: ReceiverDiscovery? = null
    /** Consent granted before the receiver was found: cast as soon as it shows up. */
    private var pendingConsent: Pair<Int, Intent>? = null
    private val handler = Handler(Looper.getMainLooper())

    private val askPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) {
            startDiscovery()
            requestProjection()
        } else {
            fail("Permissions are needed to cast")
        }
    }

    private val askProjection = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode != Activity.RESULT_OK || data == null) { finish(); return@registerForActivityResult }
        if (target != null) {
            castNow(result.resultCode, data)
        } else {
            // Still searching: give mDNS a few seconds
            pendingConsent = result.resultCode to data
            handler.postDelayed({ fail("Couldn't find $wantedName on the network") }, 4000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (CastService.isRunning) { finish(); return }
        val last = CastControls.lastReceiver(this)
        val picked = getSharedPreferences("cast", MODE_PRIVATE).getString("receiver", null)
            ?.takeIf { it != "manual" }
        wantedName = last?.name ?: picked
        if (wantedName == null) {
            // No receiver chosen yet: the app screen is where one gets picked
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        target = last
        if (savedInstanceState != null) return // already waiting on a prompt

        startDiscovery()
        val missing = CastControls.missingPermissions(this)
        if (missing.isEmpty()) requestProjection() else askPermissions.launch(missing.toTypedArray())
    }

    /** Find the receiver by name while the prompt is up, in case its IP changed. */
    private fun startDiscovery() {
        val name = wantedName ?: return
        if (discovery != null || name == target?.host) return // manual entry: nothing to find
        if (Build.VERSION.SDK_INT >= 37 && ContextCompat.checkSelfPermission(
                this, Manifest.permission.ACCESS_LOCAL_NETWORK
            ) != PackageManager.PERMISSION_GRANTED
        ) return
        discovery = ReceiverDiscovery(this) { list ->
            list.firstOrNull { it.name == name }?.let { r ->
                target = r
                pendingConsent?.let { (code, data) -> castNow(code, data) }
            }
        }.also { it.start() }
    }

    private fun castNow(resultCode: Int, data: Intent) {
        val r = target ?: return
        handler.removeCallbacksAndMessages(null)
        pendingConsent = null
        Log.d("RocCast", "Quick cast to ${r.name} (${r.host}:${r.port})")
        CastControls.start(this, resultCode, data, r)
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        discovery?.stop()
        super.onDestroy()
    }

    private fun requestProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        askProjection.launch(mpm.createScreenCaptureIntent())
    }

    private fun fail(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        finish()
    }
}
