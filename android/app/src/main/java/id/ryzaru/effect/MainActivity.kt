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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import id.ryzaru.effect.bridge.DeviceCapabilities
import id.ryzaru.effect.bridge.DeviceCapabilityProbe
import id.ryzaru.effect.bridge.EngineSession
import id.ryzaru.effect.editor.AetherStudioRoot
import id.ryzaru.effect.editor.ui.AetherStudioTheme
import id.ryzaru.effect.editor.ui.StudioButton
import id.ryzaru.effect.editor.ui.StudioColors

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        run {
            val voidArgb = StudioColors.BgVoid.toArgb()
            window.statusBarColor = voidArgb
            window.navigationBarColor = voidArgb
        }
        setContent {
            AetherStudioTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = StudioColors.BgCanvas,
                ) {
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
                .background(StudioColors.BgCanvas)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Engine Initialization Error",
                color = StudioColors.AccentDanger,
                style = MaterialTheme.typography.titleMedium,
            )
            StudioButton(
                text = "Copy Error Log",
                primary = true,
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("AetherFX Init Error", trace))
                    Toast.makeText(context, "Error log copied", Toast.LENGTH_SHORT).show()
                },
            )
            Text(
                text = trace,
                color = StudioColors.TextPrimary,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(StudioColors.BgPanel)
                    .padding(12.dp)
                    .verticalScroll(rememberScrollState()),
            )
        }
        return
    }

    AetherStudioRoot(
        session = sessionResult.getOrThrow(),
        baseCaps = baseCaps,
    )
}
