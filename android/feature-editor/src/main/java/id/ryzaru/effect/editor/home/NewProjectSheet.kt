package id.ryzaru.effect.editor.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import id.ryzaru.effect.bridge.uniffi.RgbaDto
import id.ryzaru.effect.editor.EditorMath
import id.ryzaru.effect.editor.project.StudioSettingsState
import id.ryzaru.effect.editor.ui.StudioBadge
import id.ryzaru.effect.editor.ui.StudioButton
import id.ryzaru.effect.editor.ui.StudioChip
import id.ryzaru.effect.editor.ui.StudioColors
import id.ryzaru.effect.editor.ui.StudioIconButton
import id.ryzaru.effect.editor.ui.StudioIcons

data class NewProjectConfig(
    val name: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bgColor: RgbaDto,
    val magneticPrimaryTrack: Boolean,
)

private enum class AspectPreset(val label: String, val w: Int, val h: Int) {
    PORTRAIT_9_16("9:16", 9, 16),
    LANDSCAPE_16_9("16:9", 16, 9),
    SQUARE_1_1("1:1", 1, 1),
    SOCIAL_4_5("4:5", 4, 5),
    CINEMA_21_9("21:9", 21, 9),
    CUSTOM("Custom", 0, 0),
}

private enum class ResolutionTier(val label: String, val shortEdge: Int) {
    HD_720("720p", 720),
    FHD_1080("1080p", 1080),
    UHD_4K("4K", 2160),
}

private enum class BgPreset(val label: String, val rgba: RgbaDto, val previewColor: Color, val transparent: Boolean = false) {
    BLACK("Black", RgbaDto(0f, 0f, 0f, 1f), Color(0xFF000000)),
    CHARCOAL("Graphite", RgbaDto(0.08f, 0.09f, 0.11f, 1f), Color(0xFF14171D)),
    WHITE("White", RgbaDto(1f, 1f, 1f, 1f), Color(0xFFFFFFFF)),
    TRANSPARENT("Alpha", RgbaDto(0f, 0f, 0f, 0f), Color.Transparent, transparent = true),
}

@Composable
fun NewProjectDialog(
    defaultSettings: StudioSettingsState,
    defaultProjectIndex: Int,
    onDismiss: () -> Unit,
    onCreate: (NewProjectConfig) -> Unit,
) {
    var name by remember { mutableStateOf("Project $defaultProjectIndex") }
    var aspect by remember { mutableStateOf(AspectPreset.PORTRAIT_9_16) }
    var resTier by remember { mutableStateOf(ResolutionTier.FHD_1080) }
    var customWidthText by remember { mutableStateOf("1080") }
    var customHeightText by remember { mutableStateOf("1920") }
    var fps by remember { mutableIntStateOf(defaultSettings.defaultFps) }
    var bgPreset by remember { mutableStateOf(BgPreset.BLACK) }
    var magnetic by remember { mutableStateOf(defaultSettings.defaultMagnetic) }

    val (resolvedW, resolvedH) = remember(aspect, resTier, customWidthText, customHeightText) {
        if (aspect == AspectPreset.CUSTOM) {
            val rawW = customWidthText.toIntOrNull()?.coerceIn(16, 4096) ?: 1080
            val rawH = customHeightText.toIntOrNull()?.coerceIn(16, 4096) ?: 1920
            (rawW and 1.inv()).coerceAtLeast(16) to (rawH and 1.inv()).coerceAtLeast(16)
        } else {
            EditorMath.computeCanvasDimensions(aspect.w, aspect.h, resTier.shortEdge)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .clip(RoundedCornerShape(8.dp))
                .background(StudioColors.BgPanel)
                .border(1.dp, StudioColors.BorderStrong, RoundedCornerShape(8.dp)),
        ) {
            // Modal Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(StudioColors.BgElevated)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        text = "New Project",
                        color = StudioColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Configure canvas resolution, frame rate and spine",
                        color = StudioColors.TextMuted,
                        fontSize = 11.sp,
                    )
                }
                StudioIconButton(
                    icon = StudioIcons.Close,
                    contentDescription = "Close",
                    onClick = onDismiss,
                    size = 30.dp,
                    iconSize = 16.dp,
                )
            }

            HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)

            // Form Body
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Project Name
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionLabel("PROJECT NAME")
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        placeholder = { Text("Untitled Project", color = StudioColors.TextMuted, fontSize = 13.sp) },
                        colors = studioTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // Aspect Ratio Wireframes
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SectionLabel("ASPECT RATIO")
                        StudioBadge(text = "${resolvedW}x${resolvedH} px · ${fps} FPS", active = true)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (preset in AspectPreset.entries) {
                            AspectRatioCard(
                                preset = preset,
                                selected = aspect == preset,
                                onClick = { aspect = preset },
                            )
                        }
                    }
                }

                // Resolution Tier or Custom Dimensions
                if (aspect == AspectPreset.CUSTOM) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SectionLabel("CUSTOM DIMENSIONS (EVEN PX, 16..4096)")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedTextField(
                                value = customWidthText,
                                onValueChange = { s -> customWidthText = s.filter { it.isDigit() }.take(4) },
                                label = { Text("Width", fontSize = 11.sp) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                colors = studioTextFieldColors(),
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = customHeightText,
                                onValueChange = { s -> customHeightText = s.filter { it.isDigit() }.take(4) },
                                label = { Text("Height", fontSize = 11.sp) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                colors = studioTextFieldColors(),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SectionLabel("RESOLUTION")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (tier in ResolutionTier.entries) {
                                val (tw, th) = EditorMath.computeCanvasDimensions(aspect.w, aspect.h, tier.shortEdge)
                                StudioChip(
                                    label = "${tier.label} (${tw}x${th})",
                                    selected = resTier == tier,
                                    onClick = { resTier = tier },
                                )
                            }
                        }
                    }
                }

                // Frame Rate
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionLabel("FRAME RATE")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (candidate in listOf(24, 25, 30, 60)) {
                            StudioChip(
                                label = "$candidate FPS",
                                selected = fps == candidate,
                                onClick = { fps = candidate },
                            )
                        }
                    }
                }

                // Canvas Background
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionLabel("CANVAS BACKGROUND")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (preset in BgPreset.entries) {
                            val selected = bgPreset == preset
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(if (selected) StudioColors.AccentBlueSubtle else StudioColors.BgElevated)
                                    .border(
                                        width = 1.dp,
                                        color = if (selected) StudioColors.AccentBlue else StudioColors.BorderSubtle,
                                        shape = RoundedCornerShape(5.dp),
                                    )
                                    .clickable { bgPreset = preset }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Canvas(
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .border(1.dp, StudioColors.BorderStrong, RoundedCornerShape(3.dp)),
                                ) {
                                    if (preset.transparent) {
                                        val half = size.width / 2f
                                        drawRect(Color(0xFF475569), Offset(0f, 0f), Size(half, half))
                                        drawRect(Color(0xFF1E293B), Offset(half, 0f), Size(half, half))
                                        drawRect(Color(0xFF1E293B), Offset(0f, half), Size(half, half))
                                        drawRect(Color(0xFF475569), Offset(half, half), Size(half, half))
                                    } else {
                                        drawRect(preset.previewColor)
                                    }
                                }
                                Text(
                                    text = preset.label,
                                    color = if (selected) Color.White else StudioColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                }

                // Magnetic Primary Track
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(StudioColors.BgElevated)
                        .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(6.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = StudioIcons.Magnet,
                            contentDescription = null,
                            tint = if (magnetic) StudioColors.AccentBlue else StudioColors.TextMuted,
                            modifier = Modifier.size(18.dp),
                        )
                        Column {
                            Text(
                                text = "Magnetic Primary Track",
                                color = StudioColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Auto-ripple Track 0 clips (toggleable anytime in timeline)",
                                color = StudioColors.TextMuted,
                                fontSize = 10.sp,
                            )
                        }
                    }
                    Switch(
                        checked = magnetic,
                        onCheckedChange = { magnetic = it },
                    )
                }
            }

            HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)

            // Footer Actions
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(StudioColors.BgElevated)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StudioButton(
                    text = "Cancel",
                    onClick = onDismiss,
                )
                Spacer(modifier = Modifier.width(8.dp))
                StudioButton(
                    text = "Create Project",
                    icon = StudioIcons.Plus,
                    primary = true,
                    onClick = {
                        onCreate(
                            NewProjectConfig(
                                name = name.trim().ifEmpty { "Untitled Project" },
                                width = resolvedW,
                                height = resolvedH,
                                fps = fps,
                                bgColor = bgPreset.rgba,
                                magneticPrimaryTrack = magnetic,
                            )
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun AspectRatioCard(
    preset: AspectPreset,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (selected) StudioColors.AccentBlueSubtle else StudioColors.BgElevated
    val border = if (selected) StudioColors.AccentBlue else StudioColors.BorderSubtle
    val frameColor = if (selected) StudioColors.AccentBlue else StudioColors.TextSecondary

    Column(
        modifier = Modifier
            .width(66.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier.size(30.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (preset == AspectPreset.CUSTOM) {
                Icon(
                    imageVector = StudioIcons.Sliders,
                    contentDescription = null,
                    tint = frameColor,
                    modifier = Modifier.size(18.dp),
                )
            } else {
                Canvas(modifier = Modifier.size(28.dp)) {
                    val ratio = preset.w.toFloat() / preset.h.toFloat()
                    val (rw, rh) = if (ratio >= 1f) {
                        size.width to (size.width / ratio)
                    } else {
                        (size.height * ratio) to size.height
                    }
                    val left = (size.width - rw) * 0.5f
                    val top = (size.height - rh) * 0.5f
                    drawRect(
                        color = frameColor.copy(alpha = 0.18f),
                        topLeft = Offset(left, top),
                        size = Size(rw, rh),
                    )
                    drawRect(
                        color = frameColor,
                        topLeft = Offset(left, top),
                        size = Size(rw, rh),
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                }
            }
        }
        Text(
            text = preset.label,
            color = if (selected) Color.White else StudioColors.TextSecondary,
            fontSize = 11.sp,
            fontFamily = if (preset == AspectPreset.CUSTOM) FontFamily.Default else FontFamily.Monospace,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
internal fun SectionLabel(text: String) {
    Text(
        text = text,
        color = StudioColors.TextMuted,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
    )
}

@Composable
internal fun studioTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = StudioColors.TextPrimary,
    unfocusedTextColor = StudioColors.TextPrimary,
    focusedContainerColor = StudioColors.BgCanvas,
    unfocusedContainerColor = StudioColors.BgCanvas,
    focusedBorderColor = StudioColors.AccentBlue,
    unfocusedBorderColor = StudioColors.BorderStrong,
    focusedLabelColor = StudioColors.AccentBlue,
    unfocusedLabelColor = StudioColors.TextSecondary,
    cursorColor = StudioColors.AccentBlue,
)
