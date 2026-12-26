package com.ekkus.offlineytplayer.ui

import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.View
import android.view.Window
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import com.ekkus.offlineytplayer.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.settings.AppearanceSetting
import kotlin.math.pow

/**
 * Design tokens for the "Program" look (docs/UI_UX_SPEC_2026-12-23.md, section 6). The object
 * keeps its earlier name because the palette is still the Midnight Transit blue and teal.
 * Blue marks what can be acted on; teal marks the state of things.
 */
object MidnightTransit {
    val Background = Color(0xFF0D111A)
    val Surface = Color(0xFF161D29)
    val SurfaceElevated = Color(0xFF1C2431)
    val Rule = Color(0xFF232B38)
    val Outline = Color(0xFF5C6B80)
    val TextPrimary = Color(0xFFF1F3F7)
    val TextSecondary = Color(0xFFA6B0BF)
    val Primary = Color(0xFF7AA2FF)
    val Accent = Color(0xFF39D0C7)
    val Success = Color(0xFF4FD1A1)
    val Warning = Color(0xFFF2B66D)
    val Error = Color(0xFFFF9AA5)
    val DisabledContent = TextSecondary.copy(alpha = 0.38f)
    val DisabledContainer = TextSecondary.copy(alpha = 0.12f)
    val PressedOverlay = TextPrimary.copy(alpha = 0.12f)
    val FocusIndicator = Accent
    val ErrorContainer = Error.copy(alpha = 0.16f)
    val SmallRadius = 6.dp
    val LargeRadius = 6.dp
    val ScreenSpacing = 16.dp
    val SectionSpacing = 12.dp
    val MinimumTouchTarget = 48.dp
}

/**
 * One kind of Glass button: a see-through gradient fill, a fine border, a highlight under the top
 * edge, the content color, a soft shadow or glow, and the wash laid over it while pressed.
 */
internal data class GlassTone(
    val fillTop: Color,
    val fillBottom: Color,
    val border: Color,
    val highlight: Color,
    val content: Color,
    val shadow: Color,
    val pressed: Color,
)

/** Colors for the Glass button surfaces (ui/ProgramButtons.kt), one set per theme. */
internal data class GlassColors(
    val primary: GlassTone,
    val tonal: GlassTone,
    val destructive: GlassTone,
)

internal val DarkGlassColors = GlassColors(
    primary = GlassTone(
        // 0.52, not the mockup's 0.62: white text has to pass 4.5:1 at the top, pressed too.
        fillTop = Color(0xFFA0BEFF).copy(alpha = 0.52f),
        fillBottom = Color(0xFF6E96FF).copy(alpha = 0.42f),
        border = Color.White.copy(alpha = 0.55f),
        highlight = Color.White.copy(alpha = 0.6f),
        content = Color.White,
        shadow = Color(0xFF3C64DC).copy(alpha = 0.45f),
        // As strong as it can be with white text still at 4.5:1 over a panel.
        pressed = Color.White.copy(alpha = 0.035f),
    ),
    tonal = GlassTone(
        fillTop = Color.White.copy(alpha = 0.18f),
        fillBottom = Color.White.copy(alpha = 0.07f),
        border = Color.White.copy(alpha = 0.26f),
        highlight = Color.White.copy(alpha = 0.3f),
        content = Color.White,
        shadow = Color.Black.copy(alpha = 0.35f),
        pressed = Color.White.copy(alpha = 0.08f),
    ),
    destructive = GlassTone(
        fillTop = Color(0xFFFF788C).copy(alpha = 0.34f),
        fillBottom = Color(0xFFFF788C).copy(alpha = 0.16f),
        border = Color(0xFFFF9AA5).copy(alpha = 0.55f),
        highlight = Color.White.copy(alpha = 0.2f),
        content = Color(0xFFFFD3D8),
        shadow = Color.Black.copy(alpha = 0.35f),
        pressed = Color.White.copy(alpha = 0.08f),
    ),
)

private val LightQuietGlass = GlassTone(
    fillTop = Color.White.copy(alpha = 0.85f),
    fillBottom = Color.White.copy(alpha = 0.72f),
    border = Color(0xFF141A24).copy(alpha = 0.2f),
    highlight = Color.White,
    content = Color(0xFF141A24),
    shadow = Color(0xFF141A24).copy(alpha = 0.1f),
    pressed = Color(0xFF141A24).copy(alpha = 0.08f),
)

internal val LightGlassColors = GlassColors(
    primary = GlassTone(
        fillTop = Color(0xFF2B5DAB).copy(alpha = 0.92f),
        fillBottom = Color(0xFF2B5DAB).copy(alpha = 0.96f),
        border = Color(0xFF2B5DAB),
        highlight = Color.White.copy(alpha = 0.45f),
        content = Color.White,
        shadow = Color(0xFF2B5DAB).copy(alpha = 0.3f),
        // Darkens, because a white wash would cost the white text contrast.
        pressed = Color(0xFF141A24).copy(alpha = 0.08f),
    ),
    tonal = LightQuietGlass,
    destructive = LightQuietGlass.copy(content = Color(0xFFA8222E), border = Color(0xFFA8222E).copy(alpha = 0.45f)),
)

internal val LocalGlassColors = staticCompositionLocalOf { DarkGlassColors }

// Every Material 3 role is set explicitly from the spec's token table, so no component falls
// back to Material's baseline purple. Roles the table does not name (containers, the surface
// steps) are tints of the same ground, blue, teal and error colors.
internal val DarkColors = darkColorScheme(
    primary = Color(0xFF7AA2FF),
    onPrimary = Color(0xFF0B1B3A),
    primaryContainer = Color(0xFF1C2E52),
    onPrimaryContainer = Color(0xFFDCE6FF),
    inversePrimary = Color(0xFF2B5DAB),
    secondary = Color(0xFFA6B0BF),
    onSecondary = Color(0xFF0D111A),
    secondaryContainer = Color(0xFF1F2A3D),
    onSecondaryContainer = Color(0xFFF1F3F7),
    tertiary = Color(0xFF39D0C7),
    onTertiary = Color(0xFF062B29),
    tertiaryContainer = Color(0xFF0F3A38),
    onTertiaryContainer = Color(0xFF7FE3DB),
    error = Color(0xFFFF9AA5),
    onError = Color(0xFF3A0B12),
    errorContainer = Color(0xFF5A1620),
    onErrorContainer = Color(0xFFFFD9DD),
    background = Color(0xFF0D111A),
    onBackground = Color(0xFFF1F3F7),
    surface = Color(0xFF0D111A),
    onSurface = Color(0xFFF1F3F7),
    surfaceVariant = Color(0xFF232B38),
    onSurfaceVariant = Color(0xFFA6B0BF),
    surfaceTint = Color(0xFF7AA2FF),
    inverseSurface = Color(0xFFF1F3F7),
    inverseOnSurface = Color(0xFF141A24),
    outline = Color(0xFF5C6B80),
    outlineVariant = Color(0xFF232B38),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF2A3443),
    surfaceDim = Color(0xFF0D111A),
    surfaceContainerLowest = Color(0xFF090C13),
    surfaceContainerLow = Color(0xFF121823),
    surfaceContainer = Color(0xFF161D29),
    surfaceContainerHigh = Color(0xFF1C2431),
    surfaceContainerHighest = Color(0xFF232B38),
)

internal val LightColors = lightColorScheme(
    primary = Color(0xFF2B5DAB),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE6F8),
    onPrimaryContainer = Color(0xFF0B1B3A),
    inversePrimary = Color(0xFF7AA2FF),
    secondary = Color(0xFF4E596A),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE1E8F5),
    onSecondaryContainer = Color(0xFF141A24),
    // The small-text teal, so teal labels pass 4.5:1 on every light surface.
    tertiary = Color(0xFF046A65),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFC9EFEB),
    onTertiaryContainer = Color(0xFF046A65),
    error = Color(0xFFA8222E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFBDADD),
    onErrorContainer = Color(0xFF5A0F17),
    background = Color(0xFFF6F7FA),
    onBackground = Color(0xFF141A24),
    surface = Color(0xFFF6F7FA),
    onSurface = Color(0xFF141A24),
    surfaceVariant = Color(0xFFD9DEE7),
    onSurfaceVariant = Color(0xFF4E596A),
    surfaceTint = Color(0xFF2B5DAB),
    inverseSurface = Color(0xFF141A24),
    inverseOnSurface = Color(0xFFF1F3F7),
    outline = Color(0xFF6B7789),
    outlineVariant = Color(0xFFD9DEE7),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFF6F7FA),
    surfaceDim = Color(0xFFD3D9E3),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1F3F7),
    surfaceContainer = Color(0xFFECEFF4),
    surfaceContainerHigh = Color(0xFFE5E9F0),
    surfaceContainerHighest = Color(0xFFDFE4EC),
)

/** Figtree (SIL OFL 1.1) for everything but titles, bundled as one variable font so it works offline. */
private val Figtree = FontFamily(
    Font(R.font.figtree, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.figtree, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(R.font.figtree, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
)

/**
 * Newsreader (SIL OFL 1.1) for titles, at weight 500 only. Its optical-size axis is fixed at a
 * display value because a font family cannot follow each style's text size.
 */
private val Newsreader = FontFamily(
    Font(
        R.font.newsreader,
        FontWeight.Medium,
        variationSettings = FontVariation.Settings(FontVariation.weight(500), FontVariation.Setting("opsz", 24f)),
    ),
    Font(
        R.font.newsreader_italic,
        FontWeight.Medium,
        FontStyle.Italic,
        variationSettings = FontVariation.Settings(FontVariation.weight(500), FontVariation.Setting("opsz", 24f)),
    ),
)

private val ProgramTypography = Typography().let { base ->
    fun TextStyle.title() = copy(fontFamily = Newsreader, fontWeight = FontWeight.Medium, letterSpacing = 0.sp)
    // Material's default letter spacing (up to 0.5sp on labels) makes chips, badges and
    // navigation labels look spaced out, so every style uses none.
    fun TextStyle.ui(weight: FontWeight) = copy(fontFamily = Figtree, fontWeight = weight, letterSpacing = 0.sp)
    Typography(
        displayLarge = base.displayLarge.title(),
        displayMedium = base.displayMedium.title(),
        displaySmall = base.displaySmall.title(),
        headlineLarge = base.headlineLarge.title(),
        headlineMedium = base.headlineMedium.title(),
        headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 32.sp).title(),
        titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp).title(),
        titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp).ui(FontWeight.SemiBold),
        titleSmall = base.titleSmall.ui(FontWeight.SemiBold),
        bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp).ui(FontWeight.Normal),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp).ui(FontWeight.Normal),
        bodySmall = base.bodySmall.ui(FontWeight.Normal),
        labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp).ui(FontWeight.SemiBold),
        labelMedium = base.labelMedium.ui(FontWeight.SemiBold),
        labelSmall = base.labelSmall.ui(FontWeight.Medium),
    )
}

// Thumbnails, fields, choices and cards share one small radius. Buttons keep Material's full
// rounding, so the primary action is the only pill on a screen.
private val ProgramShapes = Shapes(
    extraSmall = RoundedCornerShape(MidnightTransit.SmallRadius),
    small = RoundedCornerShape(MidnightTransit.SmallRadius),
    medium = RoundedCornerShape(MidnightTransit.SmallRadius),
    large = RoundedCornerShape(MidnightTransit.SmallRadius),
)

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
    val colors = if (useDark) DarkColors else LightColors
    // The system bars follow the theme the app is showing, not the dark startup colors in
    // themes.xml: icons get the matching contrast and the bar areas the app's ground.
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            view.context.findActivity()?.window?.let { window ->
                applySystemBars(window, view, colors.background, light = !useDark)
            }
        }
    }
    CompositionLocalProvider(LocalGlassColors provides if (useDark) DarkGlassColors else LightGlassColors) {
        MaterialTheme(
            colorScheme = colors,
            typography = ProgramTypography,
            shapes = ProgramShapes,
            content = content,
        )
    }
}

@Suppress("DEPRECATION") // The bar color setters are what Android 14 and earlier still use.
private fun applySystemBars(window: Window, view: View, ground: Color, light: Boolean) {
    // Behind anything the app does not draw itself, including a translucent system bar.
    window.setBackgroundDrawable(ColorDrawable(ground.toArgb()))
    window.statusBarColor = ground.toArgb()
    // Android 8.0 cannot draw dark navigation icons, so it keeps the dark startup bar.
    if (!light || Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        window.navigationBarColor = ground.toArgb()
    }
    // With three-button navigation the system otherwise lays an 80% scrim of the dark startup
    // color over the bar area, which turned it dark grey under the light theme.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
    WindowCompat.getInsetsController(window, view).apply {
        isAppearanceLightStatusBars = light
        isAppearanceLightNavigationBars = light
    }
}
