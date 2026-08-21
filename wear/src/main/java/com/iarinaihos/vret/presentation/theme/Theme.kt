package com.iarinaihos.vret.presentation.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material.Colors
import androidx.wear.compose.material.MaterialTheme

val NavyDeep = Color(0xFF071A33)
val Navy = Color(0xFF0E2A4F)

val LightBlue = Color(0xFF6EC1EA)
val LightBlueSoft = Color(0xFFAEDCF3)
val ActiveField = Color(0xFF2A76A0)

val Orange = Color(0xFFFF8A34)
val OrangeDeep = Color(0xFF9A4A11)

val AlertRed = Color(0xFFFF6B6B)

private val VretWearColors = Colors(
    primary = LightBlue,
    primaryVariant = LightBlueSoft,
    secondary = Orange,
    secondaryVariant = OrangeDeep,
    background = NavyDeep,
    surface = Navy,
    error = AlertRed,
    onPrimary = NavyDeep,
    onSecondary = NavyDeep,
    onBackground = Color.White,
    onSurface = Color.White,
    onSurfaceVariant = LightBlueSoft,
    onError = Color.White
)

@Composable
fun VretWearTheme(content: @Composable () -> Unit) {
    MaterialTheme(colors = VretWearColors, content = content)
}
