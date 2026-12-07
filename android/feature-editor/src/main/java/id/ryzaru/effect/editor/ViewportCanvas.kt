package id.ryzaru.effect.editor

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import id.ryzaru.effect.bridge.EngineSession
import id.ryzaru.effect.bridge.uniffi.LayerInspectorReadModel
import id.ryzaru.effect.bridge.uniffi.UiEditCommand
import id.ryzaru.effect.bridge.uniffi.UiInterpolation
import id.ryzaru.effect.bridge.uniffi.Vec3Dto
import id.ryzaru.effect.editor.ui.StudioColors
import kotlin.math.abs

/**
 * Preview Viewport (spec_02 §5.1, ADR-010):
 * - Hosts GPU SurfaceView bound to C++20 RenderHAL (`EngineSession`)
 * - Draws precision bounding box, 4 corner scale handles, rotation handle, anchor crosshair,
 *   and magnetic snap guides.
 * - Coalesces touch drag / pinch / rotate into a single Rust History transaction.
 */
@Composable
fun ViewportCanvas(
    session: EngineSession,
    compId: String,
    compWidth: Int,
    compHeight: Int,
    playheadUs: Long,
    selectedInspector: LayerInspectorReadModel?,
    activeEasing: UiInterpolation,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val snapThresholdPx = with(density) { 8.dp.toPx() }

    var surfaceSize by remember { mutableStateOf(IntSize(1, 1)) }
    var snappedVerticalCompX by remember { mutableStateOf<Float?>(null) }
    var snappedHorizontalCompY by remember { mutableStateOf<Float?>(null) }

    val latestInspector by rememberUpdatedState(selectedInspector)
    val latestPlayheadUs by rememberUpdatedState(playheadUs)
    val latestCompW by rememberUpdatedState(compWidth.coerceAtLeast(1).toFloat())
    val latestCompH by rememberUpdatedState(compHeight.coerceAtLeast(1).toFloat())
    val latestEasing by rememberUpdatedState(activeEasing)
    val latestSurfaceSize by rememberUpdatedState(surfaceSize)

    Box(
        modifier = modifier
            .background(StudioColors.BgVoid)
            .onSizeChanged { surfaceSize = it },
    ) {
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
                                rect.height().coerceAtLeast(1),
                            )
                        }

                        override fun surfaceChanged(
                            holder: SurfaceHolder,
                            format: Int,
                            width: Int,
                            height: Int,
                        ) {
                            session.resizeSurface(width, height)
                        }

                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            session.detachSurface()
                        }
                    })
                }
            },
        )

        // Transparent interactive gizmo + snap guide overlay
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(compId) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        val startInsp = latestInspector ?: return@awaitEachGesture
                        val layerId = startInsp.layerId
                        val vp = EditorMath.computeAspectFitViewport(
                            latestSurfaceSize.width.toFloat(),
                            latestSurfaceSize.height.toFloat(),
                            latestCompW,
                            latestCompH,
                        )

                        var curPosX = startInsp.position.x
                        var curPosY = startInsp.position.y
                        val curPosZ = startInsp.position.z
                        var curScaleX = startInsp.scale.x
                        var curScaleY = startInsp.scale.y
                        val curScaleZ = startInsp.scale.z
                        val curRotX = startInsp.rotation.x
                        val curRotY = startInsp.rotation.y
                        var curRotZ = startInsp.rotation.z

                        val posAnimated = startInsp.positionKeyframes.isNotEmpty()
                        val scaleAnimated = startInsp.scaleKeyframes.isNotEmpty()
                        val rotAnimated = startInsp.rotationKeyframes.isNotEmpty()

                        var txOpened = false
                        try {
                            do {
                                val event = awaitPointerEvent()
                                val pan = event.calculatePan()
                                val zoom = event.calculateZoom()
                                val rotDelta = event.calculateRotation()

                                val hasPan = abs(pan.x) > 0.25f || abs(pan.y) > 0.25f
                                val hasZoom = abs(zoom - 1f) > 0.002f
                                val hasRot = abs(rotDelta) > 0.1f

                                if (hasPan || hasZoom || hasRot) {
                                    if (!txOpened) {
                                        session.uiEngine.beginTransaction("Viewport Transform")
                                        txOpened = true
                                    }
                                    val kfTime = latestPlayheadUs
                                    val easing = latestEasing

                                    if (hasPan) {
                                        val deltaComp = EditorMath.screenToCompDelta(pan.x, pan.y, vp)
                                        curPosX += deltaComp.x
                                        curPosY += deltaComp.y
                                        val snapThreshComp = snapThresholdPx / vp.scale.coerceAtLeast(1e-3f)
                                        val snapped = EditorMath.snapPositionToGuides(
                                            candX = curPosX,
                                            candY = curPosY,
                                            compW = latestCompW,
                                            compH = latestCompH,
                                            thresholdCompUnits = snapThreshComp,
                                        )
                                        snappedVerticalCompX = snapped.snappedVerticalCompX
                                        snappedHorizontalCompY = snapped.snappedHorizontalCompY
                                        runCatching {
                                            session.uiEngine.dispatchCommand(
                                                UiEditCommand.SetLayerPosition(
                                                    compId = compId,
                                                    layerId = layerId,
                                                    position = Vec3Dto(snapped.x, snapped.y, curPosZ),
                                                    keyframeTimeUs = if (posAnimated) kfTime else null,
                                                    easing = easing,
                                                )
                                            )
                                        }
                                    }

                                    if (hasZoom) {
                                        curScaleX = (curScaleX * zoom).coerceIn(0.05f, 12f)
                                        curScaleY = (curScaleY * zoom).coerceIn(0.05f, 12f)
                                        runCatching {
                                            session.uiEngine.dispatchCommand(
                                                UiEditCommand.SetLayerScale(
                                                    compId = compId,
                                                    layerId = layerId,
                                                    scale = Vec3Dto(curScaleX, curScaleY, curScaleZ),
                                                    keyframeTimeUs = if (scaleAnimated) kfTime else null,
                                                    easing = easing,
                                                )
                                            )
                                        }
                                    }

                                    if (hasRot) {
                                        curRotZ += rotDelta
                                        runCatching {
                                            session.uiEngine.dispatchCommand(
                                                UiEditCommand.SetLayerRotation(
                                                    compId = compId,
                                                    layerId = layerId,
                                                    rotation = Vec3Dto(curRotX, curRotY, curRotZ),
                                                    keyframeTimeUs = if (rotAnimated) kfTime else null,
                                                    easing = easing,
                                                )
                                            )
                                        }
                                    }

                                    event.changes.forEach { change ->
                                        if (change.positionChanged()) change.consume()
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                        } finally {
                            snappedVerticalCompX = null
                            snappedHorizontalCompY = null
                            if (txOpened) {
                                runCatching { session.uiEngine.commitTransaction() }
                            }
                        }
                    }
                },
        ) {
            val vp = EditorMath.computeAspectFitViewport(
                size.width,
                size.height,
                compWidth.coerceAtLeast(1).toFloat(),
                compHeight.coerceAtLeast(1).toFloat(),
            )

            // Precision composition boundary frame
            drawRect(
                color = StudioColors.BorderStrong.copy(alpha = 0.85f),
                topLeft = Offset(vp.left, vp.top),
                size = Size(vp.width, vp.height),
                style = Stroke(width = 1.dp.toPx()),
            )

            // Active magnetic snap guides
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
            snappedVerticalCompX?.let { cx ->
                val sx = EditorMath.compToScreen(cx, 0f, vp).x
                drawLine(
                    color = StudioColors.AccentCyan,
                    start = Offset(sx, vp.top),
                    end = Offset(sx, vp.top + vp.height),
                    strokeWidth = 1.5.dp.toPx(),
                    pathEffect = dashEffect,
                )
            }
            snappedHorizontalCompY?.let { cy ->
                val sy = EditorMath.compToScreen(0f, cy, vp).y
                drawLine(
                    color = StudioColors.AccentCyan,
                    start = Offset(vp.left, sy),
                    end = Offset(vp.left + vp.width, sy),
                    strokeWidth = 1.5.dp.toPx(),
                    pathEffect = dashEffect,
                )
            }

            // Selected layer bounding box + 4 scale corners + rotation handle + anchor point
            val insp = selectedInspector ?: return@Canvas
            if (!insp.visible) return@Canvas

            val iw = insp.intrinsicWidth
            val ih = insp.intrinsicHeight
            val ax = insp.anchor.x
            val ay = insp.anchor.y
            val sx = insp.scale.x
            val sy = insp.scale.y
            val rz = insp.rotation.z
            val px = insp.position.x
            val py = insp.position.y

            fun toOffset(lx: Float, ly: Float): Offset {
                val c = EditorMath.transformLayerPointToComp(lx, ly, ax, ay, sx, sy, rz, px, py)
                val sc = EditorMath.compToScreen(c.x, c.y, vp)
                return Offset(sc.x, sc.y)
            }

            val tl = toOffset(0f, 0f)
            val tr = toOffset(iw, 0f)
            val br = toOffset(iw, ih)
            val bl = toOffset(0f, ih)
            val topMid = Offset((tl.x + tr.x) * 0.5f, (tl.y + tr.y) * 0.5f)
            val anchorScreen = EditorMath.compToScreen(px, py, vp).let { Offset(it.x, it.y) }

            val boxColor = StudioColors.AccentBlue
            val strokeW = 1.5.dp.toPx()
            drawLine(boxColor, tl, tr, strokeWidth = strokeW)
            drawLine(boxColor, tr, br, strokeWidth = strokeW)
            drawLine(boxColor, br, bl, strokeWidth = strokeW)
            drawLine(boxColor, bl, tl, strokeWidth = strokeW)

            // 4 corner scale handles
            val handleRadius = 5.dp.toPx()
            for (corner in listOf(tl, tr, br, bl)) {
                drawCircle(StudioColors.BgVoid, radius = handleRadius, center = corner)
                drawCircle(boxColor, radius = handleRadius, center = corner, style = Stroke(1.8.dp.toPx()))
            }

            // Rotation stem & handle above top edge
            val dx = topMid.x - anchorScreen.x
            val dy = topMid.y - anchorScreen.y
            val len = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
            val stemLen = 22.dp.toPx()
            val rotHandle = Offset(topMid.x + (dx / len) * stemLen, topMid.y + (dy / len) * stemLen)
            drawLine(boxColor, topMid, rotHandle, strokeWidth = 1.4.dp.toPx())
            drawCircle(StudioColors.AccentAmber, radius = 4.5.dp.toPx(), center = rotHandle)

            // Anchor point crosshair
            val cross = 7.dp.toPx()
            val anchorColor = StudioColors.AccentDanger
            drawCircle(anchorColor, radius = 3.8.dp.toPx(), center = anchorScreen, style = Stroke(1.4.dp.toPx()))
            drawLine(
                anchorColor,
                Offset(anchorScreen.x - cross, anchorScreen.y),
                Offset(anchorScreen.x + cross, anchorScreen.y),
                strokeWidth = 1.4.dp.toPx(),
            )
            drawLine(
                anchorColor,
                Offset(anchorScreen.x, anchorScreen.y - cross),
                Offset(anchorScreen.x, anchorScreen.y + cross),
                strokeWidth = 1.4.dp.toPx(),
            )
        }
    }
}
