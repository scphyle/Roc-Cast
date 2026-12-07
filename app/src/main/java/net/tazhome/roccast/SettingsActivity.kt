package net.tazhome.roccast

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import net.tazhome.roccast.ui.RocCastTheme

/** Settings and About: receiver memory, source code, license, credits. */
class SettingsActivity : ComponentActivity() {

    private class Credit(val name: String, val license: String, val url: String)

    private val credits = listOf(
        Credit("Roc Toolkit", "MPL-2.0", "https://github.com/roc-streaming/roc-toolkit"),
        Credit("roc-java", "MIT", "https://github.com/roc-streaming/roc-java"),
        Credit("libuv", "MIT", "https://github.com/libuv/libuv"),
        Credit("OpenFEC", "CeCILL-C", "https://github.com/roc-streaming/openfec"),
        Credit("SpeexDSP", "BSD-3-Clause", "https://github.com/xiph/speexdsp"),
        Credit("LLVM libc++", "Apache-2.0 with LLVM exception", "https://libcxx.llvm.org"),
        Credit("Kotlin and kotlinx.coroutines", "Apache-2.0", "https://kotlinlang.org"),
        Credit("AndroidX and Jetpack Compose", "Apache-2.0", "https://developer.android.com/jetpack/androidx"),
        Credit("Material Symbols", "Apache-2.0", "https://fonts.google.com/icons"),
    )

    private var muteLocal by mutableStateOf(true)
    private var known by mutableStateOf<List<String>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        muteLocal = CastSettings.muteLocal(this)
        known = CastSettings.knownReceivers(this)
        setContent { RocCastTheme { SettingsScreen() } }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SettingsScreen() {
        val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
        Scaffold(
            modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
            topBar = {
                LargeTopAppBar(
                    title = { Text("Settings") },
                    navigationIcon = {
                        IconButton(onClick = { finish() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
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
                    .verticalScroll(rememberScrollState()),
            ) {
                Section("Casting")
                ListItem(
                    headlineContent = { Text("Mute this phone while casting") },
                    supportingContent = {
                        Text("Silences the phone speaker and Bluetooth so audio only plays on the receiver")
                    },
                    trailingContent = {
                        Switch(checked = muteLocal, onCheckedChange = null)
                    },
                    modifier = Modifier.toggleable(value = muteLocal, role = Role.Switch) {
                        muteLocal = it
                        CastSettings.setMuteLocal(this@SettingsActivity, it)
                    },
                )

                Section("Receivers")
                if (known.isEmpty()) {
                    Item("No receivers yet", "Receivers you cast to show up here, each with its own delay")
                }
                known.forEach { name -> DelayItem(name) }
                Item(
                    "Re-test network paths",
                    "Measures again which address is fastest for receivers on several",
                ) {
                    CastSettings.clearPaths(this@SettingsActivity)
                    toast("Paths are measured again next time a receiver is found")
                }
                Item(
                    "Forget saved receivers",
                    "Clears the tile and widget target, delays and measured paths",
                ) { forgetReceiver() }

                Section("About")
                Item(stringResource(R.string.app_name), "Version ${versionName()}")
                Item("Source code", SOURCE_URL.removePrefix("https://")) { open(SOURCE_URL) }
                Item("License", "GNU General Public License v3.0") { open("$SOURCE_URL/src/branch/main/LICENSE") }

                Section("Open source libraries")
                credits.forEach { c -> Item(c.name, c.license) { open(c.url) } }
                Item("Full license texts", "Every third-party license, as shipped in this app") {
                    startActivity(Intent(this@SettingsActivity, LicensesActivity::class.java))
                }

                MadeWithLove()
            }
        }
    }

    /** Per-receiver delay, 0 to 1000 ms in 10 ms steps; applies live while casting. */
    @Composable
    private fun DelayItem(name: String) {
        var ms by remember(name) { mutableIntStateOf(CastSettings.delayMs(this@SettingsActivity, name)) }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(
                    if (ms == 0) "No delay" else "+$ms ms",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Slider(
                value = ms.toFloat(),
                onValueChange = { ms = (Math.round(it / 10f) * 10) },
                onValueChangeFinished = { CastSettings.setDelayMs(this@SettingsActivity, name, ms) },
                valueRange = 0f..CastSettings.MAX_DELAY_MS.toFloat(),
            )
            Text(
                "Holds this receiver's audio back, to line it up with other speakers or a screen",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    @Composable
    private fun MadeWithLove() {
        HorizontalDivider(Modifier.padding(top = 8.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 24.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Made with ", style = MaterialTheme.typography.bodyMedium)
            Icon(
                Icons.Filled.Favorite,
                contentDescription = "love",
                tint = Color(0xFFE53935),
                modifier = Modifier.size(18.dp),
            )
            Text(" by Taz Home Group", style = MaterialTheme.typography.bodyMedium)
        }
    }

    @Composable
    private fun Section(title: String) {
        HorizontalDivider(Modifier.padding(top = 8.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
        )
    }

    @Composable
    private fun Item(title: String, subtitle: String, onClick: (() -> Unit)? = null) {
        ListItem(
            headlineContent = { Text(title) },
            supportingContent = { Text(subtitle) },
            modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
        )
    }

    private fun forgetReceiver() {
        getSharedPreferences("cast", MODE_PRIVATE).edit {
            remove("lastName"); remove("lastHost"); remove("lastPort"); remove("receiver")
        }
        CastSettings.forgetKnownReceivers(this)
        known = emptyList()
        CastControls.refreshSurfaces(this)
        toast("Saved receivers cleared")
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun versionName(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"

    private fun open(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(this, "No browser found", Toast.LENGTH_SHORT).show() }
    }

    private companion object {
        const val SOURCE_URL = "https://git.tazhome.net/Taz/Roc-Cast"
    }
}
