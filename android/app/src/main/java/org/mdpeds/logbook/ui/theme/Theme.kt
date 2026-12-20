package org.mdpeds.logbook.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.mdpeds.logbook.data.local.ThemeMode

// Brand: deep clinical blue with a calm teal accent, on a softly tinted canvas with white cards.
private val Light = lightColorScheme(
    primary = Color(0xFF1B4F8F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE8F8),
    onPrimaryContainer = Color(0xFF0A2A52),
    inversePrimary = Color(0xFFA9C8F5),
    secondary = Color(0xFF0E7C7B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD5F0EE),
    onSecondaryContainer = Color(0xFF003736),
    tertiary = Color(0xFF6A4FB3),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFEAE3FA),
    onTertiaryContainer = Color(0xFF2A1765),
    background = Color(0xFFF3F6FA),
    onBackground = Color(0xFF15202B),
    surface = Color(0xFFF3F6FA),
    onSurface = Color(0xFF15202B),
    surfaceVariant = Color(0xFFE3E8EF),
    onSurfaceVariant = Color(0xFF55606D),
    surfaceTint = Color(0xFF1B4F8F),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFEDF1F6),
    surfaceContainerHigh = Color(0xFFF8FAFC),
    surfaceContainerHighest = Color(0xFFE1E7EE),
    surfaceBright = Color.White,
    inverseSurface = Color(0xFF26313D),
    inverseOnSurface = Color(0xFFEEF2F7),
    outline = Color(0xFF8792A0),
    outlineVariant = Color(0xFFDDE3EA),
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFFCE4E2),
    onErrorContainer = Color(0xFF5C0F0A),
    scrim = Color.Black,
)

private val Dark = darkColorScheme(
    primary = Color(0xFFA9C8F5),
    onPrimary = Color(0xFF0A2D57),
    primaryContainer = Color(0xFF1E4677),
    onPrimaryContainer = Color(0xFFDDE8F8),
    inversePrimary = Color(0xFF1B4F8F),
    secondary = Color(0xFF7FD3CF),
    onSecondary = Color(0xFF003736),
    secondaryContainer = Color(0xFF13504F),
    onSecondaryContainer = Color(0xFFD5F0EE),
    tertiary = Color(0xFFCBBDF5),
    onTertiary = Color(0xFF34207A),
    tertiaryContainer = Color(0xFF4B3592),
    onTertiaryContainer = Color(0xFFEAE3FA),
    background = Color(0xFF0E141B),
    onBackground = Color(0xFFE3E8EF),
    surface = Color(0xFF0E141B),
    onSurface = Color(0xFFE3E8EF),
    surfaceVariant = Color(0xFF2B3440),
    onSurfaceVariant = Color(0xFFAAB4C0),
    surfaceTint = Color(0xFFA9C8F5),
    surfaceContainerLowest = Color(0xFF0A0F15),
    surfaceContainerLow = Color(0xFF161E27),
    surfaceContainer = Color(0xFF1A232D),
    surfaceContainerHigh = Color(0xFF222C37),
    surfaceContainerHighest = Color(0xFF2B3541),
    surfaceBright = Color(0xFF303B47),
    inverseSurface = Color(0xFFE3E8EF),
    inverseOnSurface = Color(0xFF26313D),
    outline = Color(0xFF7A8592),
    outlineVariant = Color(0xFF2B3440),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    scrim = Color.Black,
)

/** Brand gradient used for hero surfaces (programme card, drawer header, sign-in header). */
@Immutable
data class BrandColors(val gradientStart: Color, val gradientEnd: Color, val onGradient: Color)

private val LightBrand = BrandColors(Color(0xFF1B4F8F), Color(0xFF0E7C7B), Color.White)
private val DarkBrand = BrandColors(Color(0xFF1E4677), Color(0xFF13504F), Color(0xFFEAF2FB))

val LocalBrandColors = staticCompositionLocalOf { LightBrand }

/** Meaningful status colours: grey not started, blue draft/in progress, orange pending, green approved, red returned. */
@Immutable
data class StatusColors(
    val notStarted: Color,
    val draft: Color,
    val pending: Color,
    val approved: Color,
    val returned: Color,
    val notStartedContainer: Color,
    val draftContainer: Color,
    val pendingContainer: Color,
    val approvedContainer: Color,
    val returnedContainer: Color,
)

private val LightStatus = StatusColors(
    notStarted = Color(0xFF5F6368), draft = Color(0xFF1A63C6), pending = Color(0xFFB35C00), approved = Color(0xFF1E7B34), returned = Color(0xFFC62828),
    notStartedContainer = Color(0xFFECEDEF), draftContainer = Color(0xFFE2ECFB), pendingContainer = Color(0xFFFFEEDB),
    approvedContainer = Color(0xFFE1F3E5), returnedContainer = Color(0xFFFDE4E4),
)

private val DarkStatus = StatusColors(
    notStarted = Color(0xFFBDC1C6), draft = Color(0xFF9CC2FF), pending = Color(0xFFFFB870), approved = Color(0xFF8FD6A0), returned = Color(0xFFFF9C9C),
    notStartedContainer = Color(0xFF2E3134), draftContainer = Color(0xFF1B2F4D), pendingContainer = Color(0xFF3D2A12),
    approvedContainer = Color(0xFF173322), returnedContainer = Color(0xFF431D1D),
)

val LocalStatusColors = staticCompositionLocalOf { LightStatus }

private val AppTypography = Typography().let { t ->
    t.copy(
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.25).sp),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        titleSmall = t.titleSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        bodyLarge = t.bodyLarge.copy(lineHeight = 24.sp),
        bodyMedium = t.bodyMedium.copy(lineHeight = 21.sp, letterSpacing = 0.15.sp),
        bodySmall = t.bodySmall.copy(lineHeight = 18.sp, letterSpacing = 0.2.sp),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp),
        labelMedium = t.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp),
    )
}

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun LogbookTheme(mode: ThemeMode = ThemeMode.LIGHT, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    // Status/navigation bar icons follow the app's theme, not the phone's dark-mode setting.
    val view = androidx.compose.ui.platform.LocalView.current
    if (!view.isInEditMode) {
        androidx.compose.runtime.SideEffect {
            val window = (view.context as? android.app.Activity)?.window ?: return@SideEffect
            androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalStatusColors provides if (dark) DarkStatus else LightStatus,
        LocalBrandColors provides if (dark) DarkBrand else LightBrand,
    ) {
        MaterialTheme(
            colorScheme = if (dark) Dark else Light,
            typography = AppTypography,
            shapes = AppShapes,
            content = content,
        )
    }
}

object AppTheme {
    val status: StatusColors
        @Composable @ReadOnlyComposable get() = LocalStatusColors.current
    val brand: BrandColors
        @Composable @ReadOnlyComposable get() = LocalBrandColors.current
}
