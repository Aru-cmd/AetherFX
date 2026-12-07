package id.ryzaru.effect.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorMathTest {

    @Test
    fun aspectFitViewport_letterboxesWideSurfaceForPortraitComp() {
        val vp = EditorMath.computeAspectFitViewport(
            surfaceW = 1080f,
            surfaceH = 960f,
            compW = 1080f,
            compH = 1920f,
        )
        assertEquals(540f, vp.width, 0.5f)
        assertEquals(960f, vp.height, 0.5f)
        assertEquals(270f, vp.left, 0.5f)
        assertEquals(0f, vp.top, 0.5f)
        assertEquals(0.5f, vp.scale, 1e-4f)

        val screenCenter = EditorMath.compToScreen(540f, 960f, vp)
        assertEquals(540f, screenCenter.x, 0.5f)
        assertEquals(480f, screenCenter.y, 0.5f)

        val backToComp = EditorMath.screenToComp(screenCenter.x, screenCenter.y, vp)
        assertEquals(540f, backToComp.x, 0.5f)
        assertEquals(960f, backToComp.y, 0.5f)
    }

    @Test
    fun aspectFitViewport_pillarboxesTallSurfaceForLandscapeComp() {
        val vp = EditorMath.computeAspectFitViewport(
            surfaceW = 1080f,
            surfaceH = 1200f,
            compW = 1920f,
            compH = 1080f,
        )
        assertEquals(1080f, vp.width, 0.5f)
        assertEquals(607.5f, vp.height, 0.5f)
        assertEquals(0f, vp.left, 0.5f)
        assertEquals(296.25f, vp.top, 0.5f)
    }

    @Test
    fun transformLayerPointToComp_matchesRustAnchorScaleRotationOrder() {
        // Point (20, 0) with anchor (10, 0), scale 2x, rotZ +90, pos (100, 50) -> (100, 70)
        val pt = EditorMath.transformLayerPointToComp(
            lx = 20f,
            ly = 0f,
            anchorX = 10f,
            anchorY = 0f,
            scaleX = 2f,
            scaleY = 2f,
            rotZDeg = 90f,
            posX = 100f,
            posY = 50f,
        )
        assertEquals(100f, pt.x, 1e-3f)
        assertEquals(70f, pt.y, 1e-3f)
    }

    @Test
    fun snapPositionToGuides_snapsNearCenterAndEdgesWithinThreshold() {
        val centerSnap = EditorMath.snapPositionToGuides(
            candX = 548f,
            candY = 953f,
            compW = 1080f,
            compH = 1920f,
            thresholdCompUnits = 12f,
        )
        assertEquals(540f, centerSnap.x, 1e-4f)
        assertEquals(960f, centerSnap.y, 1e-4f)
        assertEquals(540f, centerSnap.snappedVerticalCompX!!, 1e-4f)
        assertEquals(960f, centerSnap.snappedHorizontalCompY!!, 1e-4f)

        val noSnap = EditorMath.snapPositionToGuides(
            candX = 300f,
            candY = 400f,
            compW = 1080f,
            compH = 1920f,
            thresholdCompUnits = 12f,
        )
        assertNull(noSnap.snappedVerticalCompX)
        assertNull(noSnap.snappedHorizontalCompY)
        assertEquals(300f, noSnap.x, 1e-4f)
        assertEquals(400f, noSnap.y, 1e-4f)
    }

    @Test
    fun timelineTimeAndXRoundtripAndZoomClamping() {
        val zoom = EditorMath.clampZoomPxPerSec(900f)
        assertEquals(EditorMath.MAX_PX_PER_SEC, zoom, 1e-4f)
        assertEquals(EditorMath.MIN_PX_PER_SEC, EditorMath.clampZoomPxPerSec(2f), 1e-4f)

        val x = EditorMath.timeUsToX(2_500_000L, pxPerSec = 120f, scrollPx = 40f)
        assertEquals(260f, x, 0.1f)
        val back = EditorMath.xToTimeUs(x, pxPerSec = 120f, scrollPx = 40f)
        assertEquals(2_500_000L, back)
    }

    @Test
    fun rulerMajorStepScalesAcrossZoomRange() {
        val zoomedOut = EditorMath.chooseRulerMajorStepUs(12f)
        val midZoom = EditorMath.chooseRulerMajorStepUs(90f)
        val zoomedIn = EditorMath.chooseRulerMajorStepUs(500f)
        assertTrue(zoomedOut >= 5_000_000L)
        assertEquals(1_000_000L, midZoom)
        assertTrue(zoomedIn <= 250_000L)
    }

    @Test
    fun formatTimecodeProducesZeroPaddedMinSecFrames() {
        assertEquals("00:00.00", EditorMath.formatTimecode(0L, 30))
        assertEquals("00:02.15", EditorMath.formatTimecode(2_500_000L, 30))
        assertEquals("01:05.00", EditorMath.formatTimecode(65_000_000L, 30))
        assertNotNull(EditorMath.formatTimecode(-100L, 30))
    }

    @Test
    fun computeCanvasDimensionsProducesEvenDimensionsAcrossAspectPresets() {
        assertEquals(1080 to 1920, EditorMath.computeCanvasDimensions(9, 16, 1080))
        assertEquals(1920 to 1080, EditorMath.computeCanvasDimensions(16, 9, 1080))
        assertEquals(1080 to 1080, EditorMath.computeCanvasDimensions(1, 1, 1080))
        assertEquals(1080 to 1350, EditorMath.computeCanvasDimensions(4, 5, 1080))
        assertEquals(2520 to 1080, EditorMath.computeCanvasDimensions(21, 9, 1080))
        assertEquals(720 to 1280, EditorMath.computeCanvasDimensions(9, 16, 720))
        assertEquals(2160 to 3840, EditorMath.computeCanvasDimensions(9, 16, 2160))

        for (ratio in listOf(9 to 16, 16 to 9, 1 to 1, 4 to 5, 21 to 9)) {
            val (w, h) = EditorMath.computeCanvasDimensions(ratio.first, ratio.second, 1080)
            assertEquals(0, w % 2)
            assertEquals(0, h % 2)
        }
    }
}
