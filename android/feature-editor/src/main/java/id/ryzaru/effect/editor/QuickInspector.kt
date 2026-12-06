package id.ryzaru.effect.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.ryzaru.effect.bridge.EngineSession
import id.ryzaru.effect.bridge.uniffi.EffectCatalogEntryDto
import id.ryzaru.effect.bridge.uniffi.KeyframeSummaryDto
import id.ryzaru.effect.bridge.uniffi.LayerInspectorReadModel
import id.ryzaru.effect.bridge.uniffi.RgbaDto
import id.ryzaru.effect.bridge.uniffi.TimelineReadModel
import id.ryzaru.effect.bridge.uniffi.UiEditCommand
import id.ryzaru.effect.bridge.uniffi.UiInterpolation
import id.ryzaru.effect.bridge.uniffi.Vec3Dto
import java.util.Locale
import kotlin.math.abs

enum class InspectorTab {
    TRANSFORM,
    EFFECTS,
    OPACITY,
    SPEED,
}

enum class QuickEasingPreset(val label: String, val interp: UiInterpolation) {
    LINEAR("Linear", UiInterpolation.Linear),
    EASE_IN("Ease In", UiInterpolation.CubicBezier(0.42f, 0f, 1f, 1f)),
    EASE_OUT("Ease Out", UiInterpolation.CubicBezier(0f, 0f, 0.58f, 1f)),
    EASE_IN_OUT("Ease I/O", UiInterpolation.CubicBezier(0.42f, 0f, 0.58f, 1f)),
    OVERSHOOT("Overshoot", UiInterpolation.CubicBezier(0.34f, -0.30f, 0.64f, 1.40f)),
}

/**
 * Progressive-Depth Contextual Bottom Inspector v1 (spec_02 §5.3):
 * - No selection: [+ Media] [+ Audio] [+ Text] [+ Solid] [+ Adjust]
 * - Selected layer: [Transform] [Effects (10 Core Shaders)] [Opacity] [Speed] + Keyframe Diamonds (◆)
 */
@Composable
fun QuickInspector(
    session: EngineSession,
    timeline: TimelineReadModel,
    playheadUs: Long,
    selectedInspector: LayerInspectorReadModel?,
    effectCatalog: List<EffectCatalogEntryDto>,
    activeEasing: QuickEasingPreset,
    onSelectEasing: (QuickEasingPreset) -> Unit,
    onClearSelection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var activeTab by remember { mutableStateOf(InspectorTab.TRANSFORM) }
    var sliderTxActive by remember { mutableStateOf(false) }

    fun ensureSliderTx(label: String) {
        if (!sliderTxActive) {
            session.uiEngine.beginTransaction(label)
            sliderTxActive = true
        }
    }

    fun finishSliderTx() {
        if (sliderTxActive) {
            sliderTxActive = false
            runCatching { session.uiEngine.commitTransaction() }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFF151925))
    ) {
        HorizontalDivider(color = Color(0xFF283044), thickness = 1.dp)

        if (selectedInspector == null) {
            // Unselected Global Add Rail
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Add Layer to Timeline",
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val pad = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    val inUs = playheadUs
                    val outUs = playheadUs + 3_000_000L
                    val idx = timeline.layers.size + 1

                    OutlinedButton(
                        contentPadding = pad,
                        onClick = {
                            runCatching {
                                session.uiEngine.dispatchCommand(
                                    UiEditCommand.AddMediaPlaceholderLayer(
                                        compId = timeline.compId,
                                        name = "Media $idx",
                                        isVideo = true,
                                        trackIndex = 0,
                                        inPointUs = inUs,
                                        outPointUs = outUs,
                                    )
                                )
                            }
                        },
                    ) { Text("+ Media", fontSize = 12.sp) }

                    OutlinedButton(
                        contentPadding = pad,
                        onClick = {
                            runCatching {
                                session.uiEngine.dispatchCommand(
                                    UiEditCommand.AddAudioClipLayer(
                                        compId = timeline.compId,
                                        name = "Audio $idx",
                                        trackIndex = -1,
                                        inPointUs = inUs,
                                        outPointUs = outUs + 2_000_000L,
                                    )
                                )
                            }
                        },
                    ) { Text("+ Audio", fontSize = 12.sp) }

                    OutlinedButton(
                        contentPadding = pad,
                        onClick = {
                            runCatching {
                                session.uiEngine.dispatchCommand(
                                    UiEditCommand.AddTextLayer(
                                        compId = timeline.compId,
                                        text = "Title $idx",
                                        trackIndex = 1,
                                        inPointUs = inUs,
                                        outPointUs = outUs,
                                        fontSize = 64f,
                                        color = RgbaDto(1f, 0.92f, 0.45f, 1f),
                                    )
                                )
                            }
                        },
                    ) { Text("+ Text", fontSize = 12.sp) }

                    OutlinedButton(
                        contentPadding = pad,
                        onClick = {
                            runCatching {
                                val r = if (idx % 2 == 0) 0.95f else 0.30f
                                val g = if (idx % 2 == 0) 0.40f else 0.65f
                                val b = if (idx % 2 == 0) 0.60f else 0.98f
                                session.uiEngine.dispatchCommand(
                                    UiEditCommand.AddSolidLayer(
                                        compId = timeline.compId,
                                        name = "Solid $idx",
                                        trackIndex = if (timeline.layers.none { it.trackIndex == 0 }) 0 else 1,
                                        inPointUs = inUs,
                                        outPointUs = outUs,
                                        color = RgbaDto(r, g, b, 1f),
                                    )
                                )
                            }
                        },
                    ) { Text("+ Solid", fontSize = 12.sp) }

                    OutlinedButton(
                        contentPadding = pad,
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
                    ) { Text("+ Adjust", fontSize = 12.sp) }
                }
                Text(
                    text = "Tap any clip on the timeline to edit Transform, Keyframes & 10 Clean-Room FX.",
                    color = Color(0xFF64748B),
                    fontSize = 11.sp,
                )
            }
            return
        }

        // Layer Selected Contextual Tab Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF1A2030))
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = selectedInspector.name.take(12),
                    color = Color(0xFF93C5FD),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(end = 4.dp),
                )
                TabChip("Transform", activeTab == InspectorTab.TRANSFORM) {
                    activeTab = InspectorTab.TRANSFORM
                }
                TabChip("Effects (${selectedInspector.effects.size})", activeTab == InspectorTab.EFFECTS) {
                    activeTab = InspectorTab.EFFECTS
                }
                TabChip("Opacity", activeTab == InspectorTab.OPACITY) {
                    activeTab = InspectorTab.OPACITY
                }
                TabChip("Speed", activeTab == InspectorTab.SPEED) {
                    activeTab = InspectorTab.SPEED
                }
            }
            Text(
                text = "✕",
                color = Color(0xFF94A3B8),
                fontSize = 14.sp,
                modifier = Modifier
                    .clickable(onClick = onClearSelection)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }

        // Tab Body
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when (activeTab) {
                InspectorTab.TRANSFORM -> {
                    // Quick Easing Picker + Separate Dimensions Toggle
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (preset in QuickEasingPreset.entries) {
                            TabChip(preset.label, preset == activeEasing) {
                                onSelectEasing(preset)
                            }
                        }
                        TabChip(
                            label = if (selectedInspector.positionSeparated) "XYZ Sep" else "XYZ Comb",
                            selected = selectedInspector.positionSeparated,
                        ) {
                            runCatching {
                                session.uiEngine.dispatchCommand(
                                    UiEditCommand.SetSeparatedPosition(
                                        compId = timeline.compId,
                                        layerId = selectedInspector.layerId,
                                        separated = !selectedInspector.positionSeparated,
                                    )
                                )
                            }
                        }
                    }

                    val posKfAtPlayhead = findKeyframeAt(selectedInspector.positionKeyframes, playheadUs)
                    val scaleKfAtPlayhead = findKeyframeAt(selectedInspector.scaleKeyframes, playheadUs)
                    val rotKfAtPlayhead = findKeyframeAt(selectedInspector.rotationKeyframes, playheadUs)

                    val posAnimated = selectedInspector.positionKeyframes.isNotEmpty()
                    val scaleAnimated = selectedInspector.scaleKeyframes.isNotEmpty()
                    val rotAnimated = selectedInspector.rotationKeyframes.isNotEmpty()

                    InspectorSliderRow(
                        label = "Pos X",
                        valueText = String.format(Locale.US, "%.0f", selectedInspector.position.x),
                        value = selectedInspector.position.x,
                        range = 0f..timeline.width.coerceAtLeast(1).toFloat(),
                        hasKeyframeAtPlayhead = posKfAtPlayhead != null,
                        onToggleKeyframe = {
                            toggleTransformKeyframe(
                                session = session,
                                compId = timeline.compId,
                                layerId = selectedInspector.layerId,
                                propName = "position",
                                existing = posKfAtPlayhead,
                                addCmd = UiEditCommand.SetLayerPosition(
                                    compId = timeline.compId,
                                    layerId = selectedInspector.layerId,
                                    position = selectedInspector.position,
                                    keyframeTimeUs = playheadUs,
                                    easing = activeEasing.interp,
                                ),
                            )
                        },
                        onValueChange = { v ->
                            ensureSliderTx("Scrub Pos X")
                            runCatching {
                                session.uiEngine.dispatchCommand(
                                    UiEditCommand.SetLayerPosition(
                                        compId = timeline.compId,
                                        layerId = selectedInspector.layerId,
                                        position = Vec3Dto(v, selectedInspector.position.y, selectedInspector.position.z),
                                        keyframeTimeUs = if (posAnimated) playheadUs else null,
                                        easing = activeEasing.interp,
                                    )
                                )
                            }
                        },
                        onValueChangeFinished = { finishSliderTx() },
                    )

                    InspectorSliderRow(
                        label = "Pos Y",
                        valueText = String.format(Locale.US, "%.0f", selectedInspector.position.y),
                        value = selectedInspector.position.y,
                        range = 0f..timeline.height.coerceAtLeast(1).toFloat(),
                        hasKeyframeAtPlayhead = posKfAtPlayhead != null,
                        onToggleKeyframe = {
                            toggleTransformKeyframe(
                                session = session,
                                compId = timeline.compId,
                                layerId = selectedInspector.layerId,
                                propName = "position",
                                existing = posKfAtPlayhead,
                                addCmd = UiEditCommand.SetLayerPosition(
                                    compId = timeline.compId,
                                    layerId = selectedInspector.layerId,
                                    position = selectedInspector.position,
                                    keyframeTimeUs = playheadUs,
                                    easing = activeEasing.interp,
                                ),
                            )
                        },
                        onValueChange = { v ->
                            ensureSliderTx("Scrub Pos Y")
                            runCatching {
                                session.uiEngine.dispatchCommand(
                                    UiEditCommand.SetLayerPosition(
                                        compId = timeline.compId,
                                        layerId = selectedInspector.layerId,
                                        position = Vec3Dto(selectedInspector.position.x, v, selectedInspector.position.z),
                                        keyframeTimeUs = if (posAnimated) playheadUs else null,
                                        easing = activeEasing.interp,
                                    )
                                )
                            }
                        },
                        onValueChangeFinished = { finishSliderTx() },
                    )

                    InspectorSliderRow(
                        label = "Scale",
                        valueText = String.format(Locale.US, "%.0f%%", selectedInspector.scale.x * 100f),
                        value = selectedInspector.scale.x.coerceIn(0.1f, 3f),
                        range = 0.1f..3f,
                        hasKeyframeAtPlayhead = scaleKfAtPlayhead != null,
                        onToggleKeyframe = {
                            toggleTransformKeyframe(
                                session = session,
                                compId = timeline.compId,
                                layerId = selectedInspector.layerId,
                                propName = "scale",
                                existing = scaleKfAtPlayhead,
                                addCmd = UiEditCommand.SetLayerScale(
                                    compId = timeline.compId,
                                    layerId = selectedInspector.layerId,
                                    scale = selectedInspector.scale,
                                    keyframeTimeUs = playheadUs,
                                    easing = activeEasing.interp,
                                ),
                            )
                        },
                        onValueChange = { v ->
                            ensureSliderTx("Scrub Scale")
                            runCatching {
                                session.uiEngine.dispatchCommand(
                                    UiEditCommand.SetLayerScale(
                                        compId = timeline.compId,
                                        layerId = selectedInspector.layerId,
                                        scale = Vec3Dto(v, v, selectedInspector.scale.z),
                                        keyframeTimeUs = if (scaleAnimated) playheadUs else null,
                                        easing = activeEasing.interp,
                                    )
                                )
                            }
                        },
                        onValueChangeFinished = { finishSliderTx() },
                    )

                    InspectorSliderRow(
                        label = "Rot Z",
                        valueText = String.format(Locale.US, "%.0f°", selectedInspector.rotation.z),
                        value = selectedInspector.rotation.z.coerceIn(-360f, 360f),
                        range = -360f..360f,
                        hasKeyframeAtPlayhead = rotKfAtPlayhead != null,
                        onToggleKeyframe = {
                            toggleTransformKeyframe(
                                session = session,
                                compId = timeline.compId,
                                layerId = selectedInspector.layerId,
                                propName = "rotation",
                                existing = rotKfAtPlayhead,
                                addCmd = UiEditCommand.SetLayerRotation(
                                    compId = timeline.compId,
                                    layerId = selectedInspector.layerId,
                                    rotation = selectedInspector.rotation,
                                    keyframeTimeUs = playheadUs,
                                    easing = activeEasing.interp,
                                ),
                            )
                        },
                        onValueChange = { v ->
                            ensureSliderTx("Scrub Rotation")
                            runCatching {
                                session.uiEngine.dispatchCommand(
                                    UiEditCommand.SetLayerRotation(
                                        compId = timeline.compId,
                                        layerId = selectedInspector.layerId,
                                        rotation = Vec3Dto(selectedInspector.rotation.x, selectedInspector.rotation.y, v),
                                        keyframeTimeUs = if (rotAnimated) playheadUs else null,
                                        easing = activeEasing.interp,
                                    )
                                )
                            }
                        },
                        onValueChangeFinished = { finishSliderTx() },
                    )
                }

                InspectorTab.EFFECTS -> {
                    // 10 Clean-Room Core Shaders Add Rail
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (entry in effectCatalog) {
                            TabChip("+ ${entry.displayName}", selected = false) {
                                runCatching {
                                    session.uiEngine.dispatchCommand(
                                        UiEditCommand.AddLayerEffect(
                                            compId = timeline.compId,
                                            layerId = selectedInspector.layerId,
                                            effectTypeId = entry.effectTypeId,
                                        )
                                    )
                                }
                            }
                        }
                    }

                    if (selectedInspector.effects.isEmpty()) {
                        Text(
                            text = "No effects on this layer. Tap any core shader above to stack it.",
                            color = Color(0xFF64748B),
                            fontSize = 11.sp,
                        )
                    }

                    selectedInspector.effects.forEachIndexed { fxIdx, fx ->
                        val def = effectCatalog.firstOrNull { it.effectTypeId == fx.effectTypeId }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF1D2335))
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = def?.displayName ?: fx.effectTypeId,
                                    color = Color(0xFFE2E8F0),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (fxIdx > 0) {
                                        Text(
                                            text = "↑",
                                            color = Color(0xFF93C5FD),
                                            fontSize = 13.sp,
                                            modifier = Modifier
                                                .clickable {
                                                    runCatching {
                                                        session.uiEngine.dispatchCommand(
                                                            UiEditCommand.ReorderLayerEffect(
                                                                compId = timeline.compId,
                                                                layerId = selectedInspector.layerId,
                                                                fromIndex = fxIdx,
                                                                toIndex = fxIdx - 1,
                                                            )
                                                        )
                                                    }
                                                }
                                                .padding(horizontal = 4.dp),
                                        )
                                    }
                                    if (fxIdx < selectedInspector.effects.lastIndex) {
                                        Text(
                                            text = "↓",
                                            color = Color(0xFF93C5FD),
                                            fontSize = 13.sp,
                                            modifier = Modifier
                                                .clickable {
                                                    runCatching {
                                                        session.uiEngine.dispatchCommand(
                                                            UiEditCommand.ReorderLayerEffect(
                                                                compId = timeline.compId,
                                                                layerId = selectedInspector.layerId,
                                                                fromIndex = fxIdx,
                                                                toIndex = fxIdx + 1,
                                                            )
                                                        )
                                                    }
                                                }
                                                .padding(horizontal = 4.dp),
                                        )
                                    }
                                    Switch(
                                        checked = fx.enabled,
                                        onCheckedChange = { enabled ->
                                            runCatching {
                                                session.uiEngine.dispatchCommand(
                                                    UiEditCommand.SetLayerEffectEnabled(
                                                        compId = timeline.compId,
                                                        layerId = selectedInspector.layerId,
                                                        effectId = fx.effectId,
                                                        enabled = enabled,
                                                    )
                                                )
                                            }
                                        },
                                    )
                                    Text(
                                        text = "✕",
                                        color = Color(0xFFFCA5A5),
                                        fontSize = 13.sp,
                                        modifier = Modifier
                                            .clickable {
                                                runCatching {
                                                    session.uiEngine.dispatchCommand(
                                                        UiEditCommand.RemoveLayerEffect(
                                                            compId = timeline.compId,
                                                            layerId = selectedInspector.layerId,
                                                            effectId = fx.effectId,
                                                        )
                                                    )
                                                }
                                            }
                                            .padding(horizontal = 4.dp),
                                    )
                                }
                            }

                            for (param in fx.params) {
                                val spec = def?.params?.firstOrNull { it.name == param.name }
                                val minV = spec?.minValue ?: 0f
                                val maxV = spec?.maxValue ?: 1f
                                val kfHit = findKeyframeAt(param.keyframes, playheadUs)
                                val paramAnimated = param.keyframes.isNotEmpty()

                                InspectorSliderRow(
                                    label = (spec?.label ?: param.name).take(11),
                                    valueText = String.format(Locale.US, "%.2f", param.value),
                                    value = param.value.coerceIn(minV, maxV),
                                    range = minV..maxV,
                                    hasKeyframeAtPlayhead = kfHit != null,
                                    onToggleKeyframe = {
                                        runCatching {
                                            if (kfHit != null) {
                                                session.uiEngine.dispatchCommand(
                                                    UiEditCommand.RemoveLayerEffectKeyframe(
                                                        compId = timeline.compId,
                                                        layerId = selectedInspector.layerId,
                                                        effectId = fx.effectId,
                                                        paramName = param.name,
                                                        keyframeId = kfHit.keyframeId,
                                                    )
                                                )
                                            } else {
                                                session.uiEngine.dispatchCommand(
                                                    UiEditCommand.SetLayerEffectFloatParam(
                                                        compId = timeline.compId,
                                                        layerId = selectedInspector.layerId,
                                                        effectId = fx.effectId,
                                                        paramName = param.name,
                                                        value = param.value,
                                                        keyframeTimeUs = playheadUs,
                                                        easing = activeEasing.interp,
                                                    )
                                                )
                                            }
                                        }
                                    },
                                    onValueChange = { v ->
                                        ensureSliderTx("Scrub ${param.name}")
                                        runCatching {
                                            session.uiEngine.dispatchCommand(
                                                UiEditCommand.SetLayerEffectFloatParam(
                                                    compId = timeline.compId,
                                                    layerId = selectedInspector.layerId,
                                                    effectId = fx.effectId,
                                                    paramName = param.name,
                                                    value = v,
                                                    keyframeTimeUs = if (paramAnimated) playheadUs else null,
                                                    easing = activeEasing.interp,
                                                )
                                            )
                                        }
                                    },
                                    onValueChangeFinished = { finishSliderTx() },
                                )
                            }
                        }
                    }
                }

                InspectorTab.OPACITY -> {
                    val opKf = findKeyframeAt(selectedInspector.opacityKeyframes, playheadUs)
                    val opAnimated = selectedInspector.opacityKeyframes.isNotEmpty()
                    InspectorSliderRow(
                        label = "Opacity",
                        valueText = String.format(Locale.US, "%.0f%%", selectedInspector.opacity * 100f),
                        value = selectedInspector.opacity.coerceIn(0f, 1f),
                        range = 0f..1f,
                        hasKeyframeAtPlayhead = opKf != null,
                        onToggleKeyframe = {
                            toggleTransformKeyframe(
                                session = session,
                                compId = timeline.compId,
                                layerId = selectedInspector.layerId,
                                propName = "opacity",
                                existing = opKf,
                                addCmd = UiEditCommand.SetLayerOpacity(
                                    compId = timeline.compId,
                                    layerId = selectedInspector.layerId,
                                    opacity = selectedInspector.opacity,
                                    keyframeTimeUs = playheadUs,
                                    easing = activeEasing.interp,
                                ),
                            )
                        },
                        onValueChange = { v ->
                            ensureSliderTx("Scrub Opacity")
                            runCatching {
                                session.uiEngine.dispatchCommand(
                                    UiEditCommand.SetLayerOpacity(
                                        compId = timeline.compId,
                                        layerId = selectedInspector.layerId,
                                        opacity = v,
                                        keyframeTimeUs = if (opAnimated) playheadUs else null,
                                        easing = activeEasing.interp,
                                    )
                                )
                            }
                        },
                        onValueChangeFinished = { finishSliderTx() },
                    )
                }

                InspectorTab.SPEED -> {
                    val spd = selectedInspector.speed.toFloat().coerceIn(0.25f, 4f)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (preset in listOf(0.5f, 1.0f, 1.5f, 2.0f)) {
                            TabChip("${preset}x", abs(spd - preset) < 0.05f) {
                                runCatching {
                                    session.uiEngine.dispatchCommand(
                                        UiEditCommand.SetLayerSpeed(
                                            compId = timeline.compId,
                                            layerId = selectedInspector.layerId,
                                            speed = preset.toDouble(),
                                        )
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Speed",
                            color = Color(0xFFCBD5E1),
                            fontSize = 11.sp,
                        )
                        Slider(
                            value = spd,
                            onValueChange = { v ->
                                ensureSliderTx("Scrub Speed")
                                runCatching {
                                    session.uiEngine.dispatchCommand(
                                        UiEditCommand.SetLayerSpeed(
                                            compId = timeline.compId,
                                            layerId = selectedInspector.layerId,
                                            speed = v.toDouble(),
                                        )
                                    )
                                }
                            },
                            onValueChangeFinished = { finishSliderTx() },
                            valueRange = 0.25f..4.0f,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = String.format(Locale.US, "%.2fx", spd),
                            color = Color(0xFFE2E8F0),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TabChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) Color(0xFF2563EB) else Color(0xFF232A3B))
            .border(
                width = 1.dp,
                color = if (selected) Color(0xFF60A5FA) else Color(0xFF334155),
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun InspectorSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    hasKeyframeAtPlayhead: Boolean,
    onToggleKeyframe: () -> Unit,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = if (hasKeyframeAtPlayhead) "◆" else "◇",
            color = if (hasKeyframeAtPlayhead) Color(0xFFFBBF24) else Color(0xFF94A3B8),
            fontSize = 16.sp,
            modifier = Modifier
                .clickable(onClick = onToggleKeyframe)
                .padding(horizontal = 4.dp),
        )
        Text(
            text = label,
            color = Color(0xFFCBD5E1),
            fontSize = 11.sp,
            modifier = Modifier.padding(end = 2.dp),
        )
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = range,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = valueText,
            color = Color(0xFFE2E8F0),
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
        )
    }
}

private fun findKeyframeAt(
    keyframes: List<KeyframeSummaryDto>,
    playheadUs: Long,
): KeyframeSummaryDto? {
    return keyframes.firstOrNull { abs(it.timeUs - playheadUs) <= EditorMath.KEYFRAME_HIT_TOLERANCE_US }
}

private fun toggleTransformKeyframe(
    session: EngineSession,
    compId: String,
    layerId: String,
    propName: String,
    existing: KeyframeSummaryDto?,
    addCmd: UiEditCommand,
) {
    runCatching {
        if (existing != null) {
            session.uiEngine.dispatchCommand(
                UiEditCommand.RemoveKeyframe(
                    compId = compId,
                    layerId = layerId,
                    propertyName = propName,
                    keyframeId = existing.keyframeId,
                )
            )
        } else {
            session.uiEngine.dispatchCommand(addCmd)
        }
    }
}
