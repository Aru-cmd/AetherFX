package id.ryzaru.effect

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import id.ryzaru.effect.bridge.DeviceCapabilities
import id.ryzaru.effect.bridge.DeviceCapabilityProbe
import id.ryzaru.effect.bridge.EngineSession
import id.ryzaru.effect.bridge.uniffi.RgbaDto
import id.ryzaru.effect.bridge.uniffi.UiEditCommand
import id.ryzaru.effect.bridge.uniffi.UiInterpolation
import id.ryzaru.effect.bridge.uniffi.Vec3Dto
import kotlinx.coroutines.delay
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    StudioDebugViewport()
                }
            }
        }
    }
}

@Composable
private fun StudioDebugViewport() {
    val context = LocalContext.current
    var forceOverride by remember { mutableStateOf(false) }
    val baseCaps: DeviceCapabilities = remember { DeviceCapabilityProbe.probe(context) }

    val sessionResult: Result<EngineSession> = remember {
        runCatching { EngineSession() }
    }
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Engine Initialization Error",
                color = Color(0xFFFF6B6B),
                style = MaterialTheme.typography.titleMedium
            )
            Button(
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("AetherFX Init Error", trace))
                    Toast.makeText(context, "Error log copied", Toast.LENGTH_SHORT).show()
                }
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
                    .verticalScroll(rememberScrollState())
            )
        }
        return
    }

    val session = sessionResult.getOrThrow()
    val stateVersion by session.stateVersion.collectAsState()
    val rootCompId = remember(session) { session.uiEngine.getRootCompId() }
    val catalogSize = remember(session) { session.uiEngine.listEffectCatalog().size }

    // Seed one keyframed animated Solid layer so Scene Graph + Bezier + GLES3 shaders render live
    LaunchedEffect(session, rootCompId) {
        runCatching {
            val initial = session.uiEngine.getTimelineSnapshot(rootCompId)
            if (initial.layers.isEmpty()) {
                session.uiEngine.beginTransaction("Seed Starter Scene")
                session.uiEngine.dispatchCommand(
                    UiEditCommand.AddSolidLayer(
                        compId = rootCompId,
                        name = "Hero Card",
                        trackIndex = 0,
                        inPointUs = 0L,
                        outPointUs = 10_000_000L,
                        color = RgbaDto(0.32f, 0.56f, 0.98f, 1.0f),
                    )
                )
                val seeded = session.uiEngine.getTimelineSnapshot(rootCompId)
                val heroId = seeded.layers.firstOrNull()?.layerId
                if (heroId != null) {
                    session.uiEngine.dispatchCommand(
                        UiEditCommand.SetLayerRotation(
                            compId = rootCompId,
                            layerId = heroId,
                            rotation = Vec3Dto(0f, 0f, 0f),
                            keyframeTimeUs = 0L,
                            easing = UiInterpolation.Linear,
                        )
                    )
                    session.uiEngine.dispatchCommand(
                        UiEditCommand.SetLayerRotation(
                            compId = rootCompId,
                            layerId = heroId,
                            rotation = Vec3Dto(0f, 0f, 360f),
                            keyframeTimeUs = 10_000_000L,
                            easing = UiInterpolation.Linear,
                        )
                    )
                    session.uiEngine.dispatchCommand(
                        UiEditCommand.SetLayerScale(
                            compId = rootCompId,
                            layerId = heroId,
                            scale = Vec3Dto(0.75f, 0.75f, 1f),
                            keyframeTimeUs = 0L,
                            easing = UiInterpolation.CubicBezier(0.35f, -0.25f, 0.65f, 1.35f),
                        )
                    )
                    session.uiEngine.dispatchCommand(
                        UiEditCommand.SetLayerScale(
                            compId = rootCompId,
                            layerId = heroId,
                            scale = Vec3Dto(1.05f, 1.05f, 1f),
                            keyframeTimeUs = 5_000_000L,
                            easing = UiInterpolation.CubicBezier(0.35f, -0.25f, 0.65f, 1.35f),
                        )
                    )
                    session.uiEngine.dispatchCommand(
                        UiEditCommand.SetLayerScale(
                            compId = rootCompId,
                            layerId = heroId,
                            scale = Vec3Dto(0.75f, 0.75f, 1f),
                            keyframeTimeUs = 10_000_000L,
                            easing = UiInterpolation.Linear,
                        )
                    )
                }
                session.uiEngine.commitTransaction()
            }
        }
    }

    val timeline = remember(session, rootCompId, stateVersion) {
        session.uiEngine.getTimelineSnapshot(rootCompId)
    }
    val topLayerId = timeline.layers.lastOrNull()?.layerId
    val topLayerFxCount = remember(session, topLayerId, stateVersion) {
        topLayerId?.let { id ->
            runCatching { session.uiEngine.getLayerInspector(id, 0L).effects.size }.getOrDefault(0)
        } ?: 0
    }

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
                text = String.format(Locale.US, "AetherFX v0.1-dev · %.1f FPS · %d Core Shaders", fps, catalogSize),
                color = Color.White,
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = "$tierLabel | GLES ${baseCaps.glesMajor}.${baseCaps.glesMinor} | RAM ${baseCaps.totalRamMb} MB | HW Decoders: ${baseCaps.maxHwDecoders} | FP16: ${baseCaps.hasFp16Fbo}",
                color = Color(0xFFB6C2E2),
                style = MaterialTheme.typography.bodySmall
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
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
            Text(
                text = "State v${timeline.stateVersion} · Layers: ${timeline.layers.size} · Top FX: $topLayerFxCount · Magnetic: ${if (timeline.magneticPrimaryTrack) "ON" else "OFF"}",
                color = Color(0xFF93C5FD),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp)
            )
            val btnPad = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    contentPadding = btnPad,
                    onClick = {
                        runCatching {
                            val idx = timeline.layers.size
                            val r = if (idx % 2 == 0) 0.32f else 0.96f
                            val g = if (idx % 2 == 0) 0.56f else 0.42f
                            val b = if (idx % 2 == 0) 0.98f else 0.65f
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.AddSolidLayer(
                                    compId = rootCompId,
                                    name = "Solid ${idx + 1}",
                                    trackIndex = idx,
                                    inPointUs = 0L,
                                    outPointUs = 10_000_000L,
                                    color = RgbaDto(r, g, b, 0.85f),
                                )
                            )
                        }
                    }
                ) {
                    Text("+ Solid")
                }
                OutlinedButton(
                    contentPadding = btnPad,
                    enabled = topLayerId != null,
                    onClick = {
                        val id = topLayerId ?: return@OutlinedButton
                        runCatching {
                            session.uiEngine.beginTransaction("Add Glow & Blur")
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.AddLayerEffect(rootCompId, id, "light.glow")
                            )
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.AddLayerEffect(rootCompId, id, "blur.gaussian")
                            )
                            session.uiEngine.commitTransaction()
                        }
                    }
                ) {
                    Text("+ Glow+Blur")
                }
                OutlinedButton(
                    contentPadding = btnPad,
                    enabled = topLayerId != null,
                    onClick = {
                        val id = topLayerId ?: return@OutlinedButton
                        runCatching {
                            session.uiEngine.beginTransaction("Add Shake & RGB Split")
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.AddLayerEffect(rootCompId, id, "distort.shake")
                            )
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.AddLayerEffect(rootCompId, id, "distort.rgb_split")
                            )
                            session.uiEngine.commitTransaction()
                        }
                    }
                ) {
                    Text("+ Shake+RGB")
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    contentPadding = btnPad,
                    onClick = {
                        runCatching {
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.SetCompMagnetic(
                                    compId = rootCompId,
                                    magnetic = !timeline.magneticPrimaryTrack,
                                )
                            )
                        }
                    }
                ) {
                    Text(if (timeline.magneticPrimaryTrack) "Magnet ON" else "Magnet OFF")
                }
                OutlinedButton(
                    contentPadding = btnPad,
                    enabled = timeline.canUndo,
                    onClick = { runCatching { session.uiEngine.undo() } }
                ) {
                    Text("Undo")
                }
                OutlinedButton(
                    contentPadding = btnPad,
                    enabled = timeline.canRedo,
                    onClick = { runCatching { session.uiEngine.redo() } }
                ) {
                    Text("Redo")
                }
            }
        }
    }
}
