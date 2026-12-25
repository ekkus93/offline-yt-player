package com.ekkus.offlineytplayer.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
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

/**
 * The app's buttons in the "Glass" style: a see-through fill with a fine bright border and a
 * highlight under the top edge. A pressed button brightens a little and shrinks to 97%, without
 * any change to the layout. There is no backdrop blur.
 *
 * This file is the one home of that surface ([glassSurface]). Material 3 supplies the behavior and
 * semantics of its buttons here; their containers cannot draw it, so they are transparent.
 */

private val ButtonCorner = 12.dp
private val SideCorner = 14.dp
private val PlayCorner = 18.dp
private val SideSize = 60.dp
private val PlaySize = 76.dp
private val TransportGap = 14.dp
private val HighlightDepth = 1.dp
private val BorderWidth = 1.dp
private const val PressMillis = 100
private const val PressedScale = 0.97f
private const val DisabledSurfaceAlpha = 0.4f
private const val DisabledContentAlpha = 0.38f

/** The three faces: the main action or a selected choice, everything else, and removal. */
internal enum class GlassButtonTone { Primary, Quiet, Destructive }

/** How far a button's soft shadow or glow reaches: [Low] is for the small buttons of a list row. */
internal enum class GlassShadow(val radius: Dp, val drop: Dp) { Raised(14.dp, 8.dp), Low(11.dp, 6.dp) }

@Composable
internal fun glassTone(tone: GlassButtonTone): GlassTone {
    val colors = LocalGlassColors.current
    return when (tone) {
        GlassButtonTone.Primary -> colors.primary
        GlassButtonTone.Quiet -> colors.tonal
        GlassButtonTone.Destructive -> colors.destructive
    }
}

/** The color of the text and icons on a face. */
@Composable
internal fun glassContentColor(tone: GlassButtonTone, enabled: Boolean = true): Color =
    if (enabled) glassTone(tone).content else MaterialTheme.colorScheme.onSurface.copy(alpha = DisabledContentAlpha)

/**
 * How far pressed a button is, from 0 to 1, for [glassSurface]. It eases there unless [animated]
 * is false. A disabled button is never pressed.
 */
@Composable
internal fun rememberGlassPress(interaction: InteractionSource, enabled: Boolean, animated: Boolean = true): State<Float> {
    val pressed by interaction.collectIsPressedAsState()
    val target = if (pressed && enabled) 1f else 0f
    return if (animated) animateFloatAsState(target, tween(PressMillis), label = "glass-press") else rememberUpdatedState(target)
}

private fun Color.faded(by: Float) = copy(alpha = alpha * by)

/**
 * Draws a button's glass: soft shadow or glow, fill, border and top highlight, and scales the whole
 * button while pressed. Disabled buttons are fainter and cast nothing.
 */
internal fun Modifier.glassSurface(
    shape: Shape,
    tone: GlassTone,
    press: State<Float>,
    enabled: Boolean,
    shadow: GlassShadow = GlassShadow.Raised,
): Modifier {
    val scaled = graphicsLayer {
        val scale = 1f - (1f - PressedScale) * press.value
        scaleX = scale
        scaleY = scale
    }
    val shadowed = if (enabled) {
        scaled.dropShadow(shape, DropShadow(radius = shadow.radius, color = tone.shadow, offset = DpOffset(0.dp, shadow.drop)))
    } else {
        scaled
    }
    return shadowed.drawWithCache {
        val strength = if (enabled) 1f else DisabledSurfaceAlpha
        val face = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
        val below = Path().apply { addPath(face, Offset(0f, HighlightDepth.toPx())) }
        val highlight = Path.combine(PathOperation.Difference, face, below)
        val fill = Brush.verticalGradient(listOf(tone.fillTop.faded(strength), tone.fillBottom.faded(strength)))
        // Twice the width, clipped to the face, leaves a border just inside it.
        val border = Stroke(BorderWidth.toPx() * 2)
        onDrawBehind {
            drawPath(face, fill)
            drawPath(face, tone.pressed.faded(press.value))
            clipPath(face) { drawPath(face, tone.border.faded(strength), style = border) }
            if (enabled) drawPath(highlight, tone.highlight)
        }
    }
}

/** What a Glass icon button needs to draw itself at this moment. */
private class Glass(
    val tone: GlassTone,
    val press: State<Float>,
    val content: Color,
    val enabled: Boolean,
)

@Composable
private fun rememberGlass(tone: GlassButtonTone, interaction: InteractionSource, enabled: Boolean): Glass = Glass(
    tone = glassTone(tone),
    press = rememberGlassPress(interaction, enabled),
    content = glassContentColor(tone, enabled),
    enabled = enabled,
)

@Composable
private fun glassIconColors(style: Glass): IconButtonColors = IconButtonDefaults.filledIconButtonColors(
    containerColor = Color.Transparent,
    contentColor = style.content,
    disabledContainerColor = Color.Transparent,
    disabledContentColor = style.content,
)

/** An icon button on a glass surface. */
@Composable
private fun GlassIconButton(
    onClick: () -> Unit,
    icon: Painter,
    contentDescription: String,
    iconSize: Dp,
    width: Dp,
    height: Dp,
    shape: Shape,
    style: Glass,
    enabled: Boolean,
    interactionSource: MutableInteractionSource,
    modifier: Modifier = Modifier,
) {
    FilledIconButton(
        onClick = onClick,
        modifier = modifier.size(width, height).glassSurface(shape, style.tone, style.press, style.enabled),
        enabled = enabled,
        shape = shape,
        colors = glassIconColors(style),
        interactionSource = interactionSource,
    ) {
        Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(iconSize))
    }
}

/** The square play or pause button; only its icon changes with the state. */
@Composable
internal fun ProgramPlayPauseButton(
    isPlaying: Boolean,
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    GlassIconButton(
        onClick = onClick,
        icon = painterResource(if (isPlaying) R.drawable.ic_pause_fill1 else R.drawable.ic_play_arrow_fill1),
        contentDescription = contentDescription,
        iconSize = 34.dp,
        width = PlaySize,
        height = PlaySize,
        shape = RoundedCornerShape(PlayCorner),
        style = rememberGlass(GlassButtonTone.Primary, interactionSource, enabled),
        enabled = enabled,
        interactionSource = interactionSource,
        modifier = modifier,
    )
}

/** A square quiet button for seeking. */
@Composable
internal fun ProgramTransportButton(
    onClick: () -> Unit,
    icon: Painter,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    GlassIconButton(
        onClick = onClick,
        icon = icon,
        contentDescription = contentDescription,
        iconSize = 26.dp,
        width = SideSize,
        height = SideSize,
        shape = RoundedCornerShape(SideCorner),
        style = rememberGlass(GlassButtonTone.Quiet, interactionSource, enabled),
        enabled = enabled,
        interactionSource = interactionSource,
        modifier = modifier,
    )
}

/** Back 10 s, play or pause, and forward 10 s, centered. */
@Composable
internal fun ProgramTransportRow(
    isPlaying: Boolean,
    onSeekBack: () -> Unit,
    onPlayPause: () -> Unit,
    onSeekForward: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TransportGap, Alignment.CenterHorizontally),
    ) {
        ProgramTransportButton(onSeekBack, painterResource(R.drawable.ic_replay_10), "-10s", enabled = enabled)
        ProgramPlayPauseButton(isPlaying, onPlayPause, "Play/Pause", enabled = enabled)
        ProgramTransportButton(onSeekForward, painterResource(R.drawable.ic_forward_10), "+10s", enabled = enabled)
    }
}

private val CompactSideSize = 56.dp
private val CompactPlaySize = 64.dp

/** [ProgramTransportRow] with the smaller buttons of the Player's large-text layouts. */
@Composable
internal fun ProgramCompactTransportRow(
    isPlaying: Boolean,
    onSeekBack: () -> Unit,
    onPlayPause: () -> Unit,
    onSeekForward: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TransportGap, Alignment.CenterHorizontally),
    ) {
        CompactTransportButton(onSeekBack, R.drawable.ic_replay_10, "-10s", GlassButtonTone.Quiet, CompactSideSize, SideCorner, 26.dp, enabled)
        val playIcon = if (isPlaying) R.drawable.ic_pause_fill1 else R.drawable.ic_play_arrow_fill1
        CompactTransportButton(onPlayPause, playIcon, "Play/Pause", GlassButtonTone.Primary, CompactPlaySize, PlayCorner, 28.dp, enabled)
        CompactTransportButton(onSeekForward, R.drawable.ic_forward_10, "+10s", GlassButtonTone.Quiet, CompactSideSize, SideCorner, 26.dp, enabled)
    }
}

@Composable
private fun CompactTransportButton(
    onClick: () -> Unit,
    icon: Int,
    contentDescription: String,
    tone: GlassButtonTone,
    size: Dp,
    corner: Dp,
    iconSize: Dp,
    enabled: Boolean,
) {
    val interactionSource = remember { MutableInteractionSource() }
    GlassIconButton(
        onClick = onClick,
        icon = painterResource(icon),
        contentDescription = contentDescription,
        iconSize = iconSize,
        width = size,
        height = size,
        shape = RoundedCornerShape(corner),
        style = rememberGlass(tone, interactionSource, enabled),
        enabled = enabled,
        interactionSource = interactionSource,
    )
}

/**
 * One segment of a [ProgramChoiceGroup]. [weight] is its share of the width in the one-row form;
 * [selected] puts it on the primary surface.
 */
internal class ProgramChoice(
    val label: String,
    val value: String,
    val description: String,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    val weight: Float = 1f,
    val selected: Boolean = false,
)

private val GroupInnerCorner = 5.dp
private val SegmentHeight = 48.dp
private val StackedRowHeight = 56.dp

/**
 * A connected group of quiet buttons: a row with the label above the value in each segment, or,
 * when [stacked] for large text, one button per row with the label and value side by side.
 */
@Composable
internal fun ProgramChoiceGroup(
    choices: List<ProgramChoice>,
    stacked: Boolean,
    modifier: Modifier = Modifier,
) {
    val spacing = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
    if (stacked) {
        Column(modifier.fillMaxWidth(), verticalArrangement = spacing) {
            choices.forEachIndexed { index, choice ->
                val first = index == 0
                val last = index == choices.lastIndex
                val top = if (first || choice.selected) ButtonCorner else GroupInnerCorner
                val bottom = if (last || choice.selected) ButtonCorner else GroupInnerCorner
                ChoiceButton(
                    choice,
                    RoundedCornerShape(top, top, bottom, bottom),
                    PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    Modifier.fillMaxWidth(),
                    minHeight = StackedRowHeight,
                ) {
                    ChoiceLabel(choice, it)
                    ChoiceValue(choice, Modifier.weight(1f).padding(start = 12.dp), alignEnd = true)
                }
            }
        }
    } else {
        Row(modifier.fillMaxWidth(), horizontalArrangement = spacing) {
            choices.forEachIndexed { index, choice ->
                val first = index == 0
                val last = index == choices.lastIndex
                val start = if (first || choice.selected) ButtonCorner else GroupInnerCorner
                val end = if (last || choice.selected) ButtonCorner else GroupInnerCorner
                ChoiceButton(
                    choice,
                    RoundedCornerShape(topStart = start, topEnd = end, bottomEnd = end, bottomStart = start),
                    PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    Modifier.weight(choice.weight),
                    minHeight = SegmentHeight,
                ) {
                    Column(Modifier.weight(1f)) {
                        ChoiceLabel(choice, it)
                        ChoiceValue(choice)
                    }
                }
            }
        }
    }
}

private val ChevronRowHeight = 50.dp

/**
 * The stacked form of [ProgramChoiceGroup] as the Player draws it at large text: slightly lower
 * rows, the label and value at one size, and a chevron at the end.
 */
@Composable
internal fun ProgramChevronChoiceList(choices: List<ProgramChoice>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        choices.forEachIndexed { index, choice ->
            val top = if (index == 0) ButtonCorner else GroupInnerCorner
            val bottom = if (index == choices.lastIndex) ButtonCorner else GroupInnerCorner
            ChoiceButton(
                choice,
                RoundedCornerShape(top, top, bottom, bottom),
                PaddingValues(start = 14.dp, top = 2.dp, end = 10.dp, bottom = 2.dp),
                Modifier.fillMaxWidth(),
                minHeight = ChevronRowHeight,
            ) { quiet ->
                Text(choice.label, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 20.sp), color = quiet, maxLines = 1)
                ChoiceValue(choice, Modifier.weight(1f).padding(horizontal = 8.dp), alignEnd = true)
                Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, modifier = Modifier.size(18.dp), tint = quiet)
            }
        }
    }
}

@Composable
private fun ChoiceButton(
    choice: ProgramChoice,
    shape: Shape,
    padding: PaddingValues,
    modifier: Modifier,
    minHeight: Dp,
    content: @Composable RowScope.(Color) -> Unit,
) {
    val tone = if (choice.selected) GlassButtonTone.Primary else GlassButtonTone.Quiet
    val contentColor = glassContentColor(tone, choice.enabled)
    GlassButton(
        onClick = choice.onClick,
        tone = tone,
        shape = shape,
        enabled = choice.enabled,
        contentPadding = padding,
        minHeight = minHeight,
        modifier = modifier.semantics {
            contentDescription = choice.description
            if (choice.selected) selected = true
        },
    ) {
        // The label is a little quieter than the value, except on the blue face, where it
        // needs the full contrast.
        val quiet = if (choice.enabled && !choice.selected) contentColor.copy(alpha = 0.72f) else contentColor
        content(quiet)
    }
}

/**
 * A Material 3 button on a glass surface, at least [minHeight] tall. With [animatedPress] false
 * the face changes at once.
 */
@Composable
internal fun GlassButton(
    onClick: () -> Unit,
    tone: GlassButtonTone,
    shape: Shape,
    minHeight: Dp,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    animatedPress: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val press = rememberGlassPress(interactionSource, enabled, animatedPress)
    val contentColor = glassContentColor(tone, enabled)
    Button(
        onClick = onClick,
        // A minimum, not a fixed height, so large text grows the button instead of clipping.
        modifier = modifier.heightIn(min = minHeight).glassSurface(shape, glassTone(tone), press, enabled),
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

/** A labeled Glass button with a ripple, with an optional icon before the text. */
@Composable
internal fun ProgramTextButton(
    text: String,
    onClick: () -> Unit,
    tone: GlassButtonTone,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
    minHeight: Dp = 48.dp,
    shape: Shape = RoundedCornerShape(ButtonCorner),
) {
    GlassButton(
        onClick = onClick,
        tone = tone,
        shape = shape,
        minHeight = minHeight,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        modifier = modifier,
        enabled = enabled,
        animatedPress = false,
    ) {
        icon?.let {
            Icon(painterResource(it), contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
        }
        Text(text, style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, lineHeight = 20.sp), textAlign = TextAlign.Center)
    }
}

/**
 * The glass surface for a clickable of any content, without a ripple. [interaction] must be the
 * one given to the clickable, so a press brightens the face and shrinks it at once.
 */
@Composable
internal fun Modifier.instantGlass(
    tone: GlassButtonTone,
    shape: Shape,
    interaction: MutableInteractionSource,
    enabled: Boolean = true,
): Modifier {
    val press = rememberGlassPress(interaction, enabled, animated = false)
    return glassSurface(shape, glassTone(tone), press, enabled).clip(shape)
}

/** A labeled Glass button without a ripple, with an optional icon before the text. */
@Composable
internal fun ProgramNoRippleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: GlassButtonTone = GlassButtonTone.Quiet,
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
    shape: Shape = RoundedCornerShape(ButtonCorner),
    minHeight: Int = 48,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier
            .heightIn(min = minHeight.dp)
            .instantGlass(tone, shape, interaction, enabled)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val content = glassContentColor(tone, enabled)
        if (icon != null) {
            Icon(painterResource(icon), contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = if (tone == GlassButtonTone.Quiet) FontWeight.Medium else FontWeight.SemiBold,
            ),
            color = content,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ChoiceLabel(choice: ProgramChoice, color: Color) {
    Text(choice.label, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium), color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun ChoiceValue(choice: ProgramChoice, modifier: Modifier = Modifier, alignEnd: Boolean = false) {
    Text(
        choice.value,
        modifier = modifier,
        style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, lineHeight = 20.sp),
        textAlign = if (alignEnd) TextAlign.End else null,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

private val PrimaryHeight = 54.dp

/** The main action of a screen: 54 dp tall, with an icon before the text. */
@Composable
internal fun ProgramPrimaryButton(
    text: String,
    icon: Painter,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    GlassButton(
        onClick = onClick,
        tone = GlassButtonTone.Primary,
        shape = RoundedCornerShape(ButtonCorner),
        enabled = enabled,
        contentPadding = ButtonDefaults.contentPaddingFor(PrimaryHeight, hasStartIcon = true),
        minHeight = PrimaryHeight,
        modifier = modifier,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
        Text(
            text,
            modifier = Modifier.padding(start = 10.dp),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The second action beside a [ProgramPrimaryButton]: a square quiet button of the same height. */
@Composable
internal fun ProgramSquareIconButton(
    icon: Painter,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    GlassIconButton(
        onClick = onClick,
        icon = icon,
        contentDescription = contentDescription,
        iconSize = 22.dp,
        width = PrimaryHeight,
        height = PrimaryHeight,
        shape = RoundedCornerShape(ButtonCorner),
        style = rememberGlass(if (destructive) GlassButtonTone.Destructive else GlassButtonTone.Quiet, interactionSource, enabled),
        enabled = enabled,
        interactionSource = interactionSource,
        modifier = modifier,
    )
}

/** A 48 dp round button on a dark translucent disc, for icons over artwork in either theme. */
@Composable
internal fun ProgramScrimIconButton(
    icon: Painter,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    FilledIconButton(
        onClick = onClick,
        shapes = IconButtonDefaults.shapes(),
        modifier = modifier.size(MidnightTransit.MinimumTouchTarget),
        enabled = enabled,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f),
            contentColor = Color.White,
        ),
    ) {
        Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(22.dp))
    }
}
