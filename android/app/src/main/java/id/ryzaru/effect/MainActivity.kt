package id.ryzaru.effect

import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import id.ryzaru.effect.bridge.DeviceCapabilities
import id.ryzaru.effect.bridge.DeviceCapabilityProbe
import id.ryzaru.effect.bridge.EngineSession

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
    val caps: DeviceCapabilities = remember { DeviceCapabilityProbe.probe(context) }
    val session = remember {
        EngineSession().apply { applyCapabilities(caps) }
    }

    DisposableEffect(Unit) {
        onDispose { session.close() }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            val rect = holder.surfaceFrame
                            session.attachSurface(holder.surface, rect.width().coerceAtLeast(1), rect.height().coerceAtLeast(1))
                        }

                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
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
                .background(Color(0xAA0E1016))
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Text(
                text = "AetherFX v0.0.1-alpha · Fase 0 Smoke GPU",
                color = Color.White,
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = "${caps.tierLabel} | GLES ${caps.glesMajor}.${caps.glesMinor} | RAM ${caps.totalRamMb} MB | HW Decoders: ${caps.maxHwDecoders} | FP16: ${caps.hasFp16Fbo} | Vulkan1.1: ${caps.hasVulkan11}",
                color = Color(0xFFB6C2E2),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}
