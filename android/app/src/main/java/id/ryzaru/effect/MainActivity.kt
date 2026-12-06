package id.ryzaru.effect

import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import id.ryzaru.effect.bridge.DeviceCapabilities
import id.ryzaru.effect.bridge.DeviceCapabilityProbe
import id.ryzaru.effect.bridge.EngineSession
import kotlinx.coroutines.delay
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Fase0DebugViewport()
                }
            }
        }
    }
}

@Composable
private fun Fase0DebugViewport() {
    val context = LocalContext.current
    var forceOverride by remember { mutableStateOf(false) }
    val baseCaps: DeviceCapabilities = remember { DeviceCapabilityProbe.probe(context) }
    val session = remember { EngineSession() }
    var activeTier by remember { mutableIntStateOf(session.applyCapabilities(baseCaps)) }
    var fps by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(forceOverride) {
        val updated = baseCaps.copy(forceUnlockOverride = forceOverride)
        activeTier = session.applyCapabilities(updated)
    }

    LaunchedEffect(Unit) {
        while (true) {
            fps = session.getRenderFps()
            delay(500L)
        }
    }

    DisposableEffect(Unit) {
        onDispose { session.close() }
    }

    val tierLabel = when (activeTier) {
        3 -> "Tier 3 (High-End / Flagship)"
        2 -> "Tier 2 (Mid-Range)"
        else -> "Tier 1 (Entry / Android 9+)"
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            val rect = holder.surfaceFrame
                            session.attachSurface(
                                holder.surface,
                                rect.width().coerceAtLeast(1),
                                rect.height().coerceAtLeast(1)
                            )
                        }

                        override fun surfaceChanged(
                            holder: SurfaceHolder,
                            format: Int,
                            width: Int,
                            height: Int
                        ) {
                            session.resizeSurface(width, height)
                        }

                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            session.detachSurface()
                        }
                    })
                }
            }
        )

        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .background(Color(0xCC0E1016))
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Text(
                text = String.format(Locale.US, "AetherFX v0.0.1-alpha · %.1f FPS", fps),
                color = Color.White,
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = "$tierLabel | GLES ${baseCaps.glesMajor}.${baseCaps.glesMinor} | RAM ${baseCaps.totalRamMb} MB | HW Decoders: ${baseCaps.maxHwDecoders} | FP16: ${baseCaps.hasFp16Fbo} | Vulkan1.1: ${baseCaps.hasVulkan11}",
                color = Color(0xFFB6C2E2),
                style = MaterialTheme.typography.bodySmall
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Force Unlock Tier 3 Override",
                    color = Color(0xFFE2E8F0),
                    style = MaterialTheme.typography.labelMedium
                )
                Switch(
                    checked = forceOverride,
                    onCheckedChange = { forceOverride = it }
                )
            }
        }
    }
}
