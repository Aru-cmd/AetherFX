package id.ryzaru.effect.editor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Neutral dark-graphite NLE Studio palette (ADR-010).
 * Overrides Material3 default purple/lavender tokens completely for a precision desktop-grade look.
 */
object StudioColors {
    val BgVoid = Color(0xFF090A0D)
    val BgCanvas = Color(0xFF0E1014)
    val BgPanel = Color(0xFF14171D)
    val BgElevated = Color(0xFF1B1F27)
    val BgHover = Color(0xFF232833)

    val BorderSubtle = Color(0xFF242933)
    val BorderStrong = Color(0xFF343C4B)

    val TextPrimary = Color(0xFFF1F3F5)
    val TextSecondary = Color(0xFF9AA1AE)
    val TextMuted = Color(0xFF636B78)

    val AccentBlue = Color(0xFF3B82F6)
    val AccentBlueSubtle = Color(0xFF172554)
    val AccentAmber = Color(0xFFF59E0B)
    val AccentCyan = Color(0xFF06B6D4)
    val AccentDanger = Color(0xFFEF4444)
    val AccentDangerSubtle = Color(0xFF3F1518)
    val AccentSuccess = Color(0xFF10B981)
    val AccentSuccessSubtle = Color(0xFF0D2F24)

    // Restrained matte timeline clip surfaces
    val ClipVideo = Color(0xFF293855)
    val ClipVideoBar = Color(0xFF3B82F6)
    val ClipImage = Color(0xFF1C3B3E)
    val ClipImageBar = Color(0xFF14B8A6)
    val ClipAudio = Color(0xFF17382D)
    val ClipAudioBar = Color(0xFF10B981)
    val ClipText = Color(0xFF42311A)
    val ClipTextBar = Color(0xFFF59E0B)
    val ClipAdjust = Color(0xFF342A4A)
    val ClipAdjustBar = Color(0xFF8B5CF6)
    val ClipSolid = Color(0xFF2B313F)
    val ClipSolidBar = Color(0xFF94A3B8)
}

private val StudioDarkColorScheme = darkColorScheme(
    primary = StudioColors.AccentBlue,
    onPrimary = Color.White,
    primaryContainer = StudioColors.AccentBlueSubtle,
    onPrimaryContainer = StudioColors.TextPrimary,
    secondary = StudioColors.TextSecondary,
    onSecondary = StudioColors.BgCanvas,
    secondaryContainer = StudioColors.BgElevated,
    onSecondaryContainer = StudioColors.TextPrimary,
    tertiary = StudioColors.AccentAmber,
    onTertiary = StudioColors.BgVoid,
    background = StudioColors.BgCanvas,
    onBackground = StudioColors.TextPrimary,
    surface = StudioColors.BgPanel,
    onSurface = StudioColors.TextPrimary,
    surfaceVariant = StudioColors.BgElevated,
    onSurfaceVariant = StudioColors.TextSecondary,
    outline = StudioColors.BorderStrong,
    outlineVariant = StudioColors.BorderSubtle,
    error = StudioColors.AccentDanger,
    onError = Color.White,
)

@Composable
fun AetherStudioTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = StudioDarkColorScheme,
        content = content,
    )
}

@Composable
fun StudioIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    active: Boolean = false,
    tint: Color = StudioColors.TextPrimary,
    size: Dp = 32.dp,
    iconSize: Dp = 18.dp,
) {
    val bg = when {
        active -> StudioColors.AccentBlueSubtle
        else -> Color.Transparent
    }
    val border = when {
        active -> StudioColors.AccentBlue
        else -> Color.Transparent
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(6.dp))
            .alpha(if (enabled) 1f else 0.35f)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) StudioColors.AccentBlue else tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
fun StudioButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    primary: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val bg = when {
        primary -> StudioColors.AccentBlue
        danger -> StudioColors.AccentDangerSubtle
        else -> StudioColors.BgElevated
    }
    val border = when {
        primary -> StudioColors.AccentBlue
        danger -> StudioColors.AccentDanger.copy(alpha = 0.6f)
        else -> StudioColors.BorderStrong
    }
    val fg = when {
        primary -> Color.White
        danger -> Color(0xFFFCA5A5)
        else -> StudioColors.TextPrimary
    }

    Row(
        modifier = modifier
            .height(if (compact) 30.dp else 36.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(6.dp))
            .alpha(if (enabled) 1f else 0.4f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (compact) 10.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(if (compact) 14.dp else 16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = text,
            color = fg,
            fontSize = if (compact) 11.sp else 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun StudioDockButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val tint = when {
        !enabled -> StudioColors.TextMuted
        danger -> StudioColors.AccentDanger
        active -> StudioColors.AccentBlue
        else -> StudioColors.TextPrimary
    }
    val labelColor = when {
        !enabled -> StudioColors.TextMuted
        danger -> Color(0xFFFCA5A5)
        active -> StudioColors.AccentBlue
        else -> StudioColors.TextSecondary
    }
    Column(
        modifier = modifier
            .widthIn(min = 56.dp)
            .height(50.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) StudioColors.AccentBlueSubtle.copy(alpha = 0.65f) else Color.Transparent)
            .alpha(if (enabled) 1f else 0.4f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(19.dp),
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            color = labelColor,
            fontSize = 10.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
fun StudioBadge(
    text: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    monospace: Boolean = true,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(if (active) StudioColors.AccentBlueSubtle else StudioColors.BgElevated)
            .border(
                width = 1.dp,
                color = if (active) StudioColors.AccentBlue else StudioColors.BorderSubtle,
                shape = RoundedCornerShape(4.dp),
            )
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            color = if (active) StudioColors.TextPrimary else StudioColors.TextSecondary,
            fontSize = 10.sp,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
fun StudioChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(5.dp))
            .background(if (selected) StudioColors.AccentBlueSubtle else StudioColors.BgElevated)
            .border(
                width = 1.dp,
                color = if (selected) StudioColors.AccentBlue else StudioColors.BorderSubtle,
                shape = RoundedCornerShape(5.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else StudioColors.TextSecondary,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}
