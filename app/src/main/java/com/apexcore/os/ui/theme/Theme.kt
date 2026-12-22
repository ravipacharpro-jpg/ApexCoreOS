package com.apexcore.os.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

enum class AppThemeMode(val label: String) {
    WARM_CREAM("Warm Cream"),
    MINIMAL_LIGHT("Minimal Light"),
    MATTE_CHARCOAL("Matte Charcoal"),
    SOFT_SLATE("Soft Slate")
}

private val WarmCreamColors = lightColorScheme(
    primary = Color(0xFF57061F),
    onPrimary = Color(0xFFFFF4F5),
    secondary = Color(0xFFD9385A),
    onSecondary = Color.White,
    background = Color(0xFFFFF7F5),
    onBackground = Color(0xFF23181A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF23181A),
    surfaceVariant = Color(0xFFF5ECEA),
    onSurfaceVariant = Color(0xFF6B5B5E),
    outline = Color(0xFFE6D8D5)
)

private val MinimalLightColors = lightColorScheme(
    primary = Color(0xFF18181B),
    onPrimary = Color(0xFFFFFFFF),
    secondary = Color(0xFF2563EB),
    onSecondary = Color.White,
    background = Color(0xFFF6F6F4),
    onBackground = Color(0xFF18181B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF18181B),
    surfaceVariant = Color(0xFFEFEFEC),
    onSurfaceVariant = Color(0xFF71717A),
    outline = Color(0xFFE2E2DE)
)

private val MatteCharcoalColors = darkColorScheme(
    primary = Color(0xFFF4F4F5),
    onPrimary = Color(0xFF111214),
    secondary = Color(0xFF60A5FA),
    onSecondary = Color(0xFF0B1120),
    background = Color(0xFF111214),
    onBackground = Color(0xFFF4F4F5),
    surface = Color(0xFF1A1B1E),
    onSurface = Color(0xFFF4F4F5),
    surfaceVariant = Color(0xFF24262B),
    onSurfaceVariant = Color(0xFFA1A1AA),
    outline = Color(0xFF2C2E33)
)

private val SoftSlateColors = darkColorScheme(
    primary = Color(0xFFE2E8F0),
    onPrimary = Color(0xFF0F172A),
    secondary = Color(0xFF34D399),
    onSecondary = Color(0xFF022C22),
    background = Color(0xFF0F172A),
    onBackground = Color(0xFFF8FAFC),
    surface = Color(0xFF1E293B),
    onSurface = Color(0xFFF8FAFC),
    surfaceVariant = Color(0xFF283548),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF334155)
)

private val CleanTypography = Typography(
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
    titleMedium = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium)
)

fun AppThemeMode.toColorScheme(): ColorScheme = when (this) {
    AppThemeMode.WARM_CREAM -> WarmCreamColors
    AppThemeMode.MINIMAL_LIGHT -> MinimalLightColors
    AppThemeMode.MATTE_CHARCOAL -> MatteCharcoalColors
    AppThemeMode.SOFT_SLATE -> SoftSlateColors
}

@Composable
fun ApexCoreTheme(
    mode: AppThemeMode = AppThemeMode.MINIMAL_LIGHT,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = mode.toColorScheme(),
        typography = CleanTypography,
        content = content
    )
}
