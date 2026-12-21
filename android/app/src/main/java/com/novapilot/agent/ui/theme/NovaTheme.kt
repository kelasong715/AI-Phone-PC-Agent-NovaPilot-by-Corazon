package com.novapilot.agent.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object NovaColors {
    val BgDeep = Color(0xFF060913)
    val BgMid = Color(0xFF0A1024)
    val Panel = Color(0xFF0D1527)
    val CardTop = Color(0xD9141E35)
    val CardBottom = Color(0xD90B1222)
    val Cyan = Color(0xFF5FE8FF)
    val Violet = Color(0xFF8B7CFF)
    val Pink = Color(0xFFFF7AD9)
    val TextPrimary = Color(0xFFF2F6FF)
    val TextSecondary = Color(0xFFA7B6D6)
    val TextMuted = Color(0xFF6F7FA3)
    val Success = Color(0xFF4CE6A5)
    val Warning = Color(0xFFFFC56B)
    val Danger = Color(0xFFFF6B8A)
    val OnGradient = Color(0xFF071022)
    val InputBg = Color(0x9909101F)
}

object NovaGradients {
    val primary: List<Color> get() = listOf(NovaColors.Cyan, NovaColors.Violet)
    val accent: List<Color> get() = listOf(NovaColors.Cyan, NovaColors.Violet, NovaColors.Pink)
    val primaryBrush: Brush get() = Brush.horizontalGradient(primary)
    val accentBrush: Brush get() = Brush.horizontalGradient(accent)
    val verticalBrush: Brush get() = Brush.verticalGradient(primary)
}

val NovaCardShape = RoundedCornerShape(16.dp)
val NovaFieldShape = RoundedCornerShape(12.dp)

private val NovaColorScheme = darkColorScheme(
    primary = NovaColors.Cyan,
    onPrimary = NovaColors.OnGradient,
    primaryContainer = Color(0xFF16324A),
    onPrimaryContainer = NovaColors.TextPrimary,
    secondary = NovaColors.Violet,
    onSecondary = Color.White,
    tertiary = NovaColors.Pink,
    background = NovaColors.BgDeep,
    onBackground = NovaColors.TextPrimary,
    surface = NovaColors.Panel,
    onSurface = NovaColors.TextPrimary,
    surfaceVariant = Color(0xFF16203A),
    onSurfaceVariant = NovaColors.TextSecondary,
    outline = Color(0x33FFFFFF),
    error = NovaColors.Danger,
    onError = Color.White
)

private val NovaTypography = Typography(
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 23.sp,
        color = NovaColors.TextPrimary
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 14.sp,
        lineHeight = 21.sp,
        color = NovaColors.TextSecondary
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium
    )
)

@Composable
fun NovaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NovaColorScheme,
        typography = NovaTypography,
        content = content
    )
}