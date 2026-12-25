package com.ekkus.offlineytplayer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp

/**
 * The two text sizes at which "Program" changes its layout
 * (docs/UI_UX_SPEC_2026-12-23.md, "Large text" and "Largest text, 2.0x").
 */
internal object LargeTextPolicy {
    /** Above this, titles take their one smaller size and confirmation buttons stack. */
    const val LargeAbove = 1.15f

    /** Above this, lists drop artwork beside titles and navigation names only the current place. */
    const val LargestAbove = 1.3f

    fun isLarge(fontScale: Float): Boolean = fontScale > LargeAbove

    fun isLargest(fontScale: Float): Boolean = fontScale > LargestAbove
}

@Composable
internal fun isLargeText(): Boolean = LargeTextPolicy.isLarge(LocalDensity.current.fontScale)

@Composable
internal fun isLargestText(): Boolean = LargeTextPolicy.isLargest(LocalDensity.current.fontScale)

/** Whether the theme the app is showing has a light background. */
@Composable
internal fun isLightGround(): Boolean = MaterialTheme.colorScheme.background.luminance() > 0.5f

/** A screen's name in the serif face, at the top left. */
@Composable
internal fun ProgramScreenTitle(text: String, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.headlineMedium
    Text(
        text,
        modifier = modifier.semantics { heading() },
        style = if (isLargeText()) {
            style.copy(fontSize = 26.sp, lineHeight = 30.sp)
        } else {
            style.copy(fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.3).sp)
        },
        color = MaterialTheme.colorScheme.onBackground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
