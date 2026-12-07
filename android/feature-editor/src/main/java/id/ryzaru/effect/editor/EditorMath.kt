package id.ryzaru.effect.editor

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.sin

data class Point2D(val x: Float, val y: Float)

data class ViewportRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val scale: Float,
)

data class SnapResult(
    val x: Float,
    val y: Float,
    val snappedVerticalCompX: Float?,
    val snappedHorizontalCompY: Float?,
)

object EditorMath {

    const val MIN_PX_PER_SEC: Float = 10f
    const val MAX_PX_PER_SEC: Float = 600f
    const val KEYFRAME_HIT_TOLERANCE_US: Long = 20_000L

    /**
     * Exact same aspect-fit letterbox rect computed by `Gles3Executor::execute(RenderOp_BlitToOutput)`
     * so Compose gizmos align pixel-for-pixel with the GLES3 rendered quad.
     */
    fun computeAspectFitViewport(
        surfaceW: Float,
        surfaceH: Float,
        compW: Float,
        compH: Float,
    ): ViewportRect {
        val sw = max(surfaceW, 1f)
        val sh = max(surfaceH, 1f)
        val cw = max(compW, 1f)
        val ch = max(compH, 1f)

        val surfAspect = sw / sh
        val compAspect = cw / ch

        var vpX = 0f
        var vpY = 0f
        var vpW = sw
        var vpH = sh

        if (surfAspect > compAspect + 1e-3f) {
            vpW = max(1f, sh * compAspect)
            vpX = (sw - vpW) * 0.5f
        } else if (compAspect > surfAspect + 1e-3f) {
            vpH = max(1f, sw / compAspect)
            vpY = (sh - vpH) * 0.5f
        }
        return ViewportRect(
            left = vpX,
            top = vpY,
            width = vpW,
            height = vpH,
            scale = vpW / cw,
        )
    }

    fun compToScreen(cx: Float, cy: Float, vp: ViewportRect): Point2D {
        return Point2D(
            x = vp.left + cx * vp.scale,
            y = vp.top + cy * vp.scale,
        )
    }

    fun screenToComp(sx: Float, sy: Float, vp: ViewportRect): Point2D {
        val safeScale = max(vp.scale, 1e-4f)
        return Point2D(
            x = (sx - vp.left) / safeScale,
            y = (sy - vp.top) / safeScale,
        )
    }

    fun screenToCompDelta(dxPx: Float, dyPx: Float, vp: ViewportRect): Point2D {
        val safeScale = max(vp.scale, 1e-4f)
        return Point2D(dxPx / safeScale, dyPx / safeScale)
    }

    /**
     * Applies `Translate(pos) * RotateZ(rotZDeg) * Scale(scaleX, scaleY) * Translate(-anchor)`
     * matching Rust `TransformComponent::evaluate_local_matrix` in 2D AE pixel space.
     */
    fun transformLayerPointToComp(
        lx: Float,
        ly: Float,
        anchorX: Float,
        anchorY: Float,
        scaleX: Float,
        scaleY: Float,
        rotZDeg: Float,
        posX: Float,
        posY: Float,
    ): Point2D {
        val sx = (lx - anchorX) * scaleX
        val sy = (ly - anchorY) * scaleY
        val rad = rotZDeg * (PI / 180.0)
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val rx = sx * c - sy * s
        val ry = sx * s + sy * c
        return Point2D(rx + posX, ry + posY)
    }

    fun snapPositionToGuides(
        candX: Float,
        candY: Float,
        compW: Float,
        compH: Float,
        thresholdCompUnits: Float,
    ): SnapResult {
        val xTargets = floatArrayOf(compW * 0.5f, 0f, compW)
        val yTargets = floatArrayOf(compH * 0.5f, 0f, compH)

        var outX = candX
        var snapX: Float? = null
        var bestDx = thresholdCompUnits
        for (target in xTargets) {
            val d = abs(candX - target)
            if (d <= bestDx) {
                bestDx = d
                outX = target
                snapX = target
            }
        }

        var outY = candY
        var snapY: Float? = null
        var bestDy = thresholdCompUnits
        for (target in yTargets) {
            val d = abs(candY - target)
            if (d <= bestDy) {
                bestDy = d
                outY = target
                snapY = target
            }
        }

        return SnapResult(
            x = outX,
            y = outY,
            snappedVerticalCompX = snapX,
            snappedHorizontalCompY = snapY,
        )
    }

    fun timeUsToX(timeUs: Long, pxPerSec: Float, scrollPx: Float): Float {
        return (timeUs.toDouble() / 1_000_000.0 * pxPerSec.toDouble()).toFloat() - scrollPx
    }

    fun xToTimeUs(xPx: Float, pxPerSec: Float, scrollPx: Float): Long {
        val safeZoom = pxPerSec.coerceIn(MIN_PX_PER_SEC, MAX_PX_PER_SEC)
        val sec = (xPx + scrollPx).toDouble() / safeZoom.toDouble()
        return (sec * 1_000_000.0).roundToLong().coerceAtLeast(0L)
    }

    fun clampZoomPxPerSec(pxPerSec: Float): Float {
        return pxPerSec.coerceIn(MIN_PX_PER_SEC, MAX_PX_PER_SEC)
    }

    /**
     * Selects crisp major ruler tick spacing in microseconds so labels stay ~70–130px apart.
     */
    fun chooseRulerMajorStepUs(pxPerSec: Float): Long {
        val candidates = longArrayOf(
            100_000L,      // 0.1s
            250_000L,      // 0.25s
            500_000L,      // 0.5s
            1_000_000L,    // 1s
            2_000_000L,    // 2s
            5_000_000L,    // 5s
            10_000_000L,   // 10s
            30_000_000L,   // 30s
        )
        for (stepUs in candidates) {
            val px = (stepUs.toDouble() / 1_000_000.0) * pxPerSec.toDouble()
            if (px >= 72.0) return stepUs
        }
        return 30_000_000L
    }

    fun formatTimecode(timeUs: Long, fps: Int = 30): String {
        val clamped = timeUs.coerceAtLeast(0L)
        val totalMs = clamped / 1_000L
        val mins = totalMs / 60_000L
        val secs = (totalMs % 60_000L) / 1_000L
        val frames = (((clamped % 1_000_000L) * fps.coerceAtLeast(1)) / 1_000_000L)
        return String.format(Locale.US, "%02d:%02d.%02d", mins, secs, frames)
    }

    /**
     * Computes exact even pixel dimensions (H.264/YUV420-safe) for an aspect ratio & short-edge tier.
     */
    fun computeCanvasDimensions(
        aspectW: Int,
        aspectH: Int,
        shortEdgePx: Int,
    ): Pair<Int, Int> {
        val aw = aspectW.coerceAtLeast(1)
        val ah = aspectH.coerceAtLeast(1)
        val base = (shortEdgePx.coerceIn(16, 2160)) and 1.inv()
        return if (aw <= ah) {
            val w = base
            val h = ((base.toDouble() * ah / aw).roundToLong().toInt().coerceIn(16, 4096)) and 1.inv()
            w to h
        } else {
            val h = base
            val w = ((base.toDouble() * aw / ah).roundToLong().toInt().coerceIn(16, 4096)) and 1.inv()
            w to h
        }
    }
}
