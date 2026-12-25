package com.ekkus.offlineytplayer.ui

import androidx.annotation.DrawableRes
import androidx.compose.runtime.State
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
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

// The Glass pieces the Add screen and its subpages need beyond ProgramButtons.kt: a text button,
// a connected group of labeled rows, the subpage frame and the glow in a video's colors.

internal val AddButtonCorner = 12.dp
internal val AddGroupInnerCorner = 5.dp
internal val AddSideMargin = 24.dp

/** Takes `true` while a subpage that has no bottom navigation is showing. */
internal val LocalAddSubpageChrome = staticCompositionLocalOf<(Boolean) -> Unit> { {} }

@Composable
internal fun isLightTheme(): Boolean = MaterialTheme.colorScheme.background.luminance() > 0.5f

/**
 * A Material 3 button on a Glass surface, at least [minHeight] tall. [primary] is the blue face,
 * for the one main action and for a selected choice.
 */
@Composable
internal fun AddGlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(AddButtonCorner),
    minHeight: Dp = 54.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val glass = LocalGlassColors.current
    val tone = if (primary) glass.primary else glass.tonal
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val press = animateFloatAsState(if (pressed && enabled) 1f else 0f, tween(100), label = "add-glass-press")
    val contentColor = if (enabled) tone.content else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = minHeight).addGlassSurface(shape, tone, press, enabled),
        enabled = enabled,
        shape = shape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = contentColor,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = contentColor,
        ),
        elevation = null,
        contentPadding = contentPadding,
        interactionSource = interactionSource,
        content = content,
    )
}

private fun Color.fade(by: Float) = copy(alpha = alpha * by)

/** The same surface as ProgramButtons.kt draws: glow, fill, border and a top highlight. */
private fun Modifier.addGlassSurface(shape: Shape, tone: GlassTone, press: State<Float>, enabled: Boolean): Modifier {
    val scaled = graphicsLayer {
        val scale = 1f - 0.03f * press.value
        scaleX = scale
        scaleY = scale
    }
    val shadowed = if (enabled) {
        scaled.dropShadow(shape, DropShadow(radius = 14.dp, color = tone.shadow, offset = DpOffset(0.dp, 8.dp)))
    } else {
        scaled
    }
    return shadowed.drawWithCache {
        val strength = if (enabled) 1f else 0.4f
        val face = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
        val below = Path().apply { addPath(face, Offset(0f, 1.dp.toPx())) }
        val highlight = Path.combine(PathOperation.Difference, face, below)
        val fill = Brush.verticalGradient(listOf(tone.fillTop.fade(strength), tone.fillBottom.fade(strength)))
        val border = Stroke(2.dp.toPx())
        onDrawBehind {
            drawPath(face, fill)
            drawPath(face, tone.pressed.fade(press.value))
            clipPath(face) { drawPath(face, tone.border.fade(strength), style = border) }
            if (enabled) drawPath(highlight, tone.highlight)
        }
    }
}

/** A button's text, centered, in the weight the Glass buttons use. */
@Composable
internal fun AddButtonText(text: String, modifier: Modifier = Modifier, small: Boolean = false, strong: Boolean = true) {
    Text(
        text,
        modifier = modifier,
        style = MaterialTheme.typography.titleMedium.let {
            if (small) it.copy(fontSize = 14.sp, lineHeight = 20.sp) else it
        },
        fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Medium,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/** The one main action of a page: full width, with an optional icon before the text. */
@Composable
internal fun AddMainButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
) {
    AddGlassButton(onClick, modifier.fillMaxWidth(), primary = true, enabled = enabled) {
        if (icon != null) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.padding(end = 10.dp).size(22.dp))
        }
        AddButtonText(text)
    }
}

/** A row that opens a choice: its name, the current value and a chevron. */
internal class AddRow(val label: String, val value: String, val onClick: () -> Unit)

/** Joined rows. With [stacked], for large text, each value sits under its label. */
@Composable
internal fun AddRowGroup(rows: List<AddRow>, stacked: Boolean, enabled: Boolean, minHeight: Dp = 56.dp) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        rows.forEachIndexed { index, row ->
            val top = if (index == 0) AddButtonCorner else AddGroupInnerCorner
            val bottom = if (index == rows.lastIndex) AddButtonCorner else AddGroupInnerCorner
            AddGlassButton(
                onClick = row.onClick,
                modifier = Modifier.fillMaxWidth(),
                enabled = enabled,
                shape = RoundedCornerShape(top, top, bottom, bottom),
                minHeight = minHeight,
                contentPadding = PaddingValues(start = 16.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
            ) {
                val labelStyle = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, lineHeight = 20.sp)
                val valueStyle = MaterialTheme.typography.bodyMedium
                val quiet = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified
                if (stacked) {
                    Column(Modifier.weight(1f)) {
                        Text(row.label, style = labelStyle, fontWeight = FontWeight.Medium)
                        Text(row.value, style = valueStyle, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    Text(row.label, style = labelStyle, fontWeight = FontWeight.Medium)
                    Text(
                        row.value,
                        modifier = Modifier.weight(1f).padding(start = 12.dp),
                        style = valueStyle,
                        color = quiet,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    painterResource(R.drawable.ic_chevron_right),
                    contentDescription = null,
                    modifier = Modifier.padding(start = 4.dp).size(20.dp),
                    tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
                )
            }
        }
    }
}

/** The round Back button at the top of a subpage. */
@Composable
internal fun AddBackButton(description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val disc = if (isLightTheme()) {
        MaterialTheme.colorScheme.surfaceContainerLowest
    } else {
        MaterialTheme.colorScheme.background.copy(alpha = 0.55f)
    }
    IconButton(onClick = onClick, modifier = modifier.size(48.dp).clip(CircleShape).background(disc)) {
        Icon(
            painterResource(R.drawable.ic_arrow_back),
            contentDescription = description,
            modifier = Modifier.size(22.dp),
            tint = MaterialTheme.colorScheme.onBackground,
        )
    }
}

/** The fixed action area of a subpage: a line about the choice over the confirm button. */
@Composable
internal fun AddSubpageFooter(note: String?, confirmLabel: String, enabled: Boolean, onConfirm: () -> Unit) {
    val ground = if (isLightTheme()) {
        MaterialTheme.colorScheme.surfaceContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLowest
    }
    // The ground also runs under the system navigation area, which is below the content.
    val systemBar = WindowInsets.navigationBars.getBottom(LocalDensity.current).toFloat()
    Column(
        Modifier.fillMaxWidth().drawBehind {
            drawRect(ground, size = Size(size.width, size.height + systemBar))
        },
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(Modifier.padding(start = AddSideMargin, end = AddSideMargin, top = 14.dp, bottom = 20.dp)) {
            if (note != null) {
                Text(
                    note,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            AddMainButton(confirmLabel, onConfirm, enabled = enabled)
        }
    }
}

/** Removes the bottom navigation for as long as the caller is shown. */
@Composable
internal fun HideNavigationWhileShown() {
    val setHidden = LocalAddSubpageChrome.current
    DisposableEffect(setHidden) {
        setHidden(true)
        onDispose { setHidden(false) }
    }
}

/**
 * The soft glow at the top of a screen about one video. It starts above the content, so it
 * also lies behind the status bar.
 */
@Composable
internal fun Modifier.videoGlow(color: Color, strength: Float): Modifier {
    val statusBar = WindowInsets.statusBars.getTop(LocalDensity.current).toFloat()
    val alpha = if (isLightTheme()) strength / 2 else strength
    return drawBehind {
        val height = size.height + statusBar
        val radiusY = height * 0.40f
        val radiusX = size.width * 0.94f
        if (radiusY <= 0f || radiusX <= 0f) return@drawBehind
        val center = Offset(size.width / 2, -statusBar)
        scale(scaleX = radiusX / radiusY, scaleY = 1f, pivot = center) {
            drawCircle(
                Brush.radialGradient(listOf(color.copy(alpha = alpha), color.copy(alpha = 0f)), center, radiusY),
                radius = radiusY,
                center = center,
            )
        }
    }
}

internal fun Modifier.describedAs(description: String?): Modifier =
    if (description == null) this else semantics { contentDescription = description }
