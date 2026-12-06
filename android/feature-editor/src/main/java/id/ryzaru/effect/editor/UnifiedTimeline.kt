package id.ryzaru.effect.editor

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.ryzaru.effect.bridge.EngineSession
import id.ryzaru.effect.bridge.uniffi.TimelineLayerSummary
import id.ryzaru.effect.bridge.uniffi.TimelineReadModel
import id.ryzaru.effect.bridge.uniffi.UiEditCommand
import kotlin.math.abs
import kotlin.math.max

private enum class TimelineDragMode {
    NONE,
    SCROLL,
    MOVE_CLIP,
    TRIM_LEFT,
    TRIM_RIGHT,
}

/**
 * 60fps Compose Canvas Unified Timeline v1 (spec_02 §5.2):
 * - Sticky Time Ruler with horizontal pinch zoom (10..600 px/s) & playhead scrub
 * - Track 0 Primary Spine with 1-tap Magnetic Mode toggle, Overlays (>0) above, Audio (<0) below
 * - Clip bars with keyframe diamonds, left/right trim handles, drag-move, Split, Duplicate, Delete, Undo/Redo.
 */
@Composable
fun UnifiedTimeline(
    session: EngineSession,
    timeline: TimelineReadModel,
    playheadUs: Long,
    isPlaying: Boolean,
    selectedLayerId: String?,
    onTogglePlay: () -> Unit,
    onScrubPlayhead: (Long) -> Unit,
    onSelectLayer: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    var pxPerSec by remember { mutableFloatStateOf(90f) }
    var scrollPx by remember { mutableFloatStateOf(0f) }

    val trackList = remember(timeline.layers) {
        val set = sortedSetOf<Int>()
        set.add(1)
        set.add(0)
        set.add(-1)
        for (l in timeline.layers) {
            set.add(l.trackIndex)
        }
        // Top-to-bottom: overlays descending (>0), Primary Spine (0), audio descending (<0)
        set.sortedDescending()
    }

    val latestTimeline by rememberUpdatedState(timeline)
    val latestTracks by rememberUpdatedState(trackList)
    val latestPlayheadUs by rememberUpdatedState(playheadUs)
    val latestSelectedId by rememberUpdatedState(selectedLayerId)
    val latestPxPerSec by rememberUpdatedState(pxPerSec)
    val latestScrollPx by rememberUpdatedState(scrollPx)
    val latestOnScrub by rememberUpdatedState(onScrubPlayhead)
    val latestOnSelect by rememberUpdatedState(onSelectLayer)

    val rulerTextPaint = remember(density) {
        Paint().apply {
            isAntiAlias = true
            color = android.graphics.Color.parseColor("#94A3B8")
            textSize = with(density) { 10.sp.toPx() }
        }
    }
    val clipTextPaint = remember(density) {
        Paint().apply {
            isAntiAlias = true
            color = android.graphics.Color.WHITE
            textSize = with(density) { 11.sp.toPx() }
            isFakeBoldText = true
        }
    }

    val selectedLayer = remember(timeline.layers, selectedLayerId) {
        timeline.layers.firstOrNull { it.layerId == selectedLayerId }
    }
    val canSplitSelected = selectedLayer != null &&
        playheadUs > selectedLayer.inPointUs &&
        playheadUs < selectedLayer.outPointUs

    val trackRowHeightDp = 42.dp
    val trackRowHeightPx = with(density) { trackRowHeightDp.toPx() }
    val handleHitPx = with(density) { 18.dp.toPx() }
    val headerWidthDp = 76.dp

    Column(
        modifier = modifier
            .background(Color(0xFF11141D))
    ) {
        // Compact NLE Transport & Quick Action Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF161B26))
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val btnPad = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                OutlinedButton(
                    contentPadding = btnPad,
                    modifier = Modifier.height(30.dp),
                    onClick = onTogglePlay,
                ) {
                    Text(if (isPlaying) "⏸" else "▶", fontSize = 12.sp)
                }
                Text(
                    text = "${EditorMath.formatTimecode(playheadUs)} / ${EditorMath.formatTimecode(timeline.durationUs)}",
                    color = Color(0xFFE2E8F0),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val miniPad = PaddingValues(horizontal = 7.dp, vertical = 2.dp)
                OutlinedButton(
                    contentPadding = miniPad,
                    modifier = Modifier.height(28.dp),
                    enabled = canSplitSelected,
                    onClick = {
                        val layer = selectedLayer ?: return@OutlinedButton
                        runCatching {
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.SplitLayer(
                                    compId = timeline.compId,
                                    layerId = layer.layerId,
                                    splitTimeUs = playheadUs,
                                )
                            )
                        }
                    },
                ) {
                    Text("Split", fontSize = 11.sp)
                }
                OutlinedButton(
                    contentPadding = miniPad,
                    modifier = Modifier.height(28.dp),
                    enabled = selectedLayer != null,
                    onClick = {
                        val layer = selectedLayer ?: return@OutlinedButton
                        runCatching {
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.DuplicateLayer(
                                    compId = timeline.compId,
                                    layerId = layer.layerId,
                                )
                            )
                        }
                    },
                ) {
                    Text("Dup", fontSize = 11.sp)
                }
                OutlinedButton(
                    contentPadding = miniPad,
                    modifier = Modifier.height(28.dp),
                    enabled = selectedLayer != null,
                    onClick = {
                        val layer = selectedLayer ?: return@OutlinedButton
                        runCatching {
                            session.uiEngine.dispatchCommand(
                                UiEditCommand.DeleteLayer(
                                    compId = timeline.compId,
                                    layerId = layer.layerId,
                                )
                            )
                            onSelectLayer(null)
                        }
                    },
                ) {
                    Text("Del", fontSize = 11.sp, color = Color(0xFFFCA5A5))
                }
                OutlinedButton(
                    contentPadding = miniPad,
                    modifier = Modifier.height(28.dp),
                    enabled = timeline.canUndo,
                    onClick = { runCatching { session.uiEngine.undo() } },
                ) {
                    Text("↶", fontSize = 13.sp)
                }
                OutlinedButton(
                    contentPadding = miniPad,
                    modifier = Modifier.height(28.dp),
                    enabled = timeline.canRedo,
                    onClick = { runCatching { session.uiEngine.redo() } },
                ) {
                    Text("↷", fontSize = 13.sp)
                }
            }
        }

        HorizontalDivider(color = Color(0xFF23293A), thickness = 1.dp)

        // Sticky Time Ruler Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .background(Color(0xFF131722))
        ) {
            Box(
                modifier = Modifier
                    .width(headerWidthDp)
                    .fillMaxHeight()
                    .background(Color(0xFF161B26)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "${pxPerSec.toInt()}px/s",
                    color = Color(0xFF64748B),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            latestOnScrub(
                                EditorMath.xToTimeUs(down.position.x, latestPxPerSec, latestScrollPx)
                            )
                            do {
                                val event = awaitPointerEvent()
                                val pressedCount = event.changes.count { it.pressed }
                                if (pressedCount >= 2) {
                                    val zoom = event.calculateZoom()
                                    val pan = event.calculatePan()
                                    if (abs(zoom - 1f) > 0.002f) {
                                        pxPerSec = EditorMath.clampZoomPxPerSec(latestPxPerSec * zoom)
                                    }
                                    scrollPx = max(0f, latestScrollPx - pan.x)
                                } else {
                                    val curr = event.changes.firstOrNull { it.pressed }
                                    if (curr != null && curr.positionChanged()) {
                                        latestOnScrub(
                                            EditorMath.xToTimeUs(
                                                curr.position.x,
                                                latestPxPerSec,
                                                latestScrollPx,
                                            )
                                        )
                                        curr.consume()
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }
            ) {
                val majorStepUs = EditorMath.chooseRulerMajorStepUs(pxPerSec)
                val minorStepUs = (majorStepUs / 4L).coerceAtLeast(25_000L)
                val startUs = EditorMath.xToTimeUs(0f, pxPerSec, scrollPx)
                val endUs = EditorMath.xToTimeUs(size.width, pxPerSec, scrollPx) + majorStepUs
                val firstMinor = (startUs / minorStepUs) * minorStepUs

                var t = firstMinor
                while (t <= endUs) {
                    val x = EditorMath.timeUsToX(t, pxPerSec, scrollPx)
                    if (x >= -2f && x <= size.width + 2f) {
                        val isMajor = (t % majorStepUs) == 0L
                        val tickH = if (isMajor) size.height * 0.45f else size.height * 0.22f
                        drawLine(
                            color = if (isMajor) Color(0xFF64748B) else Color(0xFF334155),
                            start = Offset(x, size.height - tickH),
                            end = Offset(x, size.height),
                            strokeWidth = if (isMajor) 1.5f else 1f,
                        )
                        if (isMajor) {
                            val label = String.format(java.util.Locale.US, "%.1fs", t / 1_000_000.0)
                            drawContext.canvas.nativeCanvas.drawText(
                                label,
                                x + 4f,
                                size.height * 0.46f,
                                rulerTextPaint,
                            )
                        }
                    }
                    t += minorStepUs
                }

                // Playhead triangle cap on ruler
                val phX = EditorMath.timeUsToX(playheadUs, pxPerSec, scrollPx)
                if (phX >= -10f && phX <= size.width + 10f) {
                    val cap = Path().apply {
                        moveTo(phX - 6.dp.toPx(), 2f)
                        lineTo(phX + 6.dp.toPx(), 2f)
                        lineTo(phX, 11.dp.toPx())
                        close()
                    }
                    drawPath(cap, Color(0xFFF97316))
                    drawLine(
                        color = Color(0xFFF97316),
                        start = Offset(phX, 10.dp.toPx()),
                        end = Offset(phX, size.height),
                        strokeWidth = 2.dp.toPx(),
                    )
                }
            }
        }

        HorizontalDivider(color = Color(0xFF23293A), thickness = 1.dp)

        // Multi-Track Area: Track Headers (Left) + 60fps Clip Canvas (Right)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            // Track Headers including Track 0 Magnetic Toggle
            Column(
                modifier = Modifier
                    .width(headerWidthDp)
                    .fillMaxHeight()
                    .background(Color(0xFF141824))
            ) {
                for (trackIdx in trackList) {
                    val isSpine = trackIdx == 0
                    val isAudio = trackIdx < 0
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(trackRowHeightDp)
                            .background(
                                when {
                                    isSpine -> Color(0xFF1A2234)
                                    isAudio -> Color(0xFF111C1B)
                                    else -> Color(0xFF141824)
                                }
                            )
                            .padding(horizontal = 4.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (isSpine) {
                            Column(
                                horizontalAlignment = Alignment.Start,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "MAIN 0",
                                    color = Color(0xFF93C5FD),
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(
                                            if (timeline.magneticPrimaryTrack) Color(0xFF2563EB)
                                            else Color(0xFF2A3142)
                                        )
                                        .border(
                                            width = 1.dp,
                                            color = if (timeline.magneticPrimaryTrack) Color(0xFF60A5FA)
                                            else Color(0xFF475569),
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
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                ) {
                                    Text(
                                        text = if (timeline.magneticPrimaryTrack) "MAG ON" else "MAG OFF",
                                        color = Color.White,
                                        fontSize = 8.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = if (isAudio) "AUD ${-trackIdx}" else "OV $trackIdx",
                                color = if (isAudio) Color(0xFF6EE7B7) else Color(0xFFCBD5E1),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                    HorizontalDivider(color = Color(0xFF1E2433), thickness = 1.dp)
                }
            }

            // 60fps Clips & Trim/Move Gesture Canvas
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val tracks = latestTracks
                            val tl = latestTimeline
                            val zoom = latestPxPerSec
                            val scroll = latestScrollPx

                            val rowIdx = (down.position.y / trackRowHeightPx).toInt()
                            val hitTrack = tracks.getOrNull(rowIdx)

                            var hitLayer: TimelineLayerSummary? = null
                            var dragMode = TimelineDragMode.SCROLL

                            if (hitTrack != null) {
                                val candidates = tl.layers.filter { it.trackIndex == hitTrack }
                                for (layer in candidates.asReversed()) {
                                    val leftX = EditorMath.timeUsToX(layer.inPointUs, zoom, scroll)
                                    val rightX = EditorMath.timeUsToX(layer.outPointUs, zoom, scroll)
                                    val isSel = layer.layerId == latestSelectedId
                                    if (isSel && abs(down.position.x - leftX) <= handleHitPx) {
                                        hitLayer = layer
                                        dragMode = TimelineDragMode.TRIM_LEFT
                                        break
                                    }
                                    if (isSel && abs(down.position.x - rightX) <= handleHitPx) {
                                        hitLayer = layer
                                        dragMode = TimelineDragMode.TRIM_RIGHT
                                        break
                                    }
                                    if (down.position.x in leftX..rightX) {
                                        hitLayer = layer
                                        dragMode = TimelineDragMode.MOVE_CLIP
                                        break
                                    }
                                }
                            }

                            if (hitLayer != null) {
                                latestOnSelect(hitLayer.layerId)
                            } else {
                                latestOnSelect(null)
                            }

                            val startLayer = hitLayer
                            var accDx = 0f
                            var txOpened = false

                            try {
                                do {
                                    val event = awaitPointerEvent()
                                    val pressedCount = event.changes.count { it.pressed }
                                    if (pressedCount >= 2) {
                                        val pinch = event.calculateZoom()
                                        val pan = event.calculatePan()
                                        if (abs(pinch - 1f) > 0.002f) {
                                            pxPerSec = EditorMath.clampZoomPxPerSec(latestPxPerSec * pinch)
                                        }
                                        scrollPx = max(0f, latestScrollPx - pan.x)
                                        continue
                                    }

                                    val pan = event.calculatePan()
                                    if (abs(pan.x) < 0.2f && abs(pan.y) < 0.2f) continue
                                    accDx += pan.x

                                    when (dragMode) {
                                        TimelineDragMode.SCROLL -> {
                                            scrollPx = max(0f, latestScrollPx - pan.x)
                                        }
                                        TimelineDragMode.MOVE_CLIP -> {
                                            val layer = startLayer ?: continue
                                            if (abs(accDx) < 6f && !txOpened) continue
                                            if (!txOpened) {
                                                session.uiEngine.beginTransaction("Move Clip")
                                                txOpened = true
                                            }
                                            val deltaUs =
                                                ((accDx.toDouble() / latestPxPerSec.toDouble()) * 1_000_000.0).toLong()
                                            val newIn = (layer.inPointUs + deltaUs).coerceAtLeast(0L)
                                            runCatching {
                                                session.uiEngine.dispatchCommand(
                                                    UiEditCommand.MoveLayer(
                                                        compId = tl.compId,
                                                        layerId = layer.layerId,
                                                        newTrackIndex = layer.trackIndex,
                                                        newInPointUs = newIn,
                                                    )
                                                )
                                            }
                                        }
                                        TimelineDragMode.TRIM_LEFT -> {
                                            val layer = startLayer ?: continue
                                            if (!txOpened) {
                                                session.uiEngine.beginTransaction("Trim Clip In")
                                                txOpened = true
                                            }
                                            val deltaUs =
                                                ((accDx.toDouble() / latestPxPerSec.toDouble()) * 1_000_000.0).toLong()
                                            val minDurUs = 100_000L
                                            val newIn = (layer.inPointUs + deltaUs)
                                                .coerceIn(0L, (layer.outPointUs - minDurUs).coerceAtLeast(0L))
                                            runCatching {
                                                session.uiEngine.dispatchCommand(
                                                    UiEditCommand.TrimLayer(
                                                        compId = tl.compId,
                                                        layerId = layer.layerId,
                                                        newInPointUs = newIn,
                                                        newOutPointUs = layer.outPointUs,
                                                    )
                                                )
                                            }
                                        }
                                        TimelineDragMode.TRIM_RIGHT -> {
                                            val layer = startLayer ?: continue
                                            if (!txOpened) {
                                                session.uiEngine.beginTransaction("Trim Clip Out")
                                                txOpened = true
                                            }
                                            val deltaUs =
                                                ((accDx.toDouble() / latestPxPerSec.toDouble()) * 1_000_000.0).toLong()
                                            val minDurUs = 100_000L
                                            val newOut = (layer.outPointUs + deltaUs)
                                                .coerceAtLeast(layer.inPointUs + minDurUs)
                                            runCatching {
                                                session.uiEngine.dispatchCommand(
                                                    UiEditCommand.TrimLayer(
                                                        compId = tl.compId,
                                                        layerId = layer.layerId,
                                                        newInPointUs = layer.inPointUs,
                                                        newOutPointUs = newOut,
                                                    )
                                                )
                                            }
                                        }
                                        TimelineDragMode.NONE -> {}
                                    }

                                    event.changes.forEach { change ->
                                        if (change.positionChanged()) change.consume()
                                    }
                                } while (event.changes.any { it.pressed })
                            } finally {
                                if (txOpened) {
                                    runCatching { session.uiEngine.commitTransaction() }
                                }
                            }
                        }
                    }
            ) {
                // Track lane backgrounds & horizontal gridlines
                trackList.forEachIndexed { rowIdx, trackIdx ->
                    val topY = rowIdx * trackRowHeightPx
                    val laneBg = when {
                        trackIdx == 0 -> Color(0xFF171D2C)
                        trackIdx < 0 -> Color(0xFF0F1718)
                        else -> Color(0xFF11141D)
                    }
                    drawRect(
                        color = laneBg,
                        topLeft = Offset(0f, topY),
                        size = Size(size.width, trackRowHeightPx),
                    )
                    drawLine(
                        color = Color(0xFF1E2433),
                        start = Offset(0f, topY + trackRowHeightPx),
                        end = Offset(size.width, topY + trackRowHeightPx),
                        strokeWidth = 1f,
                    )
                }

                // Clip bars + keyframe diamonds + trim handles
                val padY = 5.dp.toPx()
                val corner = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                val handleW = 7.dp.toPx()

                for (layer in timeline.layers) {
                    val rowIdx = trackList.indexOf(layer.trackIndex)
                    if (rowIdx < 0) continue
                    val topY = rowIdx * trackRowHeightPx + padY
                    val barH = (trackRowHeightPx - padY * 2f).coerceAtLeast(10f)
                    val leftX = EditorMath.timeUsToX(layer.inPointUs, pxPerSec, scrollPx)
                    val rightX = EditorMath.timeUsToX(layer.outPointUs, pxPerSec, scrollPx)
                    val barW = (rightX - leftX).coerceAtLeast(8f)
                    if (rightX < -10f || leftX > size.width + 10f) continue

                    val fill = clipFillColor(layer.layerKind)
                    val isSelected = layer.layerId == selectedLayerId

                    drawRoundRect(
                        color = if (layer.visible) fill else fill.copy(alpha = 0.35f),
                        topLeft = Offset(leftX, topY),
                        size = Size(barW, barH),
                        cornerRadius = corner,
                    )

                    if (isSelected) {
                        drawRoundRect(
                            color = Color(0xFFF8FAFC),
                            topLeft = Offset(leftX, topY),
                            size = Size(barW, barH),
                            cornerRadius = corner,
                            style = Stroke(width = 2.dp.toPx()),
                        )
                        // Left & Right Trim Handles
                        drawRoundRect(
                            color = Color(0xFFF8FAFC),
                            topLeft = Offset(leftX, topY),
                            size = Size(handleW, barH),
                            cornerRadius = corner,
                        )
                        drawRoundRect(
                            color = Color(0xFFF8FAFC),
                            topLeft = Offset(leftX + barW - handleW, topY),
                            size = Size(handleW, barH),
                            cornerRadius = corner,
                        )
                    }

                    // Keyframe diamonds (◆) inside clip bar
                    val dSize = 4.dp.toPx()
                    val kfY = topY + barH - 6.dp.toPx()
                    for (kfUs in layer.keyframeTimesUs) {
                        val kx = EditorMath.timeUsToX(kfUs, pxPerSec, scrollPx)
                        if (kx in leftX..rightX) {
                            val diamond = Path().apply {
                                moveTo(kx, kfY - dSize)
                                lineTo(kx + dSize, kfY)
                                lineTo(kx, kfY + dSize)
                                lineTo(kx - dSize, kfY)
                                close()
                            }
                            drawPath(diamond, Color(0xFFFBBF24))
                        }
                    }

                    // Clip label
                    if (barW > 28f) {
                        drawContext.canvas.nativeCanvas.drawText(
                            layer.name.take(16),
                            leftX + handleW + 5f,
                            topY + barH * 0.56f,
                            clipTextPaint,
                        )
                    }
                }

                // Full-height Playhead Needle
                val phX = EditorMath.timeUsToX(playheadUs, pxPerSec, scrollPx)
                if (phX >= -2f && phX <= size.width + 2f) {
                    drawLine(
                        color = Color(0xFFF97316),
                        start = Offset(phX, 0f),
                        end = Offset(phX, size.height),
                        strokeWidth = 2.dp.toPx(),
                    )
                }
            }
        }
    }
}

private fun clipFillColor(layerKind: String): Color = when (layerKind) {
    "video" -> Color(0xFF4F46E5)
    "image" -> Color(0xFF0D9488)
    "text" -> Color(0xFFD97706)
    "audio" -> Color(0xFF059669)
    "adjustment" -> Color(0xFF9333EA)
    else -> Color(0xFF2563EB)
}
