package net.tazhome.roccast

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.tazhome.roccast.ui.RocCastTheme
import net.tazhome.roccast.ui.WavySliderTrack

/**
 * Main screen: pick a receiver (found via mDNS, or entered by hand), cast volume,
 * Start/Stop. The Quick Settings tile replaces this as the main entry point in M1.
 */
class MainActivity : ComponentActivity() {

    private val prefs by lazy { getSharedPreferences("cast", MODE_PRIVATE) }

    // UI state
    private var receivers by mutableStateOf<List<Receiver>>(emptyList())
    private var searchNote by mutableStateOf<String?>(null)
    private var demoRunning by mutableStateOf(false)
    /** Selected receiver's service name, or [MANUAL]. Saved across launches. */
    private var selected by mutableStateOf<String?>(null)
    private var manualHost by mutableStateOf("")
    private var manualPort by mutableStateOf("")

    private val discovery by lazy { ReceiverDiscovery(this) { onReceivers(it) } }

    private val askPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        when {
            granted[Manifest.permission.RECORD_AUDIO] == false ->
                toast("Audio capture permission is needed to cast")
            granted[Manifest.permission.ACCESS_LOCAL_NETWORK] == false ->
                toast("Local network permission is needed to reach the receiver")
            else -> requestProjection()
        }
    }

    // Discovery needs the local network permission on Android 17+
    private val askNetwork = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok ->
        if (ok) startDiscovery() else searchNote = "Local network permission is needed to search"
    }

    private val askProjection = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            startCast(result.resultCode, result.data!!)
        } else {
            toast("Cast cancelled")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (intent.getBooleanExtra("demo", false)) CastSettings.enableDemo(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        CastService.loadVolume(this)
        selected = prefs.getString("receiver", null)
        manualHost = prefs.getString("host", "") ?: ""
        manualPort = prefs.getInt("port", DEFAULT_PORT).toString()

        setContent {
            RocCastTheme {
                val realRunning by CastService.runningFlow.collectAsStateWithLifecycle()
                val running = realRunning || demoRunning
                val volume by CastService.volumeStepFlow.collectAsStateWithLifecycle()
                CastScreen(running = running, volume = volume)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (Build.VERSION.SDK_INT >= 37 && ContextCompat.checkSelfPermission(
                this, Manifest.permission.ACCESS_LOCAL_NETWORK
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            askNetwork.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            startDiscovery()
        }
    }

    override fun onStop() {
        discovery.stop()
        super.onStop()
    }

    private fun startDiscovery() {
        searchNote = null
        if (CastSettings.demo) { onReceivers(CastSettings.DEMO_RECEIVERS); return }
        discovery.start()
    }

    private fun onReceivers(list: List<Receiver>) {
        receivers = list
        // Nothing saved, or the saved one is gone: take the first receiver found
        val sel = selected
        if (list.isNotEmpty() && sel != MANUAL && list.none { it.name == sel }) {
            select(list.first().name)
        }
    }

    private fun select(name: String) {
        selected = name
        if (!CastSettings.demo) prefs.edit { putString("receiver", name) }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun CastScreen(running: Boolean, volume: Int) {
        val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
        Scaffold(
            modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
            topBar = {
                LargeTopAppBar(
                    title = { Text(stringResource(R.string.app_name)) },
                    actions = {
                        IconButton(onClick = {
                            startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
                        }) {
                            Icon(Icons.Filled.Settings, contentDescription = "Settings")
                        }
                    },
                    scrollBehavior = scroll,
                )
            },
        ) { inner ->
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(inner)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                ReceiverCard(enabled = !running)
                VolumeCard(volume, running)
                Button(
                    onClick = {
                        if (CastSettings.demo) demoRunning = !demoRunning
                        else if (running) stopCast() else beginCast()
                    },
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    colors = if (running) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        )
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                ) {
                    Text(if (running) "Stop casting" else "Start casting")
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    @Composable
    private fun ReceiverCard(enabled: Boolean) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(vertical = 12.dp)) {
                Row(
                    Modifier.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Receiver", style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f))
                    if (receivers.isEmpty() && searchNote == null) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    }
                }
                val note = searchNote ?: when (receivers.size) {
                    0 -> "Searching the network..."
                    1 -> "Found 1 receiver"
                    else -> "Found ${receivers.size} receivers"
                }
                Text(
                    note,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                Column(Modifier.selectableGroup()) {
                    receivers.forEach { r ->
                        val sub = if (r.addresses.size > 1) {
                            r.rttMs?.let { "${r.host}:${r.port}, fastest of ${r.addresses.size} paths (%.1f ms)".format(it) }
                                ?: "${r.host}:${r.port}, testing ${r.addresses.size} paths..."
                        } else {
                            "${r.host}:${r.port}"
                        }
                        ChoiceRow(r.name, sub, selected == r.name, enabled) {
                            select(r.name)
                        }
                    }
                    ChoiceRow("Enter manually", null, selected == MANUAL, enabled) {
                        select(MANUAL)
                    }
                }
                AnimatedVisibility(selected == MANUAL) {
                    Row(
                        Modifier.padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = manualHost,
                            onValueChange = { manualHost = it.trim() },
                            label = { Text("Host") },
                            placeholder = { Text("192.168.1.50") },
                            singleLine = true,
                            enabled = enabled,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.weight(2f),
                        )
                        OutlinedTextField(
                            value = manualPort,
                            onValueChange = { manualPort = it.filter(Char::isDigit).take(5) },
                            label = { Text("Port") },
                            singleLine = true,
                            enabled = enabled,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun ChoiceRow(
        title: String,
        subtitle: String?,
        checked: Boolean,
        enabled: Boolean,
        onClick: () -> Unit,
    ) {
        ListItem(
            headlineContent = { Text(title) },
            supportingContent = subtitle?.let { { Text(it) } },
            leadingContent = { RadioButton(selected = checked, onClick = null, enabled = enabled) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.selectable(
                selected = checked, enabled = enabled, role = Role.RadioButton, onClick = onClick,
            ),
        )
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun VolumeCard(volume: Int, running: Boolean) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Cast volume", style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f))
                    Text(
                        "$volume / ${CastService.VOLUME_STEPS}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Slider(
                    value = volume.toFloat(),
                    onValueChange = {
                        CastService.setVolumeStep(this@MainActivity, Math.round(it))
                    },
                    valueRange = 0f..CastService.VOLUME_STEPS.toFloat(),
                    steps = CastService.VOLUME_STEPS - 1, // one tick per volume-key press
                    track = { WavySliderTrack(it, moving = running) },
                )
                Text(
                    "The phone's volume buttons also control this while casting.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    /** The receiver to cast to, or null (with a toast saying why). */
    private fun target(): Receiver? {
        if (selected == MANUAL) {
            if (manualHost.isEmpty()) { toast("Enter the receiver's host"); return null }
            // Goes into a roc URI (rtp://host:port): allow only an IPv4 address or a hostname
            if (!HOST.matches(manualHost)) { toast("Not a valid IP address or hostname"); return null }
            val port = manualPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_PORT
            prefs.edit { putString("host", manualHost); putInt("port", port) }
            return Receiver(manualHost, manualHost, port) // name = host for manual entries
        }
        return receivers.firstOrNull { it.name == selected }
            ?: run { toast("No receiver selected"); null }
    }

    private fun beginCast() {
        if (target() == null) return
        val missing = CastControls.missingPermissions(this)
        if (missing.isEmpty()) requestProjection() else askPermissions.launch(missing.toTypedArray())
    }

    private fun requestProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        askProjection.launch(mpm.createScreenCaptureIntent())
    }

    private fun startCast(resultCode: Int, data: Intent) {
        val r = target() ?: return
        Log.d("RocCast", "Casting to ${r.name} (${r.host}:${r.port})")
        CastControls.start(this, resultCode, data, r)
    }

    private fun stopCast() {
        startService(CastControls.stopIntent(this))
    }

    private companion object {
        const val MANUAL = "manual"
        const val DEFAULT_PORT = 10001
        private val HOST = Regex("""[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?""")
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
