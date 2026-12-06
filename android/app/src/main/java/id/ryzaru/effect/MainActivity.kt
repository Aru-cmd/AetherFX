package id.ryzaru.effect

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import id.ryzaru.effect.bridge.DeviceCapabilities
import id.ryzaru.effect.bridge.DeviceCapabilityProbe
import id.ryzaru.effect.bridge.EngineSession
import id.ryzaru.effect.editor.EditorScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AetherStudioHost()
                }
            }
        }
    }
}

@Composable
private fun AetherStudioHost() {
    val context = LocalContext.current
    val baseCaps: DeviceCapabilities = remember { DeviceCapabilityProbe.probe(context) }
    val sessionResult: Result<EngineSession> = remember { runCatching { EngineSession(context) } }

    val initError = sessionResult.exceptionOrNull()
    if (initError != null) {
        val trace = remember(initError) {
            AetherApp.formatCrashReport(Thread.currentThread(), initError)
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0E1016))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Engine Initialization Error",
                color = Color(0xFFFF6B6B),
                style = MaterialTheme.typography.titleMedium,
            )
            Button(
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("AetherFX Init Error", trace))
                    Toast.makeText(context, "Error log copied", Toast.LENGTH_SHORT).show()
                },
            ) {
                Text("Copy Error Log")
            }
            Text(
                text = trace,
                color = Color(0xFFE2E8F0),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(0xFF161B26))
                    .padding(12.dp)
                    .verticalScroll(rememberScrollState()),
            )
        }
        return
    }

    EditorScreen(
        session = sessionResult.getOrThrow(),
        baseCaps = baseCaps,
    )
}
