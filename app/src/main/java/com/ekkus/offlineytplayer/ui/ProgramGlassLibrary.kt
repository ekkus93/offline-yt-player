package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.R

// Pieces of the Library look: rows that open a page, the fact panel and the 30 sp screen title.

private val GlassCorner = 12.dp
private val GlassInner = 5.dp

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
internal fun LibraryValueRow(
    label: String,
    value: String,
    shape: Shape,
    onClick: (() -> Unit)?,
    // Shown instead of the value when that does not fit on one line; the value is still read out.
    shortValue: String? = null,
) {
    val large = isLargeText()
    val labelStyle = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val content: @Composable RowScope.() -> Unit = {
        if (shortValue != null) {
            FittedLabelValue(label, labelStyle, value, shortValue, MaterialTheme.typography.bodyMedium, quiet, large)
        } else if (large) {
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
        GlassButton(
            onClick = onClick,
            tone = GlassButtonTone.Quiet,
            shape = shape,
            minHeight = 56.dp,
            contentPadding = PaddingValues(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
            modifier = Modifier.fillMaxWidth().then(
                if (shortValue == null) Modifier else Modifier.semantics { contentDescription = "$label, $value" },
            ),
            animatedPress = false,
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
