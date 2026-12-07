package id.ryzaru.effect.editor.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.ryzaru.effect.bridge.DeviceCapabilities
import id.ryzaru.effect.bridge.uniffi.EffectCatalogEntryDto
import id.ryzaru.effect.editor.EditorMath
import id.ryzaru.effect.editor.project.ProjectSummary
import id.ryzaru.effect.editor.project.StudioSettingsState
import id.ryzaru.effect.editor.ui.StudioBadge
import id.ryzaru.effect.editor.ui.StudioButton
import id.ryzaru.effect.editor.ui.StudioChip
import id.ryzaru.effect.editor.ui.StudioColors
import id.ryzaru.effect.editor.ui.StudioIconButton
import id.ryzaru.effect.editor.ui.StudioIcons
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class HomeTab(val label: String) {
    PROJECTS("Projects"),
    PRESETS("Presets"),
    SETTINGS("Settings"),
}

@Composable
fun HomeScreen(
    projects: List<ProjectSummary>,
    effectCatalog: List<EffectCatalogEntryDto>,
    effectiveCaps: DeviceCapabilities,
    settings: StudioSettingsState,
    onCreateProject: (NewProjectConfig) -> Unit,
    onOpenProject: (ProjectSummary) -> Unit,
    onImportAefx: () -> Unit,
    onRenameProject: (String, String) -> Unit,
    onDuplicateProject: (String) -> Unit,
    onDeleteProject: (String) -> Unit,
    onUpdateGeneralSettings: (defaultFps: Int, defaultMagnetic: Boolean, forceTier3: Boolean) -> Unit,
    onUpdateApiConfig: (enabled: Boolean, protocol: String, baseUrl: String, model: String) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onClearApiKey: () -> Unit,
    onClearTempCache: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var activeTab by remember { mutableStateOf(HomeTab.PROJECTS) }
    var showNewProjectDialog by remember { mutableStateOf(false) }
    var renamingTarget by remember { mutableStateOf<ProjectSummary?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deletingTarget by remember { mutableStateOf<ProjectSummary?>(null) }

    if (showNewProjectDialog) {
        NewProjectDialog(
            defaultSettings = settings,
            defaultProjectIndex = projects.size + 1,
            onDismiss = { showNewProjectDialog = false },
            onCreate = { cfg ->
                showNewProjectDialog = false
                onCreateProject(cfg)
            },
        )
    }

    renamingTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renamingTarget = null },
            containerColor = StudioColors.BgPanel,
            title = {
                Text(
                    text = "Rename Project",
                    color = StudioColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    colors = studioTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                StudioButton(
                    text = "Save",
                    primary = true,
                    compact = true,
                    onClick = {
                        val next = renameText.trim()
                        if (next.isNotEmpty()) {
                            onRenameProject(target.id, next)
                        }
                        renamingTarget = null
                    },
                )
            },
            dismissButton = {
                StudioButton(
                    text = "Cancel",
                    compact = true,
                    onClick = { renamingTarget = null },
                )
            },
        )
    }

    deletingTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingTarget = null },
            containerColor = StudioColors.BgPanel,
            title = {
                Text(
                    text = "Delete Project",
                    color = StudioColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Text(
                    text = "Remove \"${target.name}\" and its local .aefx project file? Source media files on device remain untouched.",
                    color = StudioColors.TextSecondary,
                    fontSize = 12.sp,
                )
            },
            confirmButton = {
                StudioButton(
                    text = "Delete",
                    danger = true,
                    compact = true,
                    onClick = {
                        onDeleteProject(target.id)
                        deletingTarget = null
                    },
                )
            },
            dismissButton = {
                StudioButton(
                    text = "Cancel",
                    compact = true,
                    onClick = { deletingTarget = null },
                )
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(StudioColors.BgCanvas),
    ) {
        // Studio Hub Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .background(StudioColors.BgPanel)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "AetherFX",
                    color = StudioColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp,
                )
                StudioBadge(text = "v0.1")
                StudioBadge(text = "T${effectiveCaps.tier}", active = effectiveCaps.tier >= 3)
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StudioIconButton(
                    icon = StudioIcons.FolderOpen,
                    contentDescription = "Import .aefx",
                    onClick = onImportAefx,
                    size = 34.dp,
                    iconSize = 17.dp,
                )
                StudioButton(
                    text = "New",
                    icon = StudioIcons.Plus,
                    primary = true,
                    compact = true,
                    onClick = { showNewProjectDialog = true },
                )
            }
        }

        HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)

        // Active Tab Content
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            when (activeTab) {
                HomeTab.PROJECTS -> ProjectsTabContent(
                    projects = projects,
                    onNewProject = { showNewProjectDialog = true },
                    onImportAefx = onImportAefx,
                    onOpenProject = onOpenProject,
                    onStartRename = { p ->
                        renameText = p.name
                        renamingTarget = p
                    },
                    onDuplicateProject = onDuplicateProject,
                    onRequestDelete = { p -> deletingTarget = p },
                )

                HomeTab.PRESETS -> PresetsTabContent(
                    effectCatalog = effectCatalog,
                )

                HomeTab.SETTINGS -> SettingsTabContent(
                    effectiveCaps = effectiveCaps,
                    settings = settings,
                    onUpdateGeneralSettings = onUpdateGeneralSettings,
                    onUpdateApiConfig = onUpdateApiConfig,
                    onSaveApiKey = onSaveApiKey,
                    onClearApiKey = onClearApiKey,
                    onClearTempCache = onClearTempCache,
                )
            }
        }

        HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)

        // Flat Precision Bottom Tab Bar (zero pill blob)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .background(StudioColors.BgPanel),
        ) {
            HomeBottomTabItem(
                icon = StudioIcons.ProjectsGrid,
                label = HomeTab.PROJECTS.label,
                selected = activeTab == HomeTab.PROJECTS,
                onClick = { activeTab = HomeTab.PROJECTS },
                modifier = Modifier.weight(1f),
            )
            HomeBottomTabItem(
                icon = StudioIcons.ApertureFx,
                label = HomeTab.PRESETS.label,
                selected = activeTab == HomeTab.PRESETS,
                onClick = { activeTab = HomeTab.PRESETS },
                modifier = Modifier.weight(1f),
            )
            HomeBottomTabItem(
                icon = StudioIcons.Settings,
                label = HomeTab.SETTINGS.label,
                selected = activeTab == HomeTab.SETTINGS,
                onClick = { activeTab = HomeTab.SETTINGS },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun HomeBottomTabItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fg = if (selected) StudioColors.AccentBlue else StudioColors.TextMuted
    Column(
        modifier = modifier
            .fillMaxSize()
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(if (selected) StudioColors.AccentBlue else Color.Transparent),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = fg,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = label,
                color = if (selected) StudioColors.TextPrimary else StudioColors.TextMuted,
                fontSize = 10.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun ProjectsTabContent(
    projects: List<ProjectSummary>,
    onNewProject: () -> Unit,
    onImportAefx: () -> Unit,
    onOpenProject: (ProjectSummary) -> Unit,
    onStartRename: (ProjectSummary) -> Unit,
    onDuplicateProject: (String) -> Unit,
    onRequestDelete: (ProjectSummary) -> Unit,
) {
    if (projects.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(StudioColors.BgPanel)
                    .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(8.dp))
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(StudioColors.BgElevated)
                        .border(1.dp, StudioColors.BorderStrong, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = StudioIcons.Layers,
                        contentDescription = null,
                        tint = StudioColors.TextSecondary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Text(
                    text = "No Studio Projects Yet",
                    color = StudioColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Create a canvas with custom aspect ratio & frame rate, or import an existing .aefx project file.",
                    color = StudioColors.TextSecondary,
                    fontSize = 12.sp,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StudioButton(
                        text = "New Project",
                        icon = StudioIcons.Plus,
                        primary = true,
                        onClick = onNewProject,
                    )
                    StudioButton(
                        text = "Import .aefx",
                        icon = StudioIcons.FolderOpen,
                        onClick = onImportAefx,
                    )
                }
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionLabel("RECENT PROJECTS")
                StudioBadge(text = "${projects.size} TOTAL")
            }
        }

        items(items = projects, key = { it.id }) { project ->
            ProjectCard(
                project = project,
                onClick = { onOpenProject(project) },
                onRename = { onStartRename(project) },
                onDuplicate = { onDuplicateProject(project.id) },
                onDelete = { onRequestDelete(project) },
            )
        }
    }
}

@Composable
private fun ProjectCard(
    project: ProjectSummary,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val dateLabel = remember(project.updatedAtMs) {
        SimpleDateFormat("MMM dd, HH:mm", Locale.US).format(Date(project.updatedAtMs))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(StudioColors.BgPanel)
            .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Proportional aspect-ratio canvas preview
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(StudioColors.BgVoid)
                .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(5.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(40.dp)) {
                val ratio = project.width.coerceAtLeast(1).toFloat() / project.height.coerceAtLeast(1).toFloat()
                val (rw, rh) = if (ratio >= 1f) {
                    size.width to (size.width / ratio)
                } else {
                    (size.height * ratio) to size.height
                }
                val left = (size.width - rw) * 0.5f
                val top = (size.height - rh) * 0.5f
                drawRect(
                    color = StudioColors.BgElevated,
                    topLeft = Offset(left, top),
                    size = Size(rw, rh),
                )
                drawRect(
                    color = StudioColors.BorderStrong,
                    topLeft = Offset(left, top),
                    size = Size(rw, rh),
                    style = Stroke(width = 1.dp.toPx()),
                )
                val cx = left + rw * 0.5f
                val cy = top + rh * 0.5f
                val arm = 3.dp.toPx()
                drawLine(StudioColors.TextMuted, Offset(cx - arm, cy), Offset(cx + arm, cy), strokeWidth = 1f)
                drawLine(StudioColors.TextMuted, Offset(cx, cy - arm), Offset(cx, cy + arm), strokeWidth = 1f)
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = project.name,
                color = StudioColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${project.width}x${project.height} · ${project.fps}fps · ${EditorMath.formatTimecode(project.durationUs, project.fps)} · ${project.layerCount}L",
                color = StudioColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "Updated $dateLabel",
                color = StudioColors.TextMuted,
                fontSize = 10.sp,
            )
        }

        Box {
            StudioIconButton(
                icon = StudioIcons.MoreVertical,
                contentDescription = "Project Actions",
                onClick = { menuExpanded = true },
                size = 32.dp,
                iconSize = 18.dp,
                tint = StudioColors.TextSecondary,
            )
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = StudioColors.BgElevated,
            ) {
                DropdownMenuItem(
                    text = { Text("Rename", color = StudioColors.TextPrimary, fontSize = 13.sp) },
                    onClick = {
                        menuExpanded = false
                        onRename()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Duplicate", color = StudioColors.TextPrimary, fontSize = 13.sp) },
                    onClick = {
                        menuExpanded = false
                        onDuplicate()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Delete", color = StudioColors.AccentDanger, fontSize = 13.sp) },
                    onClick = {
                        menuExpanded = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
private fun PresetsTabContent(
    effectCatalog: List<EffectCatalogEntryDto>,
) {
    val grouped = remember(effectCatalog) {
        effectCatalog.groupBy { it.category }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "fx_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionLabel("BUILT-IN CLEAN-ROOM SHADERS")
                StudioBadge(text = "${effectCatalog.size} CORE FX", active = true)
            }
        }

        grouped.forEach { (category, entries) ->
            item(key = "cat_$category") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(StudioColors.BgPanel)
                        .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(6.dp)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(StudioColors.BgElevated)
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = category.uppercase(Locale.US),
                            color = StudioColors.TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.8.sp,
                        )
                        Text(
                            text = "${entries.size}",
                            color = StudioColors.TextMuted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                        )
                    }
                    entries.forEachIndexed { idx, entry ->
                        if (idx > 0) {
                            HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.displayName,
                                    color = StudioColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                val matchText = entry.aeMatchName ?: entry.effectTypeId
                                Text(
                                    text = "$matchText · ${entry.params.size} params",
                                    color = StudioColors.TextMuted,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            StudioBadge(text = "${entry.passCount}P")
                        }
                    }
                }
            }
        }

        item(key = "roadmap_presets") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(StudioColors.BgPanel)
                    .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(6.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SectionLabel("USER PRESET LIBRARY (.AEFXPRESET)")
                    StudioBadge(text = "S13 ROADMAP")
                }
                Text(
                    text = "Reusable shader stacks, motion curves, and XML preset import/export will appear here in Milestone M3 (Sprint S13).",
                    color = StudioColors.TextSecondary,
                    fontSize = 11.sp,
                )
            }
        }
    }
}

@Composable
private fun SettingsTabContent(
    effectiveCaps: DeviceCapabilities,
    settings: StudioSettingsState,
    onUpdateGeneralSettings: (defaultFps: Int, defaultMagnetic: Boolean, forceTier3: Boolean) -> Unit,
    onUpdateApiConfig: (enabled: Boolean, protocol: String, baseUrl: String, model: String) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onClearApiKey: () -> Unit,
    onClearTempCache: () -> Unit,
) {
    var apiBaseUrl by remember(settings.apiBaseUrl) { mutableStateOf(settings.apiBaseUrl) }
    var apiModel by remember(settings.apiModel) { mutableStateOf(settings.apiModel) }
    var apiKeyInput by remember { mutableStateOf("") }
    var revealKey by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Hardware & Performance
        SettingsSectionCard(
            icon = StudioIcons.Cpu,
            title = "HARDWARE & PERFORMANCE",
        ) {
            KeyValueRow("Active Tier", effectiveCaps.tierLabel)
            KeyValueRow("OpenGL ES", "${effectiveCaps.glesMajor}.${effectiveCaps.glesMinor}")
            KeyValueRow("FP16 Render Target", if (effectiveCaps.hasFp16Fbo) "Supported" else "RGBA8 Fallback")
            KeyValueRow("Vulkan 1.1 Safe", if (effectiveCaps.hasVulkan11) "Available" else "GLES3 Primary")
            KeyValueRow("HW Video Decoders", "${effectiveCaps.maxHwDecoders} instances")
            KeyValueRow("Max Texture Edge", "${effectiveCaps.maxTextureSize} px")
            KeyValueRow("System RAM", "${effectiveCaps.totalRamMb} MB")

            HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Force Tier 3 Pipeline",
                        color = StudioColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Bypass device tier cap for high-end shader benchmarking",
                        color = StudioColors.TextMuted,
                        fontSize = 10.sp,
                    )
                }
                Switch(
                    checked = settings.forceTier3Override,
                    onCheckedChange = { checked ->
                        onUpdateGeneralSettings(settings.defaultFps, settings.defaultMagnetic, checked)
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Temp, Proxy & Filmstrip Cache",
                        color = StudioColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Remove export scratch, 540p proxies, and filmstrip thumbnails",
                        color = StudioColors.TextMuted,
                        fontSize = 10.sp,
                    )
                }
                StudioButton(
                    text = "Clear Cache",
                    compact = true,
                    onClick = onClearTempCache,
                )
            }
        }

        // 2. Editor Defaults
        SettingsSectionCard(
            icon = StudioIcons.Sliders,
            title = "EDITOR DEFAULTS",
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Default Frame Rate",
                    color = StudioColors.TextSecondary,
                    fontSize = 11.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (candidate in listOf(24, 25, 30, 60)) {
                        StudioChip(
                            label = "$candidate FPS",
                            selected = settings.defaultFps == candidate,
                            onClick = {
                                onUpdateGeneralSettings(candidate, settings.defaultMagnetic, settings.forceTier3Override)
                            },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Magnetic Primary Track Default",
                        color = StudioColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Enable gapless Track 0 spine for newly created projects",
                        color = StudioColors.TextMuted,
                        fontSize = 10.sp,
                    )
                }
                Switch(
                    checked = settings.defaultMagnetic,
                    onCheckedChange = { checked ->
                        onUpdateGeneralSettings(settings.defaultFps, checked, settings.forceTier3Override)
                    },
                )
            }
        }

        // 3. Optional BYOK Cloud API Adapter (ADR-011)
        SettingsSectionCard(
            icon = StudioIcons.Plug,
            title = "API ADAPTER (BYOK — OPTIONAL)",
            trailing = {
                StudioBadge(
                    text = if (settings.apiEnabled) "ENABLED" else "OFF",
                    active = settings.apiEnabled,
                )
            },
        ) {
            Text(
                text = "Optional user-supplied API connector (ADR-011). Zero bundled on-device ML weights. Keys are encrypted with Android Keystore AES-GCM and never written into .aefx project files.",
                color = StudioColors.TextMuted,
                fontSize = 11.sp,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Enable API Adapter",
                    color = StudioColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                Switch(
                    checked = settings.apiEnabled,
                    onCheckedChange = { enabled ->
                        onUpdateApiConfig(enabled, settings.apiProtocol, apiBaseUrl, apiModel)
                    },
                )
            }

            // Protocol selection
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Protocol",
                    color = StudioColors.TextSecondary,
                    fontSize = 11.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StudioChip(
                        label = "OpenAI-Compatible",
                        selected = settings.apiProtocol == StudioSettingsState.PROTOCOL_OPENAI_COMPAT,
                        onClick = {
                            val nextUrl = if (apiBaseUrl.contains("generativelanguage")) {
                                "https://api.openai.com/v1"
                            } else {
                                apiBaseUrl
                            }
                            apiBaseUrl = nextUrl
                            onUpdateApiConfig(
                                settings.apiEnabled,
                                StudioSettingsState.PROTOCOL_OPENAI_COMPAT,
                                nextUrl,
                                apiModel,
                            )
                        },
                    )
                    StudioChip(
                        label = "Google Gemini",
                        selected = settings.apiProtocol == StudioSettingsState.PROTOCOL_GEMINI,
                        onClick = {
                            val nextUrl = "https://generativelanguage.googleapis.com/v1beta"
                            val nextModel = if (apiModel.startsWith("gpt")) "gemini-2.0-flash" else apiModel
                            apiBaseUrl = nextUrl
                            apiModel = nextModel
                            onUpdateApiConfig(
                                settings.apiEnabled,
                                StudioSettingsState.PROTOCOL_GEMINI,
                                nextUrl,
                                nextModel,
                            )
                        },
                    )
                }
            }

            if (settings.apiProtocol == StudioSettingsState.PROTOCOL_OPENAI_COMPAT) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StudioChip(
                        label = "OpenAI",
                        selected = apiBaseUrl.startsWith("https://api.openai.com"),
                        onClick = {
                            apiBaseUrl = "https://api.openai.com/v1"
                            apiModel = "gpt-4o-mini"
                            onUpdateApiConfig(settings.apiEnabled, settings.apiProtocol, apiBaseUrl, apiModel)
                        },
                    )
                    StudioChip(
                        label = "Groq",
                        selected = apiBaseUrl.startsWith("https://api.groq.com"),
                        onClick = {
                            apiBaseUrl = "https://api.groq.com/openai/v1"
                            apiModel = "llama-3.3-70b-versatile"
                            onUpdateApiConfig(settings.apiEnabled, settings.apiProtocol, apiBaseUrl, apiModel)
                        },
                    )
                    StudioChip(
                        label = "OpenRouter",
                        selected = apiBaseUrl.startsWith("https://openrouter.ai"),
                        onClick = {
                            apiBaseUrl = "https://openrouter.ai/api/v1"
                            apiModel = "openai/gpt-4o-mini"
                            onUpdateApiConfig(settings.apiEnabled, settings.apiProtocol, apiBaseUrl, apiModel)
                        },
                    )
                }
            }

            OutlinedTextField(
                value = apiBaseUrl,
                onValueChange = { apiBaseUrl = it },
                label = { Text("Base URL", fontSize = 11.sp) },
                singleLine = true,
                colors = studioTextFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = apiModel,
                onValueChange = { apiModel = it },
                label = { Text("Model ID", fontSize = 11.sp) },
                singleLine = true,
                colors = studioTextFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                StudioButton(
                    text = "Save Endpoint",
                    compact = true,
                    onClick = {
                        onUpdateApiConfig(settings.apiEnabled, settings.apiProtocol, apiBaseUrl, apiModel)
                    },
                )
            }

            HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "API Key (Android Keystore)",
                    color = StudioColors.TextSecondary,
                    fontSize = 11.sp,
                )
                StudioBadge(
                    text = if (settings.hasStoredApiKey) "KEY STORED" else "NO KEY",
                    active = settings.hasStoredApiKey,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    placeholder = {
                        Text(
                            text = if (settings.hasStoredApiKey) "Stored securely (enter to replace)" else "Paste provider API key",
                            color = StudioColors.TextMuted,
                            fontSize = 12.sp,
                        )
                    },
                    singleLine = true,
                    visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
                    colors = studioTextFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                StudioIconButton(
                    icon = if (revealKey) StudioIcons.EyeOff else StudioIcons.Eye,
                    contentDescription = if (revealKey) "Hide key" else "Show key",
                    onClick = { revealKey = !revealKey },
                    size = 36.dp,
                    iconSize = 18.dp,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StudioButton(
                    text = "Store Key",
                    primary = true,
                    compact = true,
                    enabled = apiKeyInput.isNotBlank(),
                    onClick = {
                        onSaveApiKey(apiKeyInput)
                        apiKeyInput = ""
                    },
                )
                StudioButton(
                    text = "Clear Key",
                    danger = true,
                    compact = true,
                    enabled = settings.hasStoredApiKey,
                    onClick = {
                        apiKeyInput = ""
                        onClearApiKey()
                    },
                )
            }
        }

        // 4. About
        SettingsSectionCard(
            icon = StudioIcons.Layers,
            title = "ABOUT AETHERFX",
        ) {
            KeyValueRow("Version", "0.1.0 (Milestone M1)")
            KeyValueRow("Package", "id.ryzaru.effect")
            KeyValueRow("License", "GNU GPL v3.0")
            KeyValueRow("Core Stack", "Rust + C++20 NDK + GLES3 + FFmpeg + Oboe")
        }
    }
}

@Composable
private fun SettingsSectionCard(
    icon: ImageVector,
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(StudioColors.BgPanel)
            .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(6.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(StudioColors.BgElevated)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = StudioColors.TextSecondary,
                    modifier = Modifier.size(15.dp),
                )
                SectionLabel(title)
            }
            trailing?.invoke()
        }
        HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun KeyValueRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = StudioColors.TextSecondary,
            fontSize = 12.sp,
        )
        Text(
            text = value,
            color = StudioColors.TextPrimary,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
        )
    }
}
