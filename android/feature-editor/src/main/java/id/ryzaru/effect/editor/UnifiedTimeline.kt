package id.ryzaru.effect.editor

import android.graphics.Bitmap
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.ryzaru.effect.bridge.EngineSession
import id.ryzaru.effect.bridge.uniffi.TimelineLayerSummary
import id.ryzaru.effect.bridge.uniffi.TimelineReadModel
import id.ryzaru.effect.bridge.uniffi.UiEditCommand
import id.ryzaru.effect.editor.ui.StudioColors
import id.ryzaru.effect.editor.ui.StudioIcons
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private enum class TimelineDragMode {
    NONE,
    SCROLL,
    MOVE_CLIP,
    TRIM_LEFT,
    TRIM_RIGHT,
}

/**
 * 60fps Compose Canvas Unified Multi-Track Timeline (ADR-010, spec_02 §5.2):
 * - Sticky Time Ruler with horizontal pinch zoom (10..600 px/s) and playhead scrubbing
 * - Track 0 Primary Spine (M0), Overlays (V1..) above, Audio (A1..) below
 * - Matte studio clip bars with left kind stripe, trim handles with grip notches,
 *   vertical cross-track drag, and amber geometric keyframe diamonds.
 */
@Composable
fun UnifiedTimeline(
    session: EngineSession,
    timeline: TimelineReadModel,
    playheadUs: Long,
    selectedLayerId: String?,
    filmstripRevision: Long,
    filmstripLookup: (Long) -> List<Bitmap>?,
    onScrubPlayhead: (Long) -> Unit,
    onSelectLayer: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    var pxPerSec by remember { mutableFloatStateOf(90f) }
    var scrollPx by remember { mutableFloatStateOf(0f) }

    // Cache ImageBitmap wrappers per video asset keyed by filmstripRevision (0 per-frame allocations)
    val filmstripImages = remember(timeline.layers, filmstripRevision) {
        val map = HashMap<Long, List<ImageBitmap>>()
        for (layer in timeline.layers) {
            val akey = layer.assetKey56 ?: continue
            if (layer.layerKind == "video" && !map.containsKey(akey)) {
                val bmps = filmstripLookup(akey)
                if (!bmps.isNullOrEmpty()) {
                    map[akey] = bmps.map { it.asImageBitmap() }
                }
            }
        }
        map
    }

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
    val latestSelectedId by rememberUpdatedState(selectedLayerId)
    val latestPxPerSec by rememberUpdatedState(pxPerSec)
    val latestScrollPx by rememberUpdatedState(scrollPx)
    val latestOnScrub by rememberUpdatedState(onScrubPlayhead)
    val latestOnSelect by rememberUpdatedState(onSelectLayer)

    val rulerTextPaint = remember(density) {
        Paint().apply {
            isAntiAlias = true
            color = android.graphics.Color.parseColor("#8A93A3")
            textSize = with(density) { 9.5f.sp.toPx() }
            typeface = android.graphics.Typeface.MONOSPACE
        }
    }
    val clipTextPaint = remember(density) {
        Paint().apply {
            isAntiAlias = true
            color = android.graphics.Color.parseColor("#F1F3F5")
            textSize = with(density) { 10.5f.sp.toPx() }
            isFakeBoldText = true
        }
    }

    val trackRowHeightDp = 42.dp
    val trackRowHeightPx = with(density) { trackRowHeightDp.toPx() }
    val handleHitPx = with(density) { 18.dp.toPx() }
    val headerWidthDp = 62.dp

    Column(
        modifier = modifier
            .background(StudioColors.BgCanvas),
    ) {
        // Sticky Time Ruler Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(26.dp)
                .background(StudioColors.BgPanel),
        ) {
            Box(
                modifier = Modifier
                    .width(headerWidthDp)
                    .fillMaxHeight()
                    .background(StudioColors.BgElevated),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "${pxPerSec.toInt()}px/s",
                    color = StudioColors.TextMuted,
                    fontSize = 9.sp,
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
                    },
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
                        val tickH = if (isMajor) size.height * 0.42f else size.height * 0.20f
                        drawLine(
                            color = if (isMajor) StudioColors.BorderStrong else StudioColors.BorderSubtle,
                            start = Offset(x, size.height - tickH),
                            end = Offset(x, size.height),
                            strokeWidth = if (isMajor) 1.5f else 1f,
                        )
                        if (isMajor) {
                            val label = String.format(Locale.US, "%.1fs", t / 1_000_000.0)
                            drawContext.canvas.nativeCanvas.drawText(
                                label,
                                x + 4f,
                                size.height * 0.48f,
                                rulerTextPaint,
                            )
                        }
                    }
                    t += minorStepUs
                }

                // Precision Playhead Cap
                val phX = EditorMath.timeUsToX(playheadUs, pxPerSec, scrollPx)
                if (phX >= -10f && phX <= size.width + 10f) {
                    val halfW = 5.dp.toPx()
                    val capTop = 2.dp.toPx()
                    val capMid = 7.dp.toPx()
                    val capTip = 12.dp.toPx()
                    val cap = Path().apply {
                        moveTo(phX - halfW, capTop)
                        lineTo(phX + halfW, capTop)
                        lineTo(phX + halfW, capMid)
                        lineTo(phX, capTip)
                        lineTo(phX - halfW, capMid)
                        close()
                    }
                    drawPath(cap, StudioColors.AccentAmber)
                    drawLine(
                        color = StudioColors.AccentAmber,
                        start = Offset(phX, capTip - 1f),
                        end = Offset(phX, size.height),
                        strokeWidth = 1.75.dp.toPx(),
                    )
                }
            }
        }

        HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)

        // Multi-Track Area: Compact Track Headers (Left) + 60fps Clip Canvas (Right)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            Column(
                modifier = Modifier
                    .width(headerWidthDp)
                    .fillMaxHeight()
                    .background(StudioColors.BgPanel),
            ) {
                for (trackIdx in trackList) {
                    val isSpine = trackIdx == 0
                    val isAudio = trackIdx < 0
                    val trackIcon = when {
                        isSpine -> StudioIcons.Video
                        isAudio -> StudioIcons.Audio
                        else -> StudioIcons.Layers
                    }
                    val trackLabel = when {
                        isSpine -> "M0"
                        isAudio -> "A${-trackIdx}"
                        else -> "V$trackIdx"
                    }
                    val accentTint = when {
                        isSpine && timeline.magneticPrimaryTrack -> StudioColors.AccentBlue
                        isSpine -> StudioColors.TextPrimary
                        isAudio -> StudioColors.AccentSuccess
                        else -> StudioColors.TextSecondary
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(trackRowHeightDp)
                            .background(
                                when {
                                    isSpine -> StudioColors.BgElevated
                                    isAudio -> Color(0xFF101715)
                                    else -> StudioColors.BgPanel
                                }
                            )
                            .then(
                                if (isSpine) {
                                    Modifier.clickable {
                                        runCatching {
                                            session.uiEngine.dispatchCommand(
                                                UiEditCommand.SetCompMagnetic(
                                                    compId = timeline.compId,
                                                    magnetic = !timeline.magneticPrimaryTrack,
                                                )
                                            )
                                        }
                                    }
                                } else {
                                    Modifier
                                }
                            )
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = trackIcon,
                            contentDescription = trackLabel,
                            tint = accentTint,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = trackLabel,
                            color = accentTint,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            fontWeight = if (isSpine) FontWeight.Bold else FontWeight.Medium,
                        )
                    }
                    HorizontalDivider(color = StudioColors.BorderSubtle, thickness = 1.dp)
                }
            }

            // 1dp vertical separator between track headers and clip canvas
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(StudioColors.BorderSubtle),
            )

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
                            var accDy = 0f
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
                                    accDy += pan.y

                                    when (dragMode) {
                                        TimelineDragMode.SCROLL -> {
                                            scrollPx = max(0f, latestScrollPx - pan.x)
                                        }

                                        TimelineDragMode.MOVE_CLIP -> {
                                            val layer = startLayer ?: continue
                                            if (abs(accDx) < 6f && abs(accDy) < 12f && !txOpened) continue
                                            if (!txOpened) {
                                                session.uiEngine.beginTransaction("Move Clip")
                                                txOpened = true
                                            }
                                            val deltaUs =
                                                ((accDx.toDouble() / latestPxPerSec.toDouble()) * 1_000_000.0).toLong()
                                            val newIn = (layer.inPointUs + deltaUs).coerceAtLeast(0L)

                                            val currentY = down.position.y + accDy
                                            val targetRow = (currentY / trackRowHeightPx).toInt()
                                                .coerceIn(0, tracks.lastIndex)
                                            val rawTargetTrack = tracks[targetRow]
                                            val targetTrack = if (layer.trackIndex < 0) {
                                                rawTargetTrack.coerceAtMost(-1)
                                            } else {
                                                rawTargetTrack.coerceAtLeast(0)
                                            }

                                            runCatching {
                                                session.uiEngine.dispatchCommand(
                                                    UiEditCommand.MoveLayer(
                                                        compId = tl.compId,
                                                        layerId = layer.layerId,
                                                        newTrackIndex = targetTrack,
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
                    },
            ) {
                // Track lane backgrounds & crisp horizontal hairlines
                trackList.forEachIndexed { rowIdx, trackIdx ->
                    val topY = rowIdx * trackRowHeightPx
                    val laneBg = when {
                        trackIdx == 0 -> Color(0xFF131720)
                        trackIdx < 0 -> Color(0xFF0D1412)
                        else -> StudioColors.BgCanvas
                    }
                    drawRect(
                        color = laneBg,
                        topLeft = Offset(0f, topY),
                        size = Size(size.width, trackRowHeightPx),
                    )
                    drawLine(
                        color = StudioColors.BorderSubtle,
                        start = Offset(0f, topY + trackRowHeightPx),
                        end = Offset(size.width, topY + trackRowHeightPx),
                        strokeWidth = 1f,
                    )
                }

                // Matte studio clip bars + accent strip + trim handles + geometric keyframe diamonds
                val padY = 4.dp.toPx()
                val corner = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                val accentBarW = 3.dp.toPx()
                val handleW = 7.dp.toPx()

                for (layer in timeline.layers) {
                    val rowIdx = trackList.indexOf(layer.trackIndex)
                    if (rowIdx < 0) continue
                    val topY = rowIdx * trackRowHeightPx + padY
                    val barH = (trackRowHeightPx - padY * 2f).coerceAtLeast(10f)
                    val leftX = EditorMath.timeUsToX(layer.inPointUs, pxPerSec, scrollPx)
                    val rightX = EditorMath.timeUsToX(layer.outPointUs, pxPerSec, scrollPx)
                    val barW = (rightX - leftX).coerceAtLeast(10f)
                    if (rightX < -10f || leftX > size.width + 10f) continue

                    val (fill, barAccent) = clipPalette(layer.layerKind)
                    val alpha = if (layer.visible) 1f else 0.35f
                    val isSelected = layer.layerId == selectedLayerId

                    // Matte clip body
                    drawRoundRect(
                        color = fill.copy(alpha = alpha),
                        topLeft = Offset(leftX, topY),
                        size = Size(barW, barH),
                        cornerRadius = corner,
                    )

                    // Cached WebP filmstrip thumbnails tiled inside video clip bars (spec_03 §7.1)
                    val strip = if (layer.layerKind == "video") {
                        layer.assetKey56?.let { filmstripImages[it] }
                    } else {
                        null
                    }
                    if (!strip.isNullOrEmpty() && barW > 14f) {
                        val tileH = barH.roundToInt().coerceAtLeast(1)
                        val firstImg = strip[0]
                        val aspect = firstImg.width.toFloat() / firstImg.height.coerceAtLeast(1).toFloat()
                        val tileW = (barH * aspect).roundToInt().coerceIn(20, 72)
                        clipRect(
                            left = leftX.coerceAtLeast(0f),
                            top = topY,
                            right = (leftX + barW).coerceAtMost(size.width),
                            bottom = topY + barH,
                        ) {
                            val totalTiles = ((barW / tileW.toFloat()).toInt() + 1).coerceAtLeast(1)
                            for (tIdx in 0 until totalTiles) {
                                val tx = (leftX + tIdx * tileW).roundToInt()
                                if (tx + tileW < 0 || tx > size.width.toInt()) continue
                                val imgIdx = ((tIdx * strip.size) / totalTiles).coerceIn(0, strip.lastIndex)
                                drawImage(
                                    image = strip[imgIdx],
                                    dstOffset = IntOffset(tx, topY.roundToInt()),
                                    dstSize = IntSize(tileW, tileH),
                                    alpha = 0.72f * alpha,
                                )
                            }
                            drawRect(
                                color = Color(0x66090A0D),
                                topLeft = Offset(leftX, topY),
                                size = Size(barW, barH),
                            )
                        }
                    }

                    // Subtle border when unselected
                    if (!isSelected) {
                        drawRoundRect(
                            color = StudioColors.BorderStrong.copy(alpha = 0.65f * alpha),
                            topLeft = Offset(leftX, topY),
                            size = Size(barW, barH),
                            cornerRadius = corner,
                            style = Stroke(width = 1.dp.toPx()),
                        )
                        // Saturated left kind indicator stripe
                        drawRoundRect(
                            color = barAccent.copy(alpha = alpha),
                            topLeft = Offset(leftX, topY),
                            size = Size(accentBarW.coerceAtMost(barW), barH),
                            cornerRadius = corner,
                        )
                    } else {
                        // Crisp white selection frame + solid trim handles with dark grip notches
                        drawRoundRect(
                            color = StudioColors.TextPrimary,
                            topLeft = Offset(leftX, topY),
                            size = Size(barW, barH),
                            cornerRadius = corner,
                            style = Stroke(width = 1.6.dp.toPx()),
                        )
                        drawRoundRect(
                            color = StudioColors.TextPrimary,
                            topLeft = Offset(leftX, topY),
                            size = Size(handleW, barH),
                            cornerRadius = corner,
                        )
                        drawRoundRect(
                            color = StudioColors.TextPrimary,
                            topLeft = Offset(leftX + barW - handleW, topY),
                            size = Size(handleW, barH),
                            cornerRadius = corner,
                        )
                        val notchTop = topY + barH * 0.30f
                        val notchBot = topY + barH * 0.70f
                        drawLine(
                            color = StudioColors.BgVoid,
                            start = Offset(leftX + handleW * 0.5f, notchTop),
                            end = Offset(leftX + handleW * 0.5f, notchBot),
                            strokeWidth = 1.2.dp.toPx(),
                        )
                        drawLine(
                            color = StudioColors.BgVoid,
                            start = Offset(leftX + barW - handleW * 0.5f, notchTop),
                            end = Offset(leftX + barW - handleW * 0.5f, notchBot),
                            strokeWidth = 1.2.dp.toPx(),
                        )
                    }

                    // Geometric keyframe diamonds
                    val dSize = 3.8.dp.toPx()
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
                            drawPath(diamond, StudioColors.AccentAmber)
                        }
                    }

                    // Clip label (with [REV] tag when reversed)
                    if (barW > 30f) {
                        val labelOffset = if (isSelected) handleW + 5f else accentBarW + 6f
                        val displayTitle = if (layer.reversed) {
                            "[REV] ${layer.name.take(14)}"
                        } else {
                            layer.name.take(18)
                        }
                        drawContext.canvas.nativeCanvas.drawText(
                            displayTitle,
                            leftX + labelOffset,
                            topY + barH * 0.54f,
                            clipTextPaint,
                        )
                    }
                }

                // Full-height Amber Playhead Needle
                val phX = EditorMath.timeUsToX(playheadUs, pxPerSec, scrollPx)
                if (phX >= -2f && phX <= size.width + 2f) {
                    drawLine(
                        color = StudioColors.AccentAmber,
                        start = Offset(phX, 0f),
                        end = Offset(phX, size.height),
                        strokeWidth = 1.75.dp.toPx(),
                    )
                }
            }
        }
    }
}

private fun clipPalette(layerKind: String): Pair<Color, Color> = when (layerKind) {
    "video" -> StudioColors.ClipVideo to StudioColors.ClipVideoBar
    "image" -> StudioColors.ClipImage to StudioColors.ClipImageBar
    "text" -> StudioColors.ClipText to StudioColors.ClipTextBar
    "audio" -> StudioColors.ClipAudio to StudioColors.ClipAudioBar
    "adjustment" -> StudioColors.ClipAdjust to StudioColors.ClipAdjustBar
    else -> StudioColors.ClipSolid to StudioColors.ClipSolidBar
}
