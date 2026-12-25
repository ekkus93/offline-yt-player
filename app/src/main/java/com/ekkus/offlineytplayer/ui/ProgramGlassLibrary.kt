package com.ekkus.offlineytplayer.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.R
import androidx.compose.ui.graphics.shadow.Shadow as DropShadow

// Glass pieces the Library needs that ProgramButtons.kt does not offer: a labeled button in any
// of the three tones, rows that open a page, the fact panel and the 30 sp screen title.

internal enum class LibraryButtonTone { Primary, Quiet, Destructive }

private val GlassCorner = 12.dp
private val GlassInner = 5.dp

@Composable
private fun toneOf(tone: LibraryButtonTone): GlassTone = when (tone) {
    LibraryButtonTone.Primary -> LocalGlassColors.current.primary
    LibraryButtonTone.Quiet -> LocalGlassColors.current.tonal
    LibraryButtonTone.Destructive -> LocalGlassColors.current.destructive
}

/** The same surface as the shared Glass buttons: soft shadow, fill, border and top highlight. */
private fun Modifier.libraryGlass(shape: Shape, tone: GlassTone, pressed: Boolean, enabled: Boolean): Modifier {
    fun Color.faded() = if (enabled) this else copy(alpha = alpha * 0.4f)
    val scaled = graphicsLayer {
        val scale = if (pressed) 0.97f else 1f
        scaleX = scale
        scaleY = scale
    }
    val shadowed = if (enabled) {
        scaled.dropShadow(shape, DropShadow(radius = 14.dp, color = tone.shadow, offset = DpOffset(0.dp, 8.dp)))
    } else {
        scaled
    }
    return shadowed.drawBehind {
        val face = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawBehind)) }
        val below = Path().apply { addPath(face, Offset(0f, 1.dp.toPx())) }
        drawPath(face, Brush.verticalGradient(listOf(tone.fillTop.faded(), tone.fillBottom.faded())))
        if (pressed) drawPath(face, tone.pressed)
        clipPath(face) { drawPath(face, tone.border.faded(), style = Stroke(2.dp.toPx())) }
        if (enabled) drawPath(Path.combine(PathOperation.Difference, face, below), tone.highlight)
    }
}

@Composable
private fun LibraryGlassSurface(
    onClick: () -> Unit,
    tone: LibraryButtonTone,
    shape: Shape,
    minHeight: Dp,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val colors = toneOf(tone)
    val ink = if (enabled) colors.content else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = minHeight).libraryGlass(shape, colors, pressed && enabled, enabled),
        enabled = enabled,
        shape = shape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = ink,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = ink,
        ),
        elevation = null,
        contentPadding = contentPadding,
        interactionSource = interactions,
        content = content,
    )
}

/** A labeled Glass button, with an optional icon before the text. */
@Composable
internal fun LibraryGlassButton(
    text: String,
    onClick: () -> Unit,
    tone: LibraryButtonTone,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
    minHeight: Dp = 48.dp,
    shape: Shape = RoundedCornerShape(GlassCorner),
) {
    LibraryGlassSurface(
        onClick = onClick,
        tone = tone,
        shape = shape,
        minHeight = minHeight,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        modifier = modifier,
        enabled = enabled,
    ) {
        icon?.let {
            Icon(painterResource(it), contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
        }
        Text(text, style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, lineHeight = 20.sp), textAlign = TextAlign.Center)
    }
}

/** The corners of item [index] of [count] in a joined column. */
internal fun joinedShape(index: Int, count: Int): Shape {
    val top = if (index == 0) GlassCorner else GlassInner
    val bottom = if (index == count - 1) GlassCorner else GlassInner
    return RoundedCornerShape(top, top, bottom, bottom)
}

/**
 * A row naming something and its current value. With [onClick] it is a Glass button with a
 * chevron; without, a flat panel that only states the value. At large text the value goes under
 * the label.
 */
@Composable
internal fun LibraryValueRow(label: String, value: String, shape: Shape, onClick: (() -> Unit)?) {
    val large = isLargeText()
    val labelStyle = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val content: @Composable RowScope.() -> Unit = {
        if (large) {
            Column(Modifier.weight(1f)) {
                Text(label, style = labelStyle)
                if (value.isNotEmpty()) {
                    Text(value, style = MaterialTheme.typography.bodyMedium, color = quiet, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        } else {
            Text(label, style = labelStyle)
            Text(
                value,
                modifier = Modifier.weight(1f).padding(start = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = quiet,
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onClick != null) {
            Icon(
                painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                modifier = Modifier.padding(start = 4.dp).size(18.dp),
                tint = quiet,
            )
        }
    }
    if (onClick != null) {
        LibraryGlassSurface(
            onClick = onClick,
            tone = LibraryButtonTone.Quiet,
            shape = shape,
            minHeight = 56.dp,
            contentPadding = PaddingValues(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
            modifier = Modifier.fillMaxWidth(),
            content = content,
        )
    } else {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).libraryPanel(shape).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

@Composable
internal fun isLightGround(): Boolean = MaterialTheme.colorScheme.background.luminance() > 0.5f

/** A flat panel with a fine outline and no edge. */
@Composable
internal fun Modifier.libraryPanel(shape: Shape = RoundedCornerShape(GlassCorner)): Modifier {
    val light = isLightGround()
    val colors = MaterialTheme.colorScheme
    val fill = if (light) colors.surfaceContainerLowest else colors.onSurface.copy(alpha = 0.05f)
    val line = if (light) colors.outlineVariant else colors.onSurface.copy(alpha = 0.10f)
    return background(fill, shape).border(1.dp, line, shape)
}

/** A fact in a panel: a small label over its value. */
@Composable
internal fun LibraryFactTile(label: String, value: String, shape: Shape, modifier: Modifier = Modifier) {
    Box(modifier.heightIn(min = 58.dp).libraryPanel(shape).padding(horizontal = 14.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
        Column {
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Fact tiles two to a row, joined with small inner corners. */
@Composable
internal fun LibraryFactGrid(facts: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    val rows = facts.chunked(2)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        rows.forEachIndexed { row, pair ->
            val top = if (row == 0) GlassCorner else GlassInner
            val bottom = if (row == rows.lastIndex) GlassCorner else GlassInner
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                pair.forEachIndexed { column, (label, value) ->
                    val first = column == 0
                    val last = column == pair.lastIndex
                    LibraryFactTile(
                        label,
                        value,
                        RoundedCornerShape(
                            topStart = if (first) top else GlassInner,
                            topEnd = if (last) top else GlassInner,
                            bottomEnd = if (last) bottom else GlassInner,
                            bottomStart = if (first) bottom else GlassInner,
                        ),
                        Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** A screen or page name in the serif face at 30 sp, with the shared smaller size at large text. */
@Composable
internal fun LibraryTitle(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onBackground) {
    val style = MaterialTheme.typography.headlineMedium
    Text(
        text,
        modifier = modifier.semantics { heading() },
        style = if (isLargeText()) {
            style.copy(fontSize = 26.sp, lineHeight = 30.sp)
        } else {
            style.copy(fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.3).sp)
        },
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
