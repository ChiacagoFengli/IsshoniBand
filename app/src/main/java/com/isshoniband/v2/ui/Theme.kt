package com.isshoniband.v2.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val LocalPaletteSelection = staticCompositionLocalOf { PaletteSelection.restore() }
internal val LocalPalette = staticCompositionLocalOf { DefaultPalette }
internal val Ink = Color(0xFF14171E)

internal fun contrast(a: Color, b: Color): Float {
    val x = a.luminance()
    val y = b.luminance()
    return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f)
}

/** 改前景、描边和衬底，不改变色卡本身。 */
internal fun inkFor(fill: Color) =
    if (contrast(fill, Color.Black) >= contrast(fill, Color.White)) Color.Black else Color.White

internal fun ColorScheme.legible(color: Color, base: Color = surface) =
    if (contrast(color, base) >= 4.5f) color else onSurface

internal fun ColorScheme.needsEdge(fill: Color, base: Color = surface) =
    contrast(fill, base) < 3f

@Composable
internal fun Modifier.colorEdge(fill: Color, shape: Shape): Modifier {
    val colors = MaterialTheme.colorScheme
    return if (colors.needsEdge(fill)) border(1.dp, colors.outline, shape) else this
}

@Composable
internal fun buttonEdge(secondary: Boolean = false): BorderStroke? {
    val colors = MaterialTheme.colorScheme
    val fill = if (secondary) colors.secondary else colors.primary
    return if (colors.needsEdge(fill)) BorderStroke(1.dp, colors.outline) else null
}

@Composable
internal fun textActionColors() = MaterialTheme.colorScheme.run {
    ButtonDefaults.textButtonColors(contentColor = legible(primary))
}

@Composable
internal fun fieldColors() = MaterialTheme.colorScheme.run {
    val text = legible(primary)
    OutlinedTextFieldDefaults.colors(focusedLabelColor = text, cursorColor = text, focusedBorderColor = text)
}

internal fun schemeOf(palette: Palette, dark: Boolean): ColorScheme {
    val primary = palette.swatch
    val accent = palette.companion
    val background = if (dark) Color(0xFF101216) else Color(0xFFF3F4F6)
    val surface = if (dark) Color(0xFF1C1F26) else Color.White
    val raised = if (dark) Color(0xFF262A33) else Color(0xFFEBEDF1)
    val text = if (dark) Color(0xFFF3F5F8) else Ink
    val muted = if (dark) Color(0xFFB2B8C4) else Color(0xFF606774)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val primaryInk = inkFor(primary)
    val secondaryInk = inkFor(accent)
    return base.copy(
        primary = primary,
        onPrimary = primaryInk,
        primaryContainer = primary,
        onPrimaryContainer = primaryInk,
        inversePrimary = primary,
        secondary = accent,
        onSecondary = secondaryInk,
        secondaryContainer = accent,
        onSecondaryContainer = secondaryInk,
        tertiary = accent,
        onTertiary = secondaryInk,
        tertiaryContainer = accent,
        onTertiaryContainer = secondaryInk,
        background = background,
        onBackground = text,
        surface = surface,
        onSurface = text,
        surfaceVariant = raised,
        onSurfaceVariant = muted,
        surfaceTint = Color.Transparent,
        surfaceContainerLowest = background,
        surfaceContainerLow = surface,
        surfaceContainer = surface,
        surfaceContainerHigh = surface,
        surfaceContainerHighest = raised,
        surfaceDim = background,
        surfaceBright = if (dark) raised else surface,
        outline = if (dark) Color(0xFF888F9D) else Color(0xFF777F8B),
        outlineVariant = if (dark) Color(0xFF343842) else Color(0xFFE0E3E9),
        error = if (dark) Color(0xFFFFA49F) else Color(0xFFB92E3F)
    )
}

private fun type(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(
        fontSize = size.sp,
        lineHeight = line.sp,
        fontWeight = weight,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum"
    )

private val bandTypography = Typography(
    displaySmall = type(38, 44, FontWeight.Bold),
    headlineMedium = type(30, 38, FontWeight.Bold),
    headlineSmall = type(25, 32, FontWeight.Bold),
    titleLarge = type(21, 28, FontWeight.Bold),
    titleMedium = type(17, 24, FontWeight.SemiBold),
    titleSmall = type(15, 21, FontWeight.SemiBold),
    bodyLarge = type(16, 24),
    bodyMedium = type(15, 22),
    bodySmall = type(13, 19),
    labelLarge = type(15, 21, FontWeight.SemiBold),
    labelMedium = type(13, 18, FontWeight.Medium),
    labelSmall = type(12, 17, FontWeight.Normal)
)

private val bandShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(RoomDeckCornerRadius)
)

@Composable
internal fun IsshoniTheme(
    selection: PaletteSelection,
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val palette = selection.current
    CompositionLocalProvider(LocalPaletteSelection provides selection, LocalPalette provides palette) {
        MaterialTheme(
            colorScheme = schemeOf(palette, darkTheme),
            typography = bandTypography,
            shapes = bandShapes,
            content = content
        )
    }
}
