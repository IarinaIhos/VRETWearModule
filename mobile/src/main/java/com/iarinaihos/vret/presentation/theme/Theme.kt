package com.iarinaihos.vret.presentation.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Navy ground, light blue for structure and orange for anything that needs to pull the eye.
 *
 * Fixed rather than following the system light/dark setting: the same screen is read across
 * different phones in the same room, and a clinician learning that orange means "attend to this"
 * should not have that meaning shift with a device setting.
 */

val NavyDeep = Color(0xFF071A33)
val Navy = Color(0xFF0E2A4F)
val NavyElevated = Color(0xFF163C6B)
val NavyLine = Color(0xFF27568C)

val LightBlue = Color(0xFF6EC1EA)
val LightBlueSoft = Color(0xFFAEDCF3)

val Orange = Color(0xFFFF8A34)
val OrangeDeep = Color(0xFF9A4A11)

val AlertRed = Color(0xFFFF6B6B)
val AlertRedDeep = Color(0xFF6E1F26)

private val VretColorScheme = darkColorScheme(
    primary = LightBlue,
    // Navy on light blue, not white: white on this blue is unreadable at button label size.
    onPrimary = NavyDeep,
    primaryContainer = NavyElevated,
    onPrimaryContainer = Color.White,

    secondary = LightBlueSoft,
    onSecondary = NavyDeep,
    secondaryContainer = Navy,
    onSecondaryContainer = Color.White,

    tertiary = Orange,
    onTertiary = NavyDeep,
    tertiaryContainer = OrangeDeep,
    onTertiaryContainer = Color.White,

    background = NavyDeep,
    onBackground = Color.White,
    surface = Navy,
    onSurface = Color.White,
    surfaceVariant = NavyElevated,
    onSurfaceVariant = LightBlueSoft,

    error = AlertRed,
    onError = Color.White,
    errorContainer = AlertRedDeep,
    onErrorContainer = Color.White,

    outline = NavyLine,
    outlineVariant = NavyElevated
)

private val VretShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

/** Fully rounded, applied explicitly so every button matches regardless of Material defaults. */
val PillShape = RoundedCornerShape(percent = 50)

val CardShape = RoundedCornerShape(20.dp)

@Composable
fun VretTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = VretColorScheme,
        shapes = VretShapes,
        content = content
    )
}
