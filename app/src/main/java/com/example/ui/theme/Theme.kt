package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.example.model.ThemeMode

private val MonochromeDarkColorScheme = darkColorScheme(
    primary = AlabasterPrimary,
    onPrimary = ObsidianOnPrimary,
    primaryContainer = ObsidianSurfaceHigh,
    onPrimaryContainer = AlabasterPrimary,
    secondary = HiResGold,
    onSecondary = ObsidianOnPrimary,
    secondaryContainer = ObsidianSurfaceHigh,
    onSecondaryContainer = HiResGold,
    tertiary = LosslessEmerald,
    onTertiary = ObsidianOnPrimary,
    background = ObsidianBackground,
    onBackground = AlabasterPrimary,
    surface = ObsidianSurface,
    onSurface = AlabasterPrimary,
    surfaceVariant = ObsidianSurfaceContainer,
    onSurfaceVariant = SilverSecondary,
    surfaceContainerLowest = ObsidianBackground,
    surfaceContainerLow = ObsidianSurface,
    surfaceContainer = ObsidianSurfaceContainer,
    surfaceContainerHigh = ObsidianSurfaceHigh,
    outline = ObsidianOutline,
    outlineVariant = ObsidianOutlineVariant,
    error = SignalCrimson,
    onError = ObsidianOnPrimary
)

private val MonochromeLightColorScheme = lightColorScheme(
    primary = InkPrimary,
    onPrimary = PaperOnPrimary,
    primaryContainer = PaperSurfaceHigh,
    onPrimaryContainer = InkPrimary,
    secondary = HiResGoldDark,
    onSecondary = PaperOnPrimary,
    secondaryContainer = PaperSurfaceHigh,
    onSecondaryContainer = HiResGoldDark,
    tertiary = LosslessEmeraldDark,
    onTertiary = PaperOnPrimary,
    background = PaperBackground,
    onBackground = InkPrimary,
    surface = PaperSurface,
    onSurface = InkPrimary,
    surfaceVariant = PaperSurfaceContainer,
    onSurfaceVariant = SlateSecondary,
    surfaceContainerLowest = PaperSurface,
    surfaceContainerLow = PaperBackground,
    surfaceContainer = PaperSurfaceContainer,
    surfaceContainerHigh = PaperSurfaceHigh,
    outline = PaperOutline,
    outlineVariant = PaperOutlineVariant,
    error = SignalCrimson,
    onError = PaperSurface
)

private val MonochromeShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(26.dp)
)

@Composable
fun MonochromeTheme(
    themeMode: ThemeMode = ThemeMode.MONOCHROME_DARK,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        ThemeMode.MONOCHROME_DARK -> true
        ThemeMode.PAPER_LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    MaterialTheme(
        colorScheme = if (useDark) MonochromeDarkColorScheme else MonochromeLightColorScheme,
        typography = MonochromeTypography,
        shapes = MonochromeShapes,
        content = content
    )
}
