package com.geomind.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BrandBlue = Color(0xFF1D4ED8)
val BrandBlueSoft = Color(0xFFDBEAFE)
val BrandGreen = Color(0xFF059669)
val BrandGreenSoft = Color(0xFFD1FAE5)
val BrandAmber = Color(0xFFD97706)
val BrandAmberSoft = Color(0xFFFEF3C7)
val BrandRed = Color(0xFFDC2626)
val BrandRedSoft = Color(0xFFFEE2E2)
val SurfaceBg = Color(0xFFF4F6FA)

private val LightColors = lightColorScheme(
    primary = BrandBlue,
    onPrimary = Color.White,
    primaryContainer = BrandBlueSoft,
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = BrandGreen,
    onSecondary = Color.White,
    secondaryContainer = BrandGreenSoft,
    background = SurfaceBg,
    surface = Color.White,
    onBackground = Color(0xFF0F172A),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF475569)
)

@Composable
fun GeoMindTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColors,
        content = content
    )
}
