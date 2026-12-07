package id.ryzaru.effect.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.ryzaru.effect.bridge.EngineSession
import id.ryzaru.effect.bridge.ProxyAssetStatus
import id.ryzaru.effect.bridge.ProxyState
import id.ryzaru.effect.bridge.uniffi.EffectCatalogEntryDto
import id.ryzaru.effect.bridge.uniffi.KeyframeSummaryDto
import id.ryzaru.effect.bridge.uniffi.LayerInspectorReadModel
import id.ryzaru.effect.bridge.uniffi.TimelineReadModel
import id.ryzaru.effect.bridge.uniffi.UiEditCommand
import id.ryzaru.effect.bridge.uniffi.UiInterpolation
import id.ryzaru.effect.bridge.uniffi.Vec3Dto
import id.ryzaru.effect.editor.ui.StudioBadge
import id.ryzaru.effect.editor.ui.StudioChip
import id.ryzaru.effect.editor.ui.StudioColors
import id.ryzaru.effect.editor.ui.StudioIconButton
import id.ryzaru.effect.editor.ui.StudioIcons
import java.util.Locale
import kotlin.math.abs

enum class InspectorTab(val title: String) {
    TRANSFORM("Transform"),
    EFFECTS("Effects"),
    OPACITY("Opacity"),
    SPEED("Speed"),
}

enum class QuickEasingPreset(val label: String, val interp: UiInterpolation) {
    LINEAR("Linear", UiInterpolation.Linear),
    EASE_IN("Ease In", UiInterpolation.CubicBezier(0.42f, 0f, 1f, 1f)),
    EASE_OUT("Ease Out", UiInterpolation.CubicBezier(0f, 0f, 0.58f, 1f)),
    EASE_IN_OUT("Ease I/O", UiInterpolation.CubicBezier(0.42f, 0f, 0.58f, 1f)),
    OVERSHOOT("Overshoot", UiInterpolation.CubicBezier(0.34f, -0.30f, 0.64f, 1.40f)),
}

/**
 * Collapsible Contextual Studio Tool Panel (ADR-010, spec_02 §5.3):
 * Opens above the Bottom Action Dock only when a layer & active tool tab are selected.
 * Uses pure geometric Compose ImageVector icons for all keyframe, reorder, and delete actions.
 */
@Composable
fun QuickInspector(
    session: EngineSession,
    timeline: TimelineReadModel,
    playheadUs: Long,
    selectedInspector: LayerInspectorReadModel,
    activeTab: InspectorTab,
    effectCatalog: List<EffectCatalogEntryDto>,
    proxyStatuses: Map<Long, ProxyAssetStatus>,
    activeEasing: QuickEasingPreset,
    onSelectEasing: (QuickEasingPreset) -> Unit,
    onClosePanel: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
            .background(StudioColors.BgPanel),
    ) {
        HorizontalDivider(color = StudioColors.BorderStrong, thickness = 1.dp)

        // Compact Tool Panel Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .background(StudioColors.BgElevated)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = selectedInspector.name,
                    color = StudioColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                StudioBadge(
                    text = activeTab.title.uppercase(Locale.US),
                    active = true,
                    monospace = false,
                )
            }
            StudioIconButton(
                icon = StudioIcons.Close,
                contentDescription = "Close Tool Panel",
                onClick = onClosePanel,
                size = 26.dp,
                iconSize = 15.dp,
                tint = StudioColors.TextSecondary,
            )
        }

        HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)

        // Scrollable Tool Body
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
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (preset in QuickEasingPreset.entries) {
                            StudioChip(
                                label = preset.label,
                                selected = preset == activeEasing,
                                onClick = { onSelectEasing(preset) },
                            )
                        }
                        StudioChip(
                            label = if (selectedInspector.positionSeparated) "XYZ Sep" else "XYZ Comb",
                            selected = selectedInspector.positionSeparated,
                            onClick = {
                                runCatching {
                                    session.uiEngine.dispatchCommand(
                                        UiEditCommand.SetSeparatedPosition(
                                            compId = timeline.compId,
                                            layerId = selectedInspector.layerId,
                                            separated = !selectedInspector.positionSeparated,
                                        )
                                    )
                                }
                            },
                        )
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
                        valueText = String.format(Locale.US, "%.0f deg", selectedInspector.rotation.z),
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
                    // Clean-Room Core GPU Effects Add Rail
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (entry in effectCatalog) {
                            StudioChip(
                                label = "+ ${entry.displayName}",
                                selected = false,
                                onClick = {
                                    runCatching {
                                        session.uiEngine.dispatchCommand(
                                            UiEditCommand.AddLayerEffect(
                                                compId = timeline.compId,
                                                layerId = selectedInspector.layerId,
                                                effectTypeId = entry.effectTypeId,
                                            )
                                        )
                                    }
                                },
                            )
                        }
                    }

                    if (selectedInspector.effects.isEmpty()) {
                        Text(
                            text = "No effects applied. Select any GPU shader above to stack on this layer.",
                            color = StudioColors.TextMuted,
                            fontSize = 11.sp,
                        )
                    }

                    selectedInspector.effects.forEachIndexed { fxIdx, fx ->
                        val def = effectCatalog.firstOrNull { it.effectTypeId == fx.effectTypeId }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .background(StudioColors.BgElevated)
                                .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(6.dp))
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
                                    color = StudioColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    if (fxIdx > 0) {
                                        StudioIconButton(
                                            icon = StudioIcons.ChevronUp,
                                            contentDescription = "Move Effect Up",
                                            onClick = {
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
                                            },
                                            size = 26.dp,
                                            iconSize = 15.dp,
                                            tint = StudioColors.TextSecondary,
                                        )
                                    }
                                    if (fxIdx < selectedInspector.effects.lastIndex) {
                                        StudioIconButton(
                                            icon = StudioIcons.ChevronDown,
                                            contentDescription = "Move Effect Down",
                                            onClick = {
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
                                            },
                                            size = 26.dp,
                                            iconSize = 15.dp,
                                            tint = StudioColors.TextSecondary,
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
                                    StudioIconButton(
                                        icon = StudioIcons.Trash,
                                        contentDescription = "Remove Effect",
                                        onClick = {
                                            runCatching {
                                                session.uiEngine.dispatchCommand(
                                                    UiEditCommand.RemoveLayerEffect(
                                                        compId = timeline.compId,
                                                        layerId = selectedInspector.layerId,
                                                        effectId = fx.effectId,
                                                    )
                                                )
                                            }
                                        },
                                        size = 26.dp,
                                        iconSize = 14.dp,
                                        tint = StudioColors.AccentDanger,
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
                            StudioChip(
                                label = "${preset}x",
                                selected = abs(spd - preset) < 0.05f,
                                onClick = {
                                    runCatching {
                                        session.uiEngine.dispatchCommand(
                                            UiEditCommand.SetLayerSpeed(
                                                compId = timeline.compId,
                                                layerId = selectedInspector.layerId,
                                                speed = preset.toDouble(),
                                            )
                                        )
                                    }
                                },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Rate",
                            color = StudioColors.TextSecondary,
                            fontSize = 11.sp,
                            modifier = Modifier.width(44.dp),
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
                            colors = studioSliderColors(),
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = String.format(Locale.US, "%.2fx", spd),
                            color = StudioColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                    }

                    if (selectedInspector.layerKind == "video") {
                        val assetKey = selectedInspector.assetKey56
                        val proxyStatus = assetKey?.let { proxyStatuses[it] }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            StudioChip(
                                label = if (selectedInspector.reversed) "Reversed" else "Reverse",
                                selected = selectedInspector.reversed,
                                onClick = {
                                    val nextReversed = !selectedInspector.reversed
                                    runCatching {
                                        session.uiEngine.dispatchCommand(
                                            UiEditCommand.SetLayerReversed(
                                                compId = timeline.compId,
                                                layerId = selectedInspector.layerId,
                                                reversed = nextReversed,
                                            )
                                        )
                                    }
                                    if (nextReversed && assetKey != null) {
                                        session.requestSmartProxy(assetKey)
                                    }
                                },
                            )

                            if (assetKey != null) {
                                when (proxyStatus?.state) {
                                    ProxyState.READY -> {
                                        StudioBadge(text = "540P PROXY READY", active = true)
                                    }
                                    ProxyState.QUEUED, ProxyState.GENERATING -> {
                                        StudioBadge(
                                            text = "PROXY ${proxyStatus.progressPct}%",
                                            active = true,
                                        )
                                    }
                                    else -> {
                                        StudioChip(
                                            label = "Build 540p Proxy",
                                            selected = false,
                                            onClick = { session.requestSmartProxy(assetKey) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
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
        StudioIconButton(
            icon = if (hasKeyframeAtPlayhead) StudioIcons.KeyframeFilled else StudioIcons.KeyframeOutline,
            contentDescription = if (hasKeyframeAtPlayhead) "Remove Keyframe" else "Add Keyframe",
            onClick = onToggleKeyframe,
            size = 26.dp,
            iconSize = 14.dp,
            tint = if (hasKeyframeAtPlayhead) StudioColors.AccentAmber else StudioColors.TextMuted,
        )
        Text(
            text = label,
            color = StudioColors.TextSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            modifier = Modifier.width(52.dp),
        )
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = range,
            colors = studioSliderColors(),
            modifier = Modifier.weight(1f),
        )
        Text(
            text = valueText,
            color = StudioColors.TextPrimary,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
        )
    }
}

@Composable
private fun studioSliderColors() = SliderDefaults.colors(
    thumbColor = StudioColors.TextPrimary,
    activeTrackColor = StudioColors.AccentBlue,
    inactiveTrackColor = StudioColors.BorderStrong,
)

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
