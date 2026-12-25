package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

/** The dark shade over the top of artwork, in both themes, so white controls stay readable. */
private val TopShade = Color(0xFF0A0D15)

/** The status bar and cutout height that artwork extends under. */
@Composable
internal fun libraryTopInset(): Dp =
    WindowInsets.safeDrawing.only(WindowInsetsSides.Top).asPaddingValues().calculateTopPadding()

/**
 * Artwork across the full width, [height] tall below the status bar, with [overlay] on top.
 * It draws under the status bar, whose icons turn light while it is shown.
 */
@Composable
internal fun LibraryHero(
    item: LibraryRowModel,
    height: Dp,
    modifier: Modifier = Modifier,
    overlay: @Composable BoxScope.() -> Unit,
) {
    LightStatusIcons()
    val artwork = rememberLibraryArtwork(item.thumbnailPath)
    Box(modifier.fillMaxWidth().height(height + libraryTopInset())) {
        Box(Modifier.fillMaxSize().clipToBounds()) {
            LibraryArtwork(item, artwork, Modifier.fillMaxSize())
        }
        Box(
            Modifier.fillMaxWidth().height(120.dp).background(
                Brush.verticalGradient(listOf(TopShade.copy(alpha = 0.66f), TopShade.copy(alpha = 0f))),
            ),
        )
        overlay()
    }
}

/** Fades the foot of artwork that has no text on it into the ground. */
@Composable
internal fun BoxScope.LibraryFootFade(reach: Dp = 60.dp) {
    Box(
        Modifier.align(androidx.compose.ui.Alignment.BottomCenter).fillMaxWidth().height(reach).background(
            Brush.verticalGradient(listOf(MaterialTheme.colorScheme.background.copy(alpha = 0f), MaterialTheme.colorScheme.background)),
        ),
    )
}

/** White status bar icons while dark-topped artwork is behind them; the theme's own afterwards. */
@Composable
private fun LightStatusIcons() {
    val view = LocalView.current
    if (view.isInEditMode) return
    val window = view.context.findActivity()?.window ?: return
    val lightTheme = isLightGround()
    SideEffect { WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false }
    DisposableEffect(window, lightTheme) {
        onDispose { WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = lightTheme }
    }
}
