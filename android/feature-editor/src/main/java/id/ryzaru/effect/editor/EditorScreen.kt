package id.ryzaru.effect.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.ryzaru.effect.bridge.DeviceCapabilities
import id.ryzaru.effect.bridge.EngineSession
import id.ryzaru.effect.bridge.uniffi.RgbaDto
import id.ryzaru.effect.bridge.uniffi.UiEditCommand
import id.ryzaru.effect.bridge.uniffi.UiInterpolation
import id.ryzaru.effect.bridge.uniffi.Vec3Dto
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Main 3-in-1 Studio Editor Screen (spec_02 §5):
 * Top Studio HUD + ViewportCanvas (~45%) + UnifiedTimeline (~30%) + QuickInspector (~25%).
 */
@Composable
fun EditorScreen(
    session: EngineSession,
    baseCaps: DeviceCapabilities,
    modifier: Modifier = Modifier,
) {
    val stateVersion by session.stateVersion.collectAsState()
    val rootCompId = remember(session) { session.uiEngine.getRootCompId() }
    val effectCatalog = remember(session) { session.uiEngine.listEffectCatalog() }

    var forceOverride by remember { mutableStateOf(false) }
    var activeTier by remember { mutableIntStateOf(session.applyCapabilities(baseCaps)) }
    var fps by remember { mutableFloatStateOf(0f) }
    var isPlaying by remember { mutableStateOf(true) }
    var playheadUs by remember { mutableLongStateOf(0L) }
    var selectedLayerId by remember { mutableStateOf<String?>(null) }
    var activeEasing by remember { mutableStateOf(QuickEasingPreset.EASE_IN_OUT) }

    // Seed starter animated Solid card so Viewport + Timeline + Gizmos work live on launch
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
                    selectedLayerId = heroId
                }
                session.uiEngine.commitTransaction()
            }
        }
    }

    val timeline = remember(session, rootCompId, stateVersion) {
        session.uiEngine.getTimelineSnapshot(rootCompId)
    }

    // Clear selection if selected layer was deleted or undone
    LaunchedEffect(timeline.layers, selectedLayerId) {
        if (selectedLayerId != null && timeline.layers.none { it.layerId == selectedLayerId }) {
            selectedLayerId = null
        }
    }

    // Keep native render loop duration synced with effective composition duration
    LaunchedEffect(timeline.durationUs) {
        session.setLoopDurationUs(timeline.durationUs)
    }

    LaunchedEffect(forceOverride) {
        activeTier = session.applyCapabilities(baseCaps.copy(forceUnlockOverride = forceOverride))
    }

    // 60Hz Choreographer-synced atomic playhead sync while playing
    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            withFrameNanos {
                playheadUs = session.getPlayheadUs()
            }
        }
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

    val selectedInspector = remember(session, selectedLayerId, stateVersion, playheadUs) {
        selectedLayerId?.let { id ->
            runCatching { session.uiEngine.getLayerInspector(id, playheadUs) }.getOrNull()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0A0C12))
    ) {
        // Slim Studio Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF101420))
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    text = String.format(
                        Locale.US,
                        "AetherFX v0.1 · %.0f FPS · T%d",
                        fps,
                        activeTier,
                    ),
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "${timeline.width}x${timeline.height} @ ${timeline.fpsNum}fps · GLES ${baseCaps.glesMajor}.${baseCaps.glesMinor} · ${effectCatalog.size} Core FX",
                    color = Color(0xFF94A3B8),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "T3 Override",
                    color = Color(0xFFCBD5E1),
                    fontSize = 10.sp,
                )
                Switch(
                    checked = forceOverride,
                    onCheckedChange = { forceOverride = it },
                )
            }
        }

        // Top ~45%: GPU Viewport + Interactive Touch Gizmos & Snap Guides
        ViewportCanvas(
            session = session,
            compId = rootCompId,
            compWidth = timeline.width,
            compHeight = timeline.height,
            playheadUs = playheadUs,
            selectedInspector = selectedInspector,
            activeEasing = activeEasing.interp,
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.44f),
        )

        // Middle ~30%: Unified Multi-Track 60fps Timeline (Magnetic Spine + Overlays + Audio)
        UnifiedTimeline(
            session = session,
            timeline = timeline,
            playheadUs = playheadUs,
            isPlaying = isPlaying,
            selectedLayerId = selectedLayerId,
            onTogglePlay = {
                val next = !isPlaying
                isPlaying = next
                session.setPlaying(next)
            },
            onScrubPlayhead = { tUs ->
                if (isPlaying) {
                    isPlaying = false
                    session.setPlaying(false)
                }
                playheadUs = tUs
                session.seekTo(tUs)
            },
            onSelectLayer = { id -> selectedLayerId = id },
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.31f),
        )

        // Bottom ~25%: Progressive-Depth QuickInspector
        QuickInspector(
            session = session,
            timeline = timeline,
            playheadUs = playheadUs,
            selectedInspector = selectedInspector,
            effectCatalog = effectCatalog,
            activeEasing = activeEasing,
            onSelectEasing = { activeEasing = it },
            onClearSelection = { selectedLayerId = null },
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.25f),
        )
    }
}
