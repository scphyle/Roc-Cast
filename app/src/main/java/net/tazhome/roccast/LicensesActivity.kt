package net.tazhome.roccast

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.tazhome.roccast.ui.RocCastTheme

/** THIRD_PARTY_LICENSES.txt from the repo root, bundled as an asset by app/build.gradle.kts. */
class LicensesActivity : ComponentActivity() {

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Paragraphs, so the long text scrolls lazily
        val blocks = assets.open(ASSET).bufferedReader().use { it.readText() }
            .split(Regex("""\n\s*\n""")).filter { it.isNotBlank() }
        setContent {
            RocCastTheme {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text("Licenses") },
                            navigationIcon = {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                        )
                    },
                ) { pad ->
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp, end = 16.dp,
                            top = pad.calculateTopPadding() + 8.dp,
                            bottom = pad.calculateBottomPadding() + 16.dp,
                        ),
                    ) {
                        items(blocks) { b ->
                            Text(
                                b.trimEnd() + "\n",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val ASSET = "THIRD_PARTY_LICENSES.txt"
    }
}
