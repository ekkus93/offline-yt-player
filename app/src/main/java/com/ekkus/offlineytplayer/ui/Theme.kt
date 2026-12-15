package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import com.ekkus.offlineytplayer.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.settings.AppearanceSetting
import kotlin.math.pow

object MidnightTransit {
    val Background = Color(0xFF121319)
    val Surface = Color(0xFF1E1F25)
    val SurfaceElevated = Color(0xFF282A2F)
    val TextPrimary = Color(0xFFE1E2EA)
    val TextSecondary = Color(0xFFC3C6D5)
    val Primary = Color(0xFFB4C5FE)
    val Accent = Color(0xFF79D6CF)
    val Success = Color(0xFF4FD1A1)
    val Warning = Color(0xFFF2B66D)
    val Error = Color(0xFFFEB4A6)
    val DisabledContent = TextSecondary.copy(alpha = 0.38f)
    val DisabledContainer = TextSecondary.copy(alpha = 0.12f)
    val PressedOverlay = TextPrimary.copy(alpha = 0.12f)
    val FocusIndicator = Accent
    val ErrorContainer = Error.copy(alpha = 0.16f)
    val SmallRadius = 14.dp
    val LargeRadius = 18.dp
    val ScreenSpacing = 16.dp
    val SectionSpacing = 12.dp
    val MinimumTouchTarget = 48.dp
}

// Full Material 3 role sets, generated from the brand hues (transit blue
// #7AA2FF primary, teal #39D0C7 tertiary, blue-tinted neutrals) as tonal
// palettes; see docs/VISUAL_DESIGN_2026-12-11.md. Every role is explicit so
// no component falls back to Material's baseline purple.
private val DarkColors = darkColorScheme(
    primary = Color(0xFFB4C5FE),
    onPrimary = Color(0xFF013063),
    primaryContainer = Color(0xFF01468C),
    onPrimaryContainer = Color(0xFFDBE1FF),
    inversePrimary = Color(0xFF2B5DAB),
    secondary = Color(0xFFBFC5E3),
    onSecondary = Color(0xFF283047),
    secondaryContainer = Color(0xFF3F465F),
    onSecondaryContainer = Color(0xFFDBE1FF),
    tertiary = Color(0xFF79D6CF),
    onTertiary = Color(0xFF003734),
    tertiaryContainer = Color(0xFF03504C),
    onTertiaryContainer = Color(0xFF95F3EB),
    error = Color(0xFFFEB4A6),
    onError = Color(0xFF680102),
    errorContainer = Color(0xFF8E1312),
    onErrorContainer = Color(0xFFFFDBD3),
    background = Color(0xFF121319),
    onBackground = Color(0xFFE1E2EA),
    surface = Color(0xFF121319),
    onSurface = Color(0xFFE1E2EA),
    surfaceVariant = Color(0xFF434653),
    onSurfaceVariant = Color(0xFFC3C6D5),
    surfaceTint = Color(0xFFB4C5FE),
    inverseSurface = Color(0xFFE1E2EA),
    inverseOnSurface = Color(0xFF2F3036),
    outline = Color(0xFF8D909E),
    outlineVariant = Color(0xFF434653),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF38393F),
    surfaceDim = Color(0xFF121319),
    surfaceContainerLowest = Color(0xFF0C0E15),
    surfaceContainerLow = Color(0xFF1A1B21),
    surfaceContainer = Color(0xFF1E1F25),
    surfaceContainerHigh = Color(0xFF282A2F),
    surfaceContainerHighest = Color(0xFF33343A),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF2B5DAB),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDBE1FF),
    onPrimaryContainer = Color(0xFF011B3D),
    inversePrimary = Color(0xFFB4C5FE),
    secondary = Color(0xFF565D77),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDBE1FF),
    onSecondaryContainer = Color(0xFF121B30),
    tertiary = Color(0xFF046A65),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFF95F3EB),
    onTertiaryContainer = Color(0xFF00201E),
    error = Color(0xFFAC3327),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDBD3),
    onErrorContainer = Color(0xFF380C01),
    background = Color(0xFFF8F9FF),
    onBackground = Color(0xFF1A1B21),
    surface = Color(0xFFF8F9FF),
    onSurface = Color(0xFF1A1B21),
    surfaceVariant = Color(0xFFDFE2F1),
    onSurfaceVariant = Color(0xFF434653),
    surfaceTint = Color(0xFF2B5DAB),
    inverseSurface = Color(0xFF2F3036),
    inverseOnSurface = Color(0xFFEFF0F8),
    outline = Color(0xFF747684),
    outlineVariant = Color(0xFFC3C6D5),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFF8F9FF),
    surfaceDim = Color(0xFFD8DAE1),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF2F3FB),
    surfaceContainer = Color(0xFFECEDF5),
    surfaceContainerHigh = Color(0xFFE6E8EF),
    surfaceContainerHighest = Color(0xFFE1E2EA),
)

/** Manrope (SIL OFL 1.1), bundled as one variable font so it works offline. */
private val Manrope = FontFamily(
    Font(R.font.manrope, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.manrope, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(R.font.manrope, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
    Font(R.font.manrope, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700))),
)

private val MidnightTransitTypography = Typography().let { base ->
    fun TextStyle.manrope(weight: FontWeight? = null) = copy(fontFamily = Manrope, fontWeight = weight ?: fontWeight)
    // Manrope is already open; Material's default letter spacing (up to 0.5sp on labels) makes
    // chips, badges and navigation labels look spaced out, so every style uses none.
    fun TextStyle.untracked() = copy(letterSpacing = 0.sp)
    Typography(
        displayLarge = base.displayLarge.manrope(),
        displayMedium = base.displayMedium.manrope(),
        displaySmall = base.displaySmall.manrope(),
        headlineLarge = base.headlineLarge.manrope(FontWeight.SemiBold),
        headlineMedium = base.headlineMedium.manrope(FontWeight.SemiBold),
        headlineSmall = TextStyle(fontFamily = Manrope, fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold),
        titleLarge = TextStyle(fontFamily = Manrope, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
        titleMedium = TextStyle(fontFamily = Manrope, fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        titleSmall = base.titleSmall.manrope(FontWeight.SemiBold).untracked(),
        bodyLarge = TextStyle(fontFamily = Manrope, fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.sp),
        bodyMedium = TextStyle(fontFamily = Manrope, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.sp),
        bodySmall = base.bodySmall.manrope().untracked(),
        labelLarge = TextStyle(fontFamily = Manrope, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        labelMedium = base.labelMedium.manrope(FontWeight.SemiBold).untracked(),
        labelSmall = base.labelSmall.manrope(FontWeight.Medium).untracked(),
    )
}

@Deprecated("Use durable AppearanceSetting from AppSettingsSnapshot.")
enum class ThemePreference { Dark, Light, System }

internal object ThemeContrastPolicy {
    const val NormalTextMinimum = 4.5
    const val LargeTextAndUiMinimum = 3.0
    fun ratio(foreground: Color, background: Color): Double {
        val lighter = maxOf(luminance(foreground), luminance(background))
        val darker = minOf(luminance(foreground), luminance(background))
        return (lighter + 0.05) / (darker + 0.05)
    }
    private fun luminance(color: Color): Double {
        fun channel(value: Float): Double {
            val c = value.toDouble()
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }
}

@Composable
fun OfflineYTPlayerTheme(
    preference: AppearanceSetting = AppearanceSetting.System,
    content: @Composable () -> Unit,
) {
    val useDark = when (preference) {
        AppearanceSetting.Dark -> true
        AppearanceSetting.Light -> false
        AppearanceSetting.System -> isSystemInDarkTheme()
    }
    // Edge-to-edge windows draw the app under the system bars, so the bar icons must follow
    // the app's theme: the platform default (light icons) was white on the light theme.
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            view.context.findActivity()?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !useDark
                    isAppearanceLightNavigationBars = !useDark
                }
            }
        }
    }
    MaterialTheme(
        colorScheme = if (useDark) DarkColors else LightColors,
        typography = MidnightTransitTypography,
        content = content,
    )
}
