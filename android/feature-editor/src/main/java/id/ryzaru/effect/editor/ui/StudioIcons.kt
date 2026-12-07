package id.ryzaru.effect.editor.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Pure geometric Compose ImageVector studio iconography (24x24 viewport, 1.8dp crisp stroke).
 * Enforces ADR-010: zero emojis and zero Unicode pseudo-icon characters anywhere in the app UI.
 */
object StudioIcons {

    private fun stroked(
        name: String,
        strokeWidth: Float = 1.85f,
        block: PathBuilder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = strokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        )
    }.build()

    private fun filled(
        name: String,
        block: PathBuilder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            fill = SolidColor(Color.White),
            pathBuilder = block,
        )
    }.build()

    val ArrowLeft: ImageVector by lazy {
        stroked("ArrowLeft") {
            moveTo(19f, 12f)
            lineTo(5f, 12f)
            moveTo(11f, 6f)
            lineTo(5f, 12f)
            lineTo(11f, 18f)
        }
    }

    val Plus: ImageVector by lazy {
        stroked("Plus") {
            moveTo(12f, 5f)
            lineTo(12f, 19f)
            moveTo(5f, 12f)
            lineTo(19f, 12f)
        }
    }

    val Close: ImageVector by lazy {
        stroked("Close") {
            moveTo(6f, 6f)
            lineTo(18f, 18f)
            moveTo(18f, 6f)
            lineTo(6f, 18f)
        }
    }

    val Check: ImageVector by lazy {
        stroked("Check") {
            moveTo(5f, 12.5f)
            lineTo(9.5f, 17f)
            lineTo(19f, 7.5f)
        }
    }

    val ChevronRight: ImageVector by lazy {
        stroked("ChevronRight") {
            moveTo(9f, 6f)
            lineTo(15f, 12f)
            lineTo(9f, 18f)
        }
    }

    val ChevronUp: ImageVector by lazy {
        stroked("ChevronUp") {
            moveTo(6f, 15f)
            lineTo(12f, 9f)
            lineTo(18f, 15f)
        }
    }

    val ChevronDown: ImageVector by lazy {
        stroked("ChevronDown") {
            moveTo(6f, 9f)
            lineTo(12f, 15f)
            lineTo(18f, 9f)
        }
    }

    val MoreVertical: ImageVector by lazy {
        filled("MoreVertical") {
            // Three crisp vertical dots
            moveTo(12f, 5f); arcTo(1.5f, 1.5f, 0f, true, true, 11.99f, 5f); close()
            moveTo(12f, 10.5f); arcTo(1.5f, 1.5f, 0f, true, true, 11.99f, 10.5f); close()
            moveTo(12f, 16f); arcTo(1.5f, 1.5f, 0f, true, true, 11.99f, 16f); close()
        }
    }

    val Play: ImageVector by lazy {
        filled("Play") {
            moveTo(7f, 5.2f)
            lineTo(19f, 12f)
            lineTo(7f, 18.8f)
            close()
        }
    }

    val Pause: ImageVector by lazy {
        filled("Pause") {
            moveTo(6.5f, 5f); lineTo(10f, 5f); lineTo(10f, 19f); lineTo(6.5f, 19f); close()
            moveTo(14f, 5f); lineTo(17.5f, 5f); lineTo(17.5f, 19f); lineTo(14f, 19f); close()
        }
    }

    val Undo: ImageVector by lazy {
        stroked("Undo") {
            moveTo(9f, 7f)
            lineTo(4f, 11.5f)
            lineTo(9f, 16f)
            moveTo(4.5f, 11.5f)
            lineTo(15f, 11.5f)
            curveTo(18f, 11.5f, 20f, 13.5f, 20f, 16f)
            curveTo(20f, 17.5f, 19.2f, 18.7f, 18f, 19.3f)
        }
    }

    val Redo: ImageVector by lazy {
        stroked("Redo") {
            moveTo(15f, 7f)
            lineTo(20f, 11.5f)
            lineTo(15f, 16f)
            moveTo(19.5f, 11.5f)
            lineTo(9f, 11.5f)
            curveTo(6f, 11.5f, 4f, 13.5f, 4f, 16f)
            curveTo(4f, 17.5f, 4.8f, 18.7f, 6f, 19.3f)
        }
    }

    val Export: ImageVector by lazy {
        stroked("Export") {
            moveTo(12f, 15f)
            lineTo(12f, 4f)
            moveTo(8f, 8f)
            lineTo(12f, 4f)
            lineTo(16f, 8f)
            moveTo(5f, 15f)
            lineTo(5f, 19f)
            lineTo(19f, 19f)
            lineTo(19f, 15f)
        }
    }

    val FolderOpen: ImageVector by lazy {
        stroked("FolderOpen") {
            moveTo(3f, 7f)
            lineTo(3f, 18f)
            lineTo(21f, 18f)
            lineTo(21f, 9f)
            lineTo(11.5f, 9f)
            lineTo(9.5f, 7f)
            close()
        }
    }

    val ProjectsGrid: ImageVector by lazy {
        stroked("ProjectsGrid") {
            moveTo(4f, 4f); lineTo(10.5f, 4f); lineTo(10.5f, 10.5f); lineTo(4f, 10.5f); close()
            moveTo(13.5f, 4f); lineTo(20f, 4f); lineTo(20f, 10.5f); lineTo(13.5f, 10.5f); close()
            moveTo(4f, 13.5f); lineTo(10.5f, 13.5f); lineTo(10.5f, 20f); lineTo(4f, 20f); close()
            moveTo(13.5f, 13.5f); lineTo(20f, 13.5f); lineTo(20f, 20f); lineTo(13.5f, 20f); close()
        }
    }

    val Sliders: ImageVector by lazy {
        stroked("Sliders") {
            moveTo(4f, 6f); lineTo(20f, 6f)
            moveTo(4f, 12f); lineTo(20f, 12f)
            moveTo(4f, 18f); lineTo(20f, 18f)
            moveTo(9f, 4f); lineTo(9f, 8f)
            moveTo(15f, 10f); lineTo(15f, 14f)
            moveTo(11f, 16f); lineTo(11f, 20f)
        }
    }

    val Settings: ImageVector by lazy {
        stroked("Settings") {
            // Hexagonal precision nut + inner bore
            moveTo(12f, 3f)
            lineTo(19.5f, 7.25f)
            lineTo(19.5f, 16.75f)
            lineTo(12f, 21f)
            lineTo(4.5f, 16.75f)
            lineTo(4.5f, 7.25f)
            close()
            moveTo(12f, 9f)
            arcTo(3f, 3f, 0f, true, true, 11.99f, 9f)
            close()
        }
    }

    val Magnet: ImageVector by lazy {
        stroked("Magnet") {
            moveTo(6f, 5f)
            lineTo(6f, 13f)
            curveTo(6f, 16.5f, 8.7f, 19f, 12f, 19f)
            curveTo(15.3f, 19f, 18f, 16.5f, 18f, 13f)
            lineTo(18f, 5f)
            moveTo(4.5f, 9f); lineTo(7.5f, 9f)
            moveTo(16.5f, 9f); lineTo(19.5f, 9f)
        }
    }

    val Video: ImageVector by lazy {
        stroked("Video") {
            moveTo(3.5f, 6.5f)
            lineTo(15f, 6.5f)
            lineTo(15f, 17.5f)
            lineTo(3.5f, 17.5f)
            close()
            moveTo(15f, 10f)
            lineTo(20.5f, 7.2f)
            lineTo(20.5f, 16.8f)
            lineTo(15f, 14f)
        }
    }

    val Image: ImageVector by lazy {
        stroked("Image") {
            moveTo(4f, 5f); lineTo(20f, 5f); lineTo(20f, 19f); lineTo(4f, 19f); close()
            moveTo(4f, 15.5f); lineTo(9f, 11f); lineTo(13.5f, 15f); lineTo(16.5f, 12.5f); lineTo(20f, 15.5f)
            moveTo(9.2f, 8.5f); arcTo(1.2f, 1.2f, 0f, true, true, 9.19f, 8.5f)
        }
    }

    val Audio: ImageVector by lazy {
        stroked("Audio") {
            moveTo(4f, 10f); lineTo(4f, 14f)
            moveTo(8f, 6.5f); lineTo(8f, 17.5f)
            moveTo(12f, 4f); lineTo(12f, 20f)
            moveTo(16f, 7.5f); lineTo(16f, 16.5f)
            moveTo(20f, 10f); lineTo(20f, 14f)
        }
    }

    val TextType: ImageVector by lazy {
        stroked("TextType") {
            moveTo(5f, 6f); lineTo(19f, 6f)
            moveTo(12f, 6f); lineTo(12f, 19f)
            moveTo(9f, 19f); lineTo(15f, 19f)
        }
    }

    val Layers: ImageVector by lazy {
        stroked("Layers") {
            moveTo(12f, 4f); lineTo(20.5f, 8.5f); lineTo(12f, 13f); lineTo(3.5f, 8.5f); close()
            moveTo(3.5f, 12.5f); lineTo(12f, 17f); lineTo(20.5f, 12.5f)
            moveTo(3.5f, 16.5f); lineTo(12f, 21f); lineTo(20.5f, 16.5f)
        }
    }

    val AdjustContrast: ImageVector by lazy {
        stroked("AdjustContrast") {
            moveTo(12f, 4f)
            arcTo(8f, 8f, 0f, true, true, 11.99f, 4f)
            close()
            moveTo(12f, 4f); lineTo(12f, 20f)
            moveTo(12f, 8f); lineTo(16.5f, 8f)
            moveTo(12f, 12f); lineTo(19f, 12f)
            moveTo(12f, 16f); lineTo(16.5f, 16f)
        }
    }

    val ApertureFx: ImageVector by lazy {
        stroked("ApertureFx") {
            moveTo(12f, 3.5f)
            arcTo(8.5f, 8.5f, 0f, true, true, 11.99f, 3.5f)
            close()
            moveTo(12f, 3.5f); lineTo(15.5f, 10.5f)
            moveTo(19.5f, 8f); lineTo(13f, 13f)
            moveTo(19.5f, 16f); lineTo(11f, 13.5f)
            moveTo(12f, 20.5f); lineTo(8.5f, 13.5f)
            moveTo(4.5f, 16f); lineTo(11f, 11f)
            moveTo(4.5f, 8f); lineTo(13f, 10.5f)
        }
    }

    val Scissors: ImageVector by lazy {
        stroked("Scissors") {
            moveTo(6.5f, 6.5f); arcTo(2.2f, 2.2f, 0f, true, true, 6.49f, 6.5f); close()
            moveTo(6.5f, 15.3f); arcTo(2.2f, 2.2f, 0f, true, true, 6.49f, 15.3f); close()
            moveTo(8.5f, 8.5f); lineTo(19.5f, 16.5f)
            moveTo(8.5f, 15.5f); lineTo(19.5f, 7.5f)
        }
    }

    val Duplicate: ImageVector by lazy {
        stroked("Duplicate") {
            moveTo(9f, 9f); lineTo(19.5f, 9f); lineTo(19.5f, 19.5f); lineTo(9f, 19.5f); close()
            moveTo(15f, 9f); lineTo(15f, 4.5f); lineTo(4.5f, 4.5f); lineTo(4.5f, 15f); lineTo(9f, 15f)
        }
    }

    val Trash: ImageVector by lazy {
        stroked("Trash") {
            moveTo(4.5f, 6.5f); lineTo(19.5f, 6.5f)
            moveTo(9f, 6.5f); lineTo(9f, 4.2f); lineTo(15f, 4.2f); lineTo(15f, 6.5f)
            moveTo(6.5f, 6.5f); lineTo(7.5f, 19.5f); lineTo(16.5f, 19.5f); lineTo(17.5f, 6.5f)
            moveTo(10f, 10.5f); lineTo(10f, 16f)
            moveTo(14f, 10.5f); lineTo(14f, 16f)
        }
    }

    val TransformMove: ImageVector by lazy {
        stroked("TransformMove") {
            moveTo(12f, 3.5f); lineTo(12f, 20.5f)
            moveTo(3.5f, 12f); lineTo(20.5f, 12f)
            moveTo(9.5f, 6f); lineTo(12f, 3.5f); lineTo(14.5f, 6f)
            moveTo(9.5f, 18f); lineTo(12f, 20.5f); lineTo(14.5f, 18f)
            moveTo(6f, 9.5f); lineTo(3.5f, 12f); lineTo(6f, 14.5f)
            moveTo(18f, 9.5f); lineTo(20.5f, 12f); lineTo(18f, 14.5f)
        }
    }

    val SpeedGauge: ImageVector by lazy {
        stroked("SpeedGauge") {
            moveTo(4f, 17f)
            curveTo(4f, 10.5f, 7.6f, 6f, 12f, 6f)
            curveTo(16.4f, 6f, 20f, 10.5f, 20f, 17f)
            moveTo(12f, 16.5f); lineTo(16.2f, 10.8f)
            moveTo(12f, 16.5f); arcTo(1.2f, 1.2f, 0f, true, true, 11.99f, 16.5f)
        }
    }

    val OpacityDrop: ImageVector by lazy {
        stroked("OpacityDrop") {
            moveTo(12f, 3.5f)
            lineTo(17.8f, 12.2f)
            curveTo(19.2f, 14.5f, 18.3f, 19.5f, 12f, 19.5f)
            curveTo(5.7f, 19.5f, 4.8f, 14.5f, 6.2f, 12.2f)
            close()
        }
    }

    val Eye: ImageVector by lazy {
        stroked("Eye") {
            moveTo(2.5f, 12f)
            curveTo(5f, 7.2f, 8.5f, 5.5f, 12f, 5.5f)
            curveTo(15.5f, 5.5f, 19f, 7.2f, 21.5f, 12f)
            curveTo(19f, 16.8f, 15.5f, 18.5f, 12f, 18.5f)
            curveTo(8.5f, 18.5f, 5f, 16.8f, 2.5f, 12f)
            close()
            moveTo(12f, 9.5f); arcTo(2.5f, 2.5f, 0f, true, true, 11.99f, 9.5f); close()
        }
    }

    val EyeOff: ImageVector by lazy {
        stroked("EyeOff") {
            moveTo(3f, 3f); lineTo(21f, 21f)
            moveTo(9.9f, 5.8f)
            curveTo(10.6f, 5.6f, 11.3f, 5.5f, 12f, 5.5f)
            curveTo(15.5f, 5.5f, 19f, 7.2f, 21.5f, 12f)
            curveTo(20.6f, 13.7f, 19.5f, 15.1f, 18.2f, 16.1f)
            moveTo(6.2f, 7.7f)
            curveTo(4.7f, 8.8f, 3.4f, 10.2f, 2.5f, 12f)
            curveTo(5f, 16.8f, 8.5f, 18.5f, 12f, 18.5f)
            curveTo(13.4f, 18.5f, 14.8f, 18.2f, 16.1f, 17.6f)
        }
    }

    val Cpu: ImageVector by lazy {
        stroked("Cpu") {
            moveTo(7f, 7f); lineTo(17f, 7f); lineTo(17f, 17f); lineTo(7f, 17f); close()
            moveTo(10f, 10f); lineTo(14f, 10f); lineTo(14f, 14f); lineTo(10f, 14f); close()
            moveTo(9.5f, 3.5f); lineTo(9.5f, 7f)
            moveTo(14.5f, 3.5f); lineTo(14.5f, 7f)
            moveTo(9.5f, 17f); lineTo(9.5f, 20.5f)
            moveTo(14.5f, 17f); lineTo(14.5f, 20.5f)
            moveTo(3.5f, 9.5f); lineTo(7f, 9.5f)
            moveTo(3.5f, 14.5f); lineTo(7f, 14.5f)
            moveTo(17f, 9.5f); lineTo(20.5f, 9.5f)
            moveTo(17f, 14.5f); lineTo(20.5f, 14.5f)
        }
    }

    val Plug: ImageVector by lazy {
        stroked("Plug") {
            moveTo(9f, 4f); lineTo(9f, 9f)
            moveTo(15f, 4f); lineTo(15f, 9f)
            moveTo(6.5f, 9f); lineTo(17.5f, 9f)
            lineTo(17.5f, 12.5f)
            curveTo(17.5f, 15.5f, 15f, 17.5f, 12f, 17.5f)
            curveTo(9f, 17.5f, 6.5f, 15.5f, 6.5f, 12.5f)
            close()
            moveTo(12f, 17.5f); lineTo(12f, 21f)
        }
    }

    val KeyframeFilled: ImageVector by lazy {
        filled("KeyframeFilled") {
            moveTo(12f, 4f)
            lineTo(20f, 12f)
            lineTo(12f, 20f)
            lineTo(4f, 12f)
            close()
        }
    }

    val KeyframeOutline: ImageVector by lazy {
        stroked("KeyframeOutline", strokeWidth = 2f) {
            moveTo(12f, 4.5f)
            lineTo(19.5f, 12f)
            lineTo(12f, 19.5f)
            lineTo(4.5f, 12f)
            close()
        }
    }

    val Reverse: ImageVector by lazy {
        stroked("Reverse") {
            moveTo(19f, 8.5f); lineTo(5f, 8.5f)
            moveTo(9f, 4.5f); lineTo(5f, 8.5f); lineTo(9f, 12.5f)
            moveTo(5f, 15.5f); lineTo(19f, 15.5f)
            moveTo(15f, 11.5f); lineTo(19f, 15.5f); lineTo(15f, 19.5f)
        }
    }
}
