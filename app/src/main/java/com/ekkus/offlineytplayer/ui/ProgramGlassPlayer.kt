package com.ekkus.offlineytplayer.ui

import android.graphics.Bitmap
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The parts of the portrait Player in the Marquee design that are not Glass buttons
 * (docs/UI_UX_SPEC_2026-12-23.md, "Direction change").
 */

/** "1080p, 1.2 GB" under the title; null when neither fact is known. */
internal fun playerDetailLine(quality: String?, totalBytes: Long): String? =
    listOfNotNull(quality?.takeIf { it.isNotBlank() }, totalBytes.takeIf { it > 0L }?.let(DisplayFormat::bytes))
        .joinToString(", ")
        .ifEmpty { null }

/** The time at the right end of the portrait seek bar: the video's length. */
internal fun playerLengthLabel(durationMs: Long?): String =
    if (durationMs == null || durationMs <= 0L) "-:--" else DisplayFormat.duration(durationMs)

/** The color of a picture's ARGB [pixels], in which vivid pixels count most; null without pixels. */
internal fun glowColorOf(pixels: IntArray): Color? {
    var red = 0.0
    var green = 0.0
    var blue = 0.0
    var total = 0.0
    for (pixel in pixels) {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        val chroma = (maxOf(r, g, b) - minOf(r, g, b)) / 255.0
        val weight = 0.02 + chroma * chroma
        red += r * weight
        green += g * weight
        blue += b * weight
        total += weight
    }
    if (total == 0.0) return null
    return Color((red / total / 255.0).toFloat(), (green / total / 255.0).toFloat(), (blue / total / 255.0).toFloat())
}

private const val GlowLuminanceLimit = 0.2f

/** Keeps a glow dark enough under light text, or light enough under dark text. */
internal fun readableGlow(color: Color, darkTheme: Boolean): Color {
    var result = color
    val toward = if (darkTheme) Color.Black else Color.White
    repeat(20) {
        val fits = if (darkTheme) result.luminance() <= GlowLuminanceLimit else result.luminance() >= GlowLuminanceLimit
        if (fits) return result
        result = lerp(result, toward, 0.1f)
    }
    return result
}

private const val GlowSampleEdge = 24

private fun sampleGlowColor(path: String): Color? = runCatching {
    val bitmap = decodeLibraryThumbnail(path) ?: return@runCatching null
    val small = Bitmap.createScaledBitmap(bitmap, GlowSampleEdge, GlowSampleEdge, true)
    val pixels = IntArray(GlowSampleEdge * GlowSampleEdge)
    small.getPixels(pixels, 0, GlowSampleEdge, 0, 0, GlowSampleEdge, GlowSampleEdge)
    glowColorOf(pixels)
}.getOrNull()

@Composable
internal fun isDarkGround(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

/** The video's color, taken from its thumbnail; the theme's blue when there is none. */
@Composable
internal fun rememberPlayerGlow(artworkPath: String?): Color {
    val sampled by produceState<Color?>(null, artworkPath) {
        value = artworkPath?.let { withContext(Dispatchers.IO) { sampleGlowColor(it) } }
    }
    return readableGlow(sampled ?: MaterialTheme.colorScheme.primary, isDarkGround())
}

/** A soft ellipse of [color] at the top, 130% of the width by 62% of the height, gone at 72%. */
internal fun Modifier.playerGlow(color: Color, darkTheme: Boolean): Modifier = drawBehind {
    val radiusX = size.width * 1.3f
    val squash = size.height * 0.62f / radiusX
    if (radiusX <= 0f || squash <= 0f) return@drawBehind
    val top = color.copy(alpha = if (darkTheme) 0.42f else 0.2f)
    val center = Offset(size.width / 2f, 0f)
    scale(scaleX = 1f, scaleY = squash, pivot = center) {
        drawRect(
            Brush.radialGradient(0f to top, 0.72f to top.copy(alpha = 0f), center = center, radius = radiusX),
            size = Size(size.width, size.height / squash),
        )
    }
}

/**
 * Takes only [height] in the layout while the content keeps its own, larger size centered on it,
 * so the seek bar stays a full touch target without spreading the screen apart.
 */
internal fun Modifier.occupyHeight(height: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val occupied = height.roundToPx()
    layout(placeable.width, occupied) { placeable.place(0, (occupied - placeable.height) / 2) }
}

/** The round Back and Fullscreen buttons: a dark disc in the dark theme, a white one in the light. */
@Composable
internal fun PlayerRoundButton(icon: Painter, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (isDarkGround()) {
        ProgramScrimIconButton(icon, contentDescription, onClick, modifier)
    } else {
        FilledIconButton(
            onClick = onClick,
            shapes = IconButtonDefaults.shapes(),
            modifier = modifier
                .size(MidnightTransit.MinimumTouchTarget)
                .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f), CircleShape),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = Color.White.copy(alpha = 0.85f),
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
        ) {
            Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(22.dp))
        }
    }
}

/** The teal state at the top of the Player. */
@Composable
internal fun PlayerState(connected: Boolean, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.onTertiaryContainer
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        if (connected) Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(16.dp), tint = color)
        Text(
            if (connected) "On this phone" else "Connecting…",
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
            fontWeight = FontWeight.SemiBold,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
