package id.ryzaru.effect.editor

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
import id.ryzaru.effect.export.ExportController
import id.ryzaru.effect.export.ExportJobState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Main 3-in-1 Studio Editor Screen (spec_02 §5 + spec_03 §6):
 * Top Studio HUD (New / Export / Tier Override) + Export Banner +
 * ViewportCanvas (~44%) + UnifiedTimeline (~31%) + QuickInspector (~25%).
 */
@Composable
fun EditorScreen(
    session: EngineSession,
    baseCaps: DeviceCapabilities,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val stateVersion by session.stateVersion.collectAsState()
    val exportState by ExportController.state.collectAsState()
    val rootCompId = remember(session, stateVersion) { session.uiEngine.getRootCompId() }
    val effectCatalog = remember(session) { session.uiEngine.listEffectCatalog() }

    var forceOverride by remember { mutableStateOf(false) }
    var activeTier by remember { mutableIntStateOf(session.applyCapabilities(baseCaps)) }
    var fps by remember { mutableFloatStateOf(0f) }
    var isPlaying by remember { mutableStateOf(true) }
    var playheadUs by remember { mutableLongStateOf(0L) }
    var selectedLayerId by remember { mutableStateOf<String?>(null) }
    var activeEasing by remember { mutableStateOf(QuickEasingPreset.EASE_IN_OUT) }
    var seededOnce by remember { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(false) }

    // Export Dialog state
    var showExportDialog by remember { mutableStateOf(false) }
    var exportShortEdge by remember { mutableIntStateOf(720) }
    var exportFps by remember { mutableIntStateOf(30) }

    // Seed starter animated Solid card once on launch so viewport works immediately
    LaunchedEffect(session) {
        if (seededOnce) return@LaunchedEffect
        seededOnce = true
        runCatching {
            val compId = session.uiEngine.getRootCompId()
            val initial = session.uiEngine.getTimelineSnapshot(compId)
            if (initial.layers.isEmpty()) {
                session.uiEngine.beginTransaction("Seed Starter Scene")
                session.uiEngine.dispatchCommand(
                    UiEditCommand.AddSolidLayer(
                        compId = compId,
                        name = "Hero Card",
                        trackIndex = 0,
                        inPointUs = 0L,
                        outPointUs = 10_000_000L,
                        color = RgbaDto(0.32f, 0.56f, 0.98f, 1.0f),
                    )
                )
                val seeded = session.uiEngine.getTimelineSnapshot(compId)
                val heroId = seeded.layers.firstOrNull()?.layerId
                if (heroId != null) {
                    session.uiEngine.dispatchCommand(
                        UiEditCommand.SetLayerRotation(
                            compId = compId,
                            layerId = heroId,
                            rotation = Vec3Dto(0f, 0f, 0f),
                            keyframeTimeUs = 0L,
                            easing = UiInterpolation.Linear,
                        )
                    )
                    session.uiEngine.dispatchCommand(
                        UiEditCommand.SetLayerRotation(
                            compId = compId,
                            layerId = heroId,
                            rotation = Vec3Dto(0f, 0f, 360f),
                            keyframeTimeUs = 10_000_000L,
                            easing = UiInterpolation.Linear,
                        )
                    )
                    session.uiEngine.dispatchCommand(
                        UiEditCommand.SetLayerScale(
                            compId = compId,
                            layerId = heroId,
                            scale = Vec3Dto(0.75f, 0.75f, 1f),
                            keyframeTimeUs = 0L,
                            easing = UiInterpolation.CubicBezier(0.35f, -0.25f, 0.65f, 1.35f),
                        )
                    )
                    session.uiEngine.dispatchCommand(
                        UiEditCommand.SetLayerScale(
                            compId = compId,
                            layerId = heroId,
                            scale = Vec3Dto(1.05f, 1.05f, 1f),
                            keyframeTimeUs = 5_000_000L,
                            easing = UiInterpolation.CubicBezier(0.35f, -0.25f, 0.65f, 1.35f),
                        )
                    )
                    session.uiEngine.dispatchCommand(
                        UiEditCommand.SetLayerScale(
                            compId = compId,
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

    // SAF / Photo Picker Launchers (zero storage permission prompts on API 28-35, ADR-007)
    val videoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        isImporting = true
        scope.launch {
            val res = session.importMediaUri(
                compId = timeline.compId,
                uri = uri,
                forcedKind = "video",
                preferredTrack = 0,
                inPointUs = playheadUs,
            )
            isImporting = false
            res.onSuccess { dto ->
                selectedLayerId = dto.layerId
                Toast.makeText(context, "Video added", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, "Import error: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        isImporting = true
        scope.launch {
            val maxEdge = if (activeTier <= 1) 1536 else 2048
            val res = session.importMediaUri(
                compId = timeline.compId,
                uri = uri,
                forcedKind = "image",
                preferredTrack = 1,
                inPointUs = playheadUs,
                maxImageEdge = maxEdge,
            )
            isImporting = false
            res.onSuccess { dto ->
                selectedLayerId = dto.layerId
                Toast.makeText(context, "Image added", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, "Import error: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val audioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        isImporting = true
        scope.launch {
            val res = session.importMediaUri(
                compId = timeline.compId,
                uri = uri,
                forcedKind = "audio",
                preferredTrack = -1,
                inPointUs = playheadUs,
            )
            isImporting = false
            res.onSuccess { dto ->
                selectedLayerId = dto.layerId
                Toast.makeText(context, "Audio added (decoding 48kHz)", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, "Audio import error: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> /* Non-blocking: ExportService still runs cleanly even if notification denied */ }

    val exportSaveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("video/mp4")
    ) { destUri ->
        if (destUri == null) return@rememberLauncherForActivityResult
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        isPlaying = false
        val (outW, outH) = computeExportDimensions(
            compW = timeline.width,
            compH = timeline.height,
            shortEdge = exportShortEdge,
        )
        val started = ExportController.startExport(
            context = context,
            session = session,
            outputUri = destUri,
            exportWidth = outW,
            exportHeight = outH,
            fps = exportFps,
            durationUs = timeline.durationUs,
        )
        if (!started) {
            Toast.makeText(context, "Export already running", Toast.LENGTH_SHORT).show()
        }
    }

    // Clear selection if selected layer was deleted or undone
    LaunchedEffect(timeline.layers, selectedLayerId) {
        if (selectedLayerId != null && timeline.layers.none { it.layerId == selectedLayerId }) {
            selectedLayerId = null
        }
    }

    // Keep native render loop & Oboe master clock loop duration synced with effective composition duration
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

    if (showExportDialog) {
        val (w720, h720) = computeExportDimensions(timeline.width, timeline.height, 720)
        val (w1080, h1080) = computeExportDimensions(timeline.width, timeline.height, 1080)
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            title = { Text("Export WYSIWYG MP4", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Duration: ${String.format(Locale.US, "%.2fs", timeline.durationUs / 1_000_000.0)} · Hardware AMediaCodec + libx264 fallback",
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8),
                    )
                    Text("Resolution", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val is720 = exportShortEdge == 720
                        OutlinedButton(
                            onClick = { exportShortEdge = 720 },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = if (is720) "● 720p (${w720}x${h720})" else "720p (${w720}x${h720})",
                                fontSize = 11.sp,
                            )
                        }
                        OutlinedButton(
                            onClick = { exportShortEdge = 1080 },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = if (!is720) "● 1080p (${w1080}x${h1080})" else "1080p (${w1080}x${h1080})",
                                fontSize = 11.sp,
                            )
                        }
                    }
                    Text("Frame Rate", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { exportFps = 30 },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Text(if (exportFps == 30) "● 30 FPS" else "30 FPS", fontSize = 11.sp)
                        }
                        OutlinedButton(
                            onClick = { exportFps = 60 },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Text(if (exportFps == 60) "● 60 FPS" else "60 FPS", fontSize = 11.sp)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showExportDialog = false
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                        exportSaveLauncher.launch("AetherFX_$stamp.mp4")
                    }
                ) {
                    Text("Choose File & Export")
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportDialog = false }) {
                    Text("Cancel")
                }
            },
        )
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
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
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
                    text = "${timeline.width}x${timeline.height} · GLES ${baseCaps.glesMajor}.${baseCaps.glesMinor}${if (isImporting) " · Importing..." else ""}",
                    color = Color(0xFF94A3B8),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    onClick = {
                        selectedLayerId = null
                        isPlaying = false
                        playheadUs = 0L
                        session.resetProject(1080, 1920, 30)
                        Toast.makeText(context, "New blank project", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text("New", fontSize = 11.sp)
                }
                Button(
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    enabled = exportState !is ExportJobState.Running,
                    onClick = { showExportDialog = true },
                ) {
                    Text("Export", fontSize = 11.sp)
                }
                Text(
                    text = "T3",
                    color = Color(0xFFCBD5E1),
                    fontSize = 10.sp,
                )
                Switch(
                    checked = forceOverride,
                    onCheckedChange = { forceOverride = it },
                )
            }
        }

        // Live Foreground Export Progress / Completion Banner
        when (val st = exportState) {
            is ExportJobState.Running -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF172554))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Exporting MP4 · ${st.progressPct}% (${st.currentFrame}/${st.totalFrames})",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        TextButton(
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            onClick = { ExportController.requestCancel(context) },
                        ) {
                            Text("Cancel", color = Color(0xFFFCA5A5), fontSize = 11.sp)
                        }
                    }
                    LinearProgressIndicator(
                        progress = { (st.progressPct / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            is ExportJobState.Completed -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF14532D))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("MP4 Export complete!", color = Color(0xFFDCFCE7), fontSize = 11.sp)
                    TextButton(onClick = { ExportController.dismissTerminalState() }) {
                        Text("OK", color = Color.White, fontSize = 11.sp)
                    }
                }
            }
            is ExportJobState.Failed -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF7F1D1D))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Export failed: ${st.message.take(70)}",
                        color = Color(0xFFFEE2E2),
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { ExportController.dismissTerminalState() }) {
                        Text("Dismiss", color = Color.White, fontSize = 11.sp)
                    }
                }
            }
            is ExportJobState.Cancelled -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF334155))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Export cancelled.", color = Color.White, fontSize = 11.sp)
                    TextButton(onClick = { ExportController.dismissTerminalState() }) {
                        Text("Dismiss", color = Color.White, fontSize = 11.sp)
                    }
                }
            }
            ExportJobState.Idle -> Unit
        }

        // Top ~44%: GPU Viewport + Interactive Touch Gizmos & Snap Guides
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

        // Middle ~31%: Unified Multi-Track 60fps Timeline (Magnetic Spine + Overlays + Audio)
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
            onPickVideo = { videoPicker.launch(arrayOf("video/*")) },
            onPickImage = { imagePicker.launch(arrayOf("image/*")) },
            onPickAudio = { audioPicker.launch(arrayOf("audio/*")) },
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.25f),
        )
    }
}

private fun computeExportDimensions(compW: Int, compH: Int, shortEdge: Int): Pair<Int, Int> {
    val cw = compW.coerceAtLeast(16)
    val ch = compH.coerceAtLeast(16)
    return if (cw <= ch) {
        val w = shortEdge and 1.inv()
        val h = ((ch.toDouble() * w / cw).toInt().coerceAtLeast(16)) and 1.inv()
        w to h
    } else {
        val h = shortEdge and 1.inv()
        val w = ((cw.toDouble() * h / ch).toInt().coerceAtLeast(16)) and 1.inv()
        w to h
    }
}
