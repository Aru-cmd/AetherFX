package id.ryzaru.effect.editor

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.ryzaru.effect.bridge.EngineSession
import id.ryzaru.effect.bridge.ProxyState
import id.ryzaru.effect.bridge.uniffi.RgbaDto
import id.ryzaru.effect.bridge.uniffi.UiEditCommand
import id.ryzaru.effect.editor.home.SectionLabel
import id.ryzaru.effect.editor.home.studioTextFieldColors
import id.ryzaru.effect.editor.project.ProjectRepository
import id.ryzaru.effect.editor.project.ProjectSummary
import id.ryzaru.effect.editor.project.StudioSettingsState
import id.ryzaru.effect.editor.ui.StudioBadge
import id.ryzaru.effect.editor.ui.StudioButton
import id.ryzaru.effect.editor.ui.StudioChip
import id.ryzaru.effect.editor.ui.StudioColors
import id.ryzaru.effect.editor.ui.StudioDockButton
import id.ryzaru.effect.editor.ui.StudioIconButton
import id.ryzaru.effect.editor.ui.StudioIcons
import id.ryzaru.effect.export.ExportController
import id.ryzaru.effect.export.ExportJobState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class TextSwatch(val label: String, val color: Color, val rgba: RgbaDto)

private val TEXT_SWATCHES = listOf(
    TextSwatch("White", Color(0xFFF8FAFC), RgbaDto(0.97f, 0.98f, 0.99f, 1f)),
    TextSwatch("Amber", Color(0xFFF59E0B), RgbaDto(0.96f, 0.62f, 0.04f, 1f)),
    TextSwatch("Blue", Color(0xFF3B82F6), RgbaDto(0.23f, 0.51f, 0.96f, 1f)),
    TextSwatch("Emerald", Color(0xFF10B981), RgbaDto(0.06f, 0.73f, 0.51f, 1f)),
    TextSwatch("Crimson", Color(0xFFEF4444), RgbaDto(0.94f, 0.27f, 0.27f, 1f)),
)

/**
 * Pro-Studio 3-in-1 Editor Screen (ADR-010, spec_02 §5 + spec_03 §6):
 * Top Studio Bar (Back/Save + Comp Breadcrumb + Undo/Redo + Export) ->
 * Spacious Viewport -> Dedicated Transport & Timecode Strip ->
 * Unified Multi-Track Timeline -> Collapsible Contextual Tool Panel ->
 * Anchored 56dp Contextual Bottom Action Dock.
 */
@Composable
fun EditorScreen(
    session: EngineSession,
    projectId: String,
    projectName: String,
    activeTier: Int,
    settings: StudioSettingsState,
    projectRepository: ProjectRepository,
    onProjectSaved: (ProjectSummary) -> Unit,
    onNavigateHome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val stateVersion by session.stateVersion.collectAsState()
    val exportState by ExportController.state.collectAsState()
    val filmstripRevision by session.filmstripCache.revision.collectAsState()
    val proxyStatuses by session.proxyManager.statuses.collectAsState()
    val rootCompId = remember(session, stateVersion) { session.uiEngine.getRootCompId() }
    val effectCatalog = remember(session) { session.uiEngine.listEffectCatalog() }
    val openedVersion = remember(projectId) { stateVersion }

    var fps by remember { mutableFloatStateOf(0f) }
    var isPlaying by remember { mutableStateOf(false) }
    var playheadUs by remember { mutableLongStateOf(0L) }
    var selectedLayerId by remember { mutableStateOf<String?>(null) }
    var activeToolTab by remember { mutableStateOf<InspectorTab?>(null) }
    var activeEasing by remember { mutableStateOf(QuickEasingPreset.EASE_IN_OUT) }
    var isImporting by remember { mutableStateOf(false) }

    // Dialog states
    var showExportDialog by remember { mutableStateOf(false) }
    var exportShortEdge by remember { mutableIntStateOf(720) }
    var exportFps by remember { mutableIntStateOf(settings.defaultFps.coerceIn(24, 60)) }
    var showAddTextDialog by remember { mutableStateOf(false) }
    var draftText by remember { mutableStateOf("Title") }
    var draftTextSwatch by remember { mutableStateOf(TEXT_SWATCHES[0]) }
    var showApiAdapterDialog by remember { mutableStateOf(false) }

    val timeline = remember(session, rootCompId, stateVersion) {
        session.uiEngine.getTimelineSnapshot(rootCompId)
    }

    val selectedLayer = remember(timeline.layers, selectedLayerId) {
        timeline.layers.firstOrNull { it.layerId == selectedLayerId }
    }

    val selectedInspector = remember(session, selectedLayerId, stateVersion, playheadUs) {
        selectedLayerId?.let { id ->
            runCatching { session.uiEngine.getLayerInspector(id, playheadUs) }.getOrNull()
        }
    }

    val canSplitSelected = selectedLayer != null &&
        playheadUs > selectedLayer.inPointUs &&
        playheadUs < selectedLayer.outPointUs

    fun saveAndNavigateHome() {
        isPlaying = false
        session.setPlaying(false)
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val json = session.exportProjectJson()
                    projectRepository.saveProjectSnapshot(
                        id = projectId,
                        name = projectName,
                        timeline = timeline,
                        aefxJson = json,
                    )
                }.getOrNull()
            }
            if (saved != null) {
                onProjectSaved(saved)
            }
            onNavigateHome()
        }
    }

    BackHandler(enabled = true) {
        if (activeToolTab != null) {
            activeToolTab = null
        } else if (selectedLayerId != null) {
            selectedLayerId = null
        } else {
            saveAndNavigateHome()
        }
    }

    // Pause cleanly at 00:00.00 when opening a project
    LaunchedEffect(projectId) {
        isPlaying = false
        session.setPlaying(false)
        playheadUs = 0L
        session.seekTo(0L)
        session.requestRedraw()
    }

    // Debounced auto-save `.aefx` whenever project edits change stateVersion
    LaunchedEffect(projectId, stateVersion) {
        if (stateVersion == openedVersion) return@LaunchedEffect
        delay(450L)
        val saved = withContext(Dispatchers.IO) {
            runCatching {
                val json = session.exportProjectJson()
                val snap = session.uiEngine.getTimelineSnapshot(session.uiEngine.getRootCompId())
                projectRepository.saveProjectSnapshot(
                    id = projectId,
                    name = projectName,
                    timeline = snap,
                    aefxJson = json,
                )
            }.getOrNull()
        }
        if (saved != null) {
            onProjectSaved(saved)
        }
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
    ) { _ -> /* Non-blocking: ExportService runs cleanly even if notification denied */ }

    val exportSaveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("video/mp4")
    ) { destUri ->
        if (destUri == null) return@rememberLauncherForActivityResult
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        isPlaying = false
        session.setPlaying(false)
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

    // Clear selection & tool panel if selected layer was deleted or undone
    LaunchedEffect(timeline.layers, selectedLayerId) {
        if (selectedLayerId != null && timeline.layers.none { it.layerId == selectedLayerId }) {
            selectedLayerId = null
            activeToolTab = null
        }
    }

    // Sync loop duration with effective composition duration
    LaunchedEffect(timeline.durationUs) {
        session.setLoopDurationUs(timeline.durationUs)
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

    // Pause playback when leaving EditorScreen (EngineSession lifecycle is owned by AetherStudioRoot)
    DisposableEffect(Unit) {
        onDispose { session.setPlaying(false) }
    }

    // Export MP4 Dialog (zero Unicode bullets, pure StudioChip)
    if (showExportDialog) {
        val (w720, h720) = computeExportDimensions(timeline.width, timeline.height, 720)
        val (w1080, h1080) = computeExportDimensions(timeline.width, timeline.height, 1080)
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            containerColor = StudioColors.BgPanel,
            title = {
                Text(
                    text = "Export MP4",
                    color = StudioColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Duration ${EditorMath.formatTimecode(timeline.durationUs, timeline.fpsNum)} · AMediaCodec HW + libx264 fallback",
                        color = StudioColors.TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SectionLabel("OUTPUT RESOLUTION")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StudioChip(
                                label = "720p (${w720}x${h720})",
                                selected = exportShortEdge == 720,
                                onClick = { exportShortEdge = 720 },
                            )
                            StudioChip(
                                label = "1080p (${w1080}x${h1080})",
                                selected = exportShortEdge == 1080,
                                onClick = { exportShortEdge = 1080 },
                            )
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SectionLabel("FRAME RATE")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (candidate in listOf(24, 30, 60)) {
                                StudioChip(
                                    label = "$candidate FPS",
                                    selected = exportFps == candidate,
                                    onClick = { exportFps = candidate },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                StudioButton(
                    text = "Save MP4",
                    icon = StudioIcons.Export,
                    primary = true,
                    compact = true,
                    onClick = {
                        showExportDialog = false
                        val safeTitle = projectName
                            .replace(Regex("[^A-Za-z0-9_-]"), "_")
                            .take(24)
                            .ifBlank { "AetherFX" }
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                        exportSaveLauncher.launch("${safeTitle}_$stamp.mp4")
                    },
                )
            },
            dismissButton = {
                StudioButton(
                    text = "Cancel",
                    compact = true,
                    onClick = { showExportDialog = false },
                )
            },
        )
    }

    // Add Text Layer Dialog
    if (showAddTextDialog) {
        AlertDialog(
            onDismissRequest = { showAddTextDialog = false },
            containerColor = StudioColors.BgPanel,
            title = {
                Text(
                    text = "Add Text Layer",
                    color = StudioColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = draftText,
                        onValueChange = { draftText = it },
                        singleLine = true,
                        label = { Text("Text Content", fontSize = 11.sp) },
                        colors = studioTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SectionLabel("COLOR")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (sw in TEXT_SWATCHES) {
                            val chosen = draftTextSwatch == sw
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(sw.color)
                                    .border(
                                        width = if (chosen) 2.dp else 1.dp,
                                        color = if (chosen) StudioColors.AccentBlue else StudioColors.BorderStrong,
                                        shape = RoundedCornerShape(4.dp),
                                    )
                                    .clickable { draftTextSwatch = sw },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                StudioButton(
                    text = "Add Text",
                    primary = true,
                    compact = true,
                    onClick = {
                        val content = draftText.trim().ifEmpty { "Title" }
                        showAddTextDialog = false
                        runCatching {
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.AddTextLayer(
                                    compId = timeline.compId,
                                    text = content,
                                    trackIndex = 1,
                                    inPointUs = playheadUs,
                                    outPointUs = playheadUs + 3_000_000L,
                                    fontSize = 64f,
                                    color = draftTextSwatch.rgba,
                                )
                            )
                        }
                    },
                )
            },
            dismissButton = {
                StudioButton(
                    text = "Cancel",
                    compact = true,
                    onClick = { showAddTextDialog = false },
                )
            },
        )
    }

    // Optional BYOK API Connector Info Dialog (only reachable when user enabled BYOK in Settings)
    if (showApiAdapterDialog) {
        AlertDialog(
            onDismissRequest = { showApiAdapterDialog = false },
            containerColor = StudioColors.BgPanel,
            title = {
                Text(
                    text = "API Adapter (BYOK)",
                    color = StudioColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Protocol: ${settings.apiProtocol}\nModel: ${settings.apiModel}\nKeystore Key: ${if (settings.hasStoredApiKey) "Configured" else "Not set"}",
                        color = StudioColors.TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                    )
                    Text(
                        text = "Structured cloud tasks (subtitles, easing/preset JSON generation, transcript cuts) are wired to this BYOK adapter in ADR-011 without bundling local weights.",
                        color = StudioColors.TextMuted,
                        fontSize = 11.sp,
                    )
                }
            },
            confirmButton = {
                StudioButton(
                    text = "Close",
                    compact = true,
                    onClick = { showApiAdapterDialog = false },
                )
            },
        )
    }

    val panelOpen = selectedInspector != null && activeToolTab != null

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(StudioColors.BgVoid),
    ) {
        // 1. Compact Top Studio Bar (44dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .background(StudioColors.BgPanel)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StudioIconButton(
                    icon = StudioIcons.ArrowLeft,
                    contentDescription = "Save and Back to Projects",
                    onClick = { saveAndNavigateHome() },
                    size = 32.dp,
                    iconSize = 17.dp,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = projectName,
                            color = StudioColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(
                            imageVector = StudioIcons.ChevronRight,
                            contentDescription = null,
                            tint = StudioColors.TextMuted,
                            modifier = Modifier.size(11.dp),
                        )
                        Text(
                            text = timeline.compName,
                            color = StudioColors.TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = "${timeline.width}x${timeline.height} · ${timeline.fpsNum}p${if (isImporting) " · Importing..." else ""}",
                        color = StudioColors.TextMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp,
                        maxLines = 1,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                StudioIconButton(
                    icon = StudioIcons.Undo,
                    contentDescription = "Undo",
                    enabled = timeline.canUndo,
                    onClick = { runCatching { session.uiEngine.undo() } },
                    size = 30.dp,
                    iconSize = 16.dp,
                )
                StudioIconButton(
                    icon = StudioIcons.Redo,
                    contentDescription = "Redo",
                    enabled = timeline.canRedo,
                    onClick = { runCatching { session.uiEngine.redo() } },
                    size = 30.dp,
                    iconSize = 16.dp,
                )
                Spacer(modifier = Modifier.width(2.dp))
                StudioButton(
                    text = "Export",
                    icon = StudioIcons.Export,
                    primary = true,
                    compact = true,
                    enabled = exportState !is ExportJobState.Running,
                    onClick = { showExportDialog = true },
                )
            }
        }

        HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)

        // 1b. Non-blocking Smart Proxy 540p All-Intra background strip (spec_03 §7.2)
        val activeProxyJobs = remember(proxyStatuses) {
            proxyStatuses.values.filter {
                it.state == ProxyState.GENERATING || it.state == ProxyState.QUEUED
            }
        }
        if (activeProxyJobs.isNotEmpty()) {
            val currentProxy = activeProxyJobs.firstOrNull { it.state == ProxyState.GENERATING }
                ?: activeProxyJobs.first()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
                    .background(StudioColors.BgElevated)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "SMART PROXY 540P ALL-INTRA · ${currentProxy.progressPct}% (${activeProxyJobs.size} pending)",
                    color = StudioColors.AccentBlue,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                StudioIconButton(
                    icon = StudioIcons.Close,
                    contentDescription = "Cancel Proxy Generation",
                    tint = StudioColors.TextSecondary,
                    size = 22.dp,
                    iconSize = 13.dp,
                    onClick = { session.proxyManager.cancelAll() },
                )
            }
            HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)
        }

        // 2. Live Foreground Export Progress / Status Strip
        when (val st = exportState) {
            is ExportJobState.Running -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(StudioColors.AccentBlueSubtle)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "EXPORT MP4 · ${st.progressPct}% (${st.currentFrame}/${st.totalFrames})",
                            color = StudioColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        StudioIconButton(
                            icon = StudioIcons.Close,
                            contentDescription = "Cancel Export",
                            tint = Color(0xFFFCA5A5),
                            size = 24.dp,
                            iconSize = 14.dp,
                            onClick = { ExportController.requestCancel(context) },
                        )
                    }
                    LinearProgressIndicator(
                        progress = { (st.progressPct / 100f).coerceIn(0f, 1f) },
                        color = StudioColors.AccentBlue,
                        trackColor = StudioColors.BgPanel,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            is ExportJobState.Completed -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(StudioColors.AccentSuccessSubtle)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "MP4 export completed successfully.",
                        color = Color(0xFFD1FAE5),
                        fontSize = 11.sp,
                    )
                    StudioIconButton(
                        icon = StudioIcons.Close,
                        contentDescription = "Dismiss",
                        size = 24.dp,
                        iconSize = 14.dp,
                        onClick = { ExportController.dismissTerminalState() },
                    )
                }
            }

            is ExportJobState.Failed -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(StudioColors.AccentDangerSubtle)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Export failed: ${st.message.take(70)}",
                        color = Color(0xFFFECACA),
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f),
                    )
                    StudioIconButton(
                        icon = StudioIcons.Close,
                        contentDescription = "Dismiss",
                        size = 24.dp,
                        iconSize = 14.dp,
                        onClick = { ExportController.dismissTerminalState() },
                    )
                }
            }

            is ExportJobState.Cancelled -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(StudioColors.BgElevated)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Export cancelled.", color = StudioColors.TextSecondary, fontSize = 11.sp)
                    StudioIconButton(
                        icon = StudioIcons.Close,
                        contentDescription = "Dismiss",
                        size = 24.dp,
                        iconSize = 14.dp,
                        onClick = { ExportController.dismissTerminalState() },
                    )
                }
            }

            ExportJobState.Idle -> Unit
        }

        // 3. Spacious GPU Preview Viewport with unobtrusive telemetry badge
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(if (panelOpen) 1f else 1.25f),
        ) {
            ViewportCanvas(
                session = session,
                compId = rootCompId,
                compWidth = timeline.width,
                compHeight = timeline.height,
                playheadUs = playheadUs,
                selectedInspector = selectedInspector,
                activeEasing = activeEasing.interp,
                modifier = Modifier.fillMaxSize(),
            )

            // Minimal HUD telemetry overlay (top-left of viewport canvas)
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(StudioColors.BgVoid.copy(alpha = 0.72f))
                    .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = String.format(Locale.US, "%.0f FPS · T%d", fps, activeTier),
                    color = StudioColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                )
            }
        }

        HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)

        // 4. Dedicated Transport & Timecode Strip (38dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .background(StudioColors.BgPanel)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // Monospace Timecode
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = EditorMath.formatTimecode(playheadUs, timeline.fpsNum),
                    color = StudioColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = " / ${EditorMath.formatTimecode(timeline.durationUs, timeline.fpsNum)}",
                    color = StudioColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                )
            }

            // Central Play / Pause Transport Button
            Box(
                modifier = Modifier
                    .width(40.dp)
                    .height(28.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (isPlaying) StudioColors.AccentBlueSubtle else StudioColors.BgElevated)
                    .border(
                        width = 1.dp,
                        color = if (isPlaying) StudioColors.AccentBlue else StudioColors.BorderStrong,
                        shape = RoundedCornerShape(5.dp),
                    )
                    .clickable {
                        val next = !isPlaying
                        isPlaying = next
                        session.setPlaying(next)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isPlaying) StudioIcons.Pause else StudioIcons.Play,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = if (isPlaying) StudioColors.AccentBlue else StudioColors.TextPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }

            // Right: Magnetic Spine Toggle & Deselect
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .height(26.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(
                            if (timeline.magneticPrimaryTrack) StudioColors.AccentBlueSubtle
                            else StudioColors.BgElevated
                        )
                        .border(
                            width = 1.dp,
                            color = if (timeline.magneticPrimaryTrack) StudioColors.AccentBlue
                            else StudioColors.BorderSubtle,
                            shape = RoundedCornerShape(4.dp),
                        )
                        .clickable {
                            runCatching {
                                session.uiEngine.dispatchCommand(
                                    UiEditCommand.SetCompMagnetic(
                                        compId = timeline.compId,
                                        magnetic = !timeline.magneticPrimaryTrack,
                                    )
                                )
                            }
                        }
                        .padding(horizontal = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = StudioIcons.Magnet,
                        contentDescription = "Magnetic Track 0",
                        tint = if (timeline.magneticPrimaryTrack) StudioColors.AccentBlue else StudioColors.TextMuted,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = "MAG",
                        color = if (timeline.magneticPrimaryTrack) StudioColors.TextPrimary else StudioColors.TextMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                if (selectedLayerId != null) {
                    Spacer(modifier = Modifier.width(6.dp))
                    StudioIconButton(
                        icon = StudioIcons.Close,
                        contentDescription = "Clear Layer Selection",
                        onClick = {
                            selectedLayerId = null
                            activeToolTab = null
                        },
                        size = 26.dp,
                        iconSize = 14.dp,
                        tint = StudioColors.TextSecondary,
                    )
                }
            }
        }

        HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)

        // 5. Multi-Track 60fps Unified Timeline
        UnifiedTimeline(
            session = session,
            timeline = timeline,
            playheadUs = playheadUs,
            selectedLayerId = selectedLayerId,
            filmstripRevision = filmstripRevision,
            filmstripLookup = { assetKey -> session.filmstripCache.getStrip(assetKey) },
            onScrubPlayhead = { tUs ->
                if (isPlaying) {
                    isPlaying = false
                    session.setPlaying(false)
                }
                playheadUs = tUs
                session.seekTo(tUs)
            },
            onSelectLayer = { id ->
                selectedLayerId = id
                if (id == null) {
                    activeToolTab = null
                }
            },
            modifier = if (panelOpen) {
                Modifier
                    .fillMaxWidth()
                    .height(166.dp)
            } else {
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
            },
        )

        // 6. Collapsible Contextual Tool Panel (rendered only when a tool tab is toggled open)
        if (panelOpen) {
            QuickInspector(
                session = session,
                timeline = timeline,
                playheadUs = playheadUs,
                selectedInspector = selectedInspector!!,
                activeTab = activeToolTab!!,
                effectCatalog = effectCatalog,
                proxyStatuses = proxyStatuses,
                activeEasing = activeEasing,
                onSelectEasing = { activeEasing = it },
                onClosePanel = { activeToolTab = null },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp),
            )
        }

        HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)

        // 7. Anchored 56dp Contextual Bottom Action Dock
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .background(StudioColors.BgPanel)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (selectedLayer == null) {
                val idx = timeline.layers.size + 1
                val inUs = playheadUs
                val outUs = playheadUs + 3_000_000L

                StudioDockButton(
                    icon = StudioIcons.Video,
                    label = "Video",
                    onClick = { videoPicker.launch(arrayOf("video/*")) },
                )
                StudioDockButton(
                    icon = StudioIcons.Image,
                    label = "Image",
                    onClick = { imagePicker.launch(arrayOf("image/*")) },
                )
                StudioDockButton(
                    icon = StudioIcons.Audio,
                    label = "Audio",
                    onClick = { audioPicker.launch(arrayOf("audio/*")) },
                )
                StudioDockButton(
                    icon = StudioIcons.TextType,
                    label = "Text",
                    onClick = {
                        draftText = "Title $idx"
                        showAddTextDialog = true
                    },
                )
                StudioDockButton(
                    icon = StudioIcons.Layers,
                    label = "Solid",
                    onClick = {
                        val palette = listOf(
                            RgbaDto(0.23f, 0.51f, 0.96f, 1f),
                            RgbaDto(0.08f, 0.72f, 0.65f, 1f),
                            RgbaDto(0.96f, 0.62f, 0.04f, 1f),
                            RgbaDto(0.39f, 0.45f, 0.55f, 1f),
                        )
                        runCatching {
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.AddSolidLayer(
                                    compId = timeline.compId,
                                    name = "Solid $idx",
                                    trackIndex = if (timeline.layers.none { it.trackIndex == 0 }) 0 else 1,
                                    inPointUs = inUs,
                                    outPointUs = outUs,
                                    color = palette[idx % palette.size],
                                )
                            )
                        }
                    },
                )
                StudioDockButton(
                    icon = StudioIcons.AdjustContrast,
                    label = "Adjust",
                    onClick = {
                        runCatching {
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.AddAdjustmentLayer(
                                    compId = timeline.compId,
                                    name = "Adjust $idx",
                                    trackIndex = 2,
                                    inPointUs = inUs,
                                    outPointUs = outUs,
                                )
                            )
                        }
                    },
                )
                if (settings.apiEnabled) {
                    StudioDockButton(
                        icon = StudioIcons.Plug,
                        label = "API",
                        onClick = { showApiAdapterDialog = true },
                    )
                }
            } else {
                StudioDockButton(
                    icon = StudioIcons.Scissors,
                    label = "Split",
                    enabled = canSplitSelected,
                    onClick = {
                        runCatching {
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.SplitLayer(
                                    compId = timeline.compId,
                                    layerId = selectedLayer.layerId,
                                    splitTimeUs = playheadUs,
                                )
                            )
                        }
                    },
                )
                StudioDockButton(
                    icon = StudioIcons.TransformMove,
                    label = "Transform",
                    active = activeToolTab == InspectorTab.TRANSFORM,
                    onClick = {
                        activeToolTab = if (activeToolTab == InspectorTab.TRANSFORM) null else InspectorTab.TRANSFORM
                    },
                )
                StudioDockButton(
                    icon = StudioIcons.ApertureFx,
                    label = "Effects",
                    active = activeToolTab == InspectorTab.EFFECTS,
                    onClick = {
                        activeToolTab = if (activeToolTab == InspectorTab.EFFECTS) null else InspectorTab.EFFECTS
                    },
                )
                StudioDockButton(
                    icon = StudioIcons.OpacityDrop,
                    label = "Opacity",
                    active = activeToolTab == InspectorTab.OPACITY,
                    onClick = {
                        activeToolTab = if (activeToolTab == InspectorTab.OPACITY) null else InspectorTab.OPACITY
                    },
                )
                StudioDockButton(
                    icon = StudioIcons.SpeedGauge,
                    label = "Speed",
                    active = activeToolTab == InspectorTab.SPEED,
                    onClick = {
                        activeToolTab = if (activeToolTab == InspectorTab.SPEED) null else InspectorTab.SPEED
                    },
                )
                StudioDockButton(
                    icon = if (selectedLayer.visible) StudioIcons.Eye else StudioIcons.EyeOff,
                    label = if (selectedLayer.visible) "Hide" else "Show",
                    active = !selectedLayer.visible,
                    onClick = {
                        runCatching {
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.SetLayerVisibility(
                                    compId = timeline.compId,
                                    layerId = selectedLayer.layerId,
                                    visible = !selectedLayer.visible,
                                )
                            )
                        }
                    },
                )
                StudioDockButton(
                    icon = StudioIcons.Duplicate,
                    label = "Duplicate",
                    onClick = {
                        runCatching {
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.DuplicateLayer(
                                    compId = timeline.compId,
                                    layerId = selectedLayer.layerId,
                                )
                            )
                        }
                    },
                )
                StudioDockButton(
                    icon = StudioIcons.Trash,
                    label = "Delete",
                    danger = true,
                    onClick = {
                        runCatching {
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.DeleteLayer(
                                    compId = timeline.compId,
                                    layerId = selectedLayer.layerId,
                                )
                            )
                            selectedLayerId = null
                            activeToolTab = null
                        }
                    },
                )
            }
        }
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
