package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The Downloads pieces of the Glass look: a row panel, the teal glow at the top of the ground,
 * and small glass buttons in the sizes the Downloads mockup uses, on the surface of
 * ui/ProgramButtons.kt. Each button is at least 48 dp to touch, whatever height its face is.
 */

/** A flat panel with a fine outline that opens something when tapped. */
@Composable
internal fun DownloadsPanel(
    onClick: () -> Unit,
    onClickLabel: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    val light = isLightGround()
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(if (light) colors.surfaceContainerLowest else colors.onSurface.copy(alpha = 0.05f))
            .border(1.dp, if (light) colors.outlineVariant else colors.onSurface.copy(alpha = 0.10f), shape)
            .clickable(onClickLabel = onClickLabel, onClick = onClick)
            .padding(12.dp),
        content = content,
    )
}

@Composable
internal fun downloadsTrackColor(): Color =
    if (isLightGround()) MaterialTheme.colorScheme.outlineVariant else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)

/** The faint teal light behind the top of the screen. */
@Composable
internal fun Modifier.downloadsGlow(): Modifier {
    val teal = MaterialTheme.colorScheme.tertiary.copy(alpha = if (isLightGround()) 0.10f else 0.16f)
    return drawBehind {
        val across = size.width * 1.3f
        val top = Offset(size.width / 2f, 0f)
        val brush = Brush.radialGradient(0f to teal, 0.72f to Color.Transparent, center = top, radius = across)
        scale(scaleX = 1f, scaleY = size.height * 0.55f / across, pivot = top) {
            drawCircle(brush, radius = across, center = top)
        }
    }
}

/** A glass face inside a touch area of at least 48 dp. [selected] non-null makes it a choice. */
@Composable
private fun DownloadsGlassButton(
    onClick: () -> Unit,
    tone: GlassButtonTone,
    shape: Shape,
    faceHeight: Dp,
    padding: PaddingValues,
    enabled: Boolean = true,
    selected: Boolean? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val press = rememberGlassPress(interaction, enabled)
    val action = if (selected == null) {
        Modifier.clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
    } else {
        Modifier.selectable(selected, interaction, indication = null, enabled = enabled, role = Role.RadioButton, onClick = onClick)
    }
    val color = glassContentColor(tone, enabled)
    val face = glassTone(tone)
    Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).then(action), contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalContentColor provides color) {
            Row(
                Modifier.glassSurface(shape, face, press, enabled, GlassShadow.Low)
                    .sizeIn(minWidth = 48.dp)
                    .heightIn(min = faceHeight)
                    .padding(padding),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

/** One of the Downloads filters; the selected one takes the blue face. */
@Composable
internal fun DownloadsFilterButton(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    DownloadsGlassButton(
        onClick = onClick,
        tone = if (selected) GlassButtonTone.Primary else GlassButtonTone.Quiet,
        shape = RoundedCornerShape(10.dp),
        faceHeight = 36.dp,
        padding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        enabled = enabled,
        selected = selected,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            maxLines = 1,
        )
    }
}

/** A quiet icon button on a download's row. */
@Composable
internal fun DownloadsActionButton(icon: Painter, contentDescription: String, onClick: () -> Unit, height: Dp) {
    DownloadsGlassButton(
        onClick = onClick,
        tone = GlassButtonTone.Quiet,
        shape = RoundedCornerShape(10.dp),
        faceHeight = height,
        padding = PaddingValues(0.dp),
    ) {
        Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(18.dp))
    }
}

/** A labeled button on a download's row: blue for Retry, red for Remove. */
@Composable
internal fun DownloadsLabelButton(
    text: String,
    icon: Painter,
    onClick: () -> Unit,
    shape: Shape,
    destructive: Boolean = false,
) {
    DownloadsGlassButton(
        onClick = onClick,
        tone = if (destructive) GlassButtonTone.Destructive else GlassButtonTone.Primary,
        shape = shape,
        faceHeight = 40.dp,
        padding = PaddingValues(start = 12.dp, top = 4.dp, end = 16.dp, bottom = 4.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(17.dp))
        Text(
            text,
            Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp, lineHeight = 20.sp),
            maxLines = 1,
        )
    }
}
