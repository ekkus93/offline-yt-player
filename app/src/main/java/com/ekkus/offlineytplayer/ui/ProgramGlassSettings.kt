package com.ekkus.offlineytplayer.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.R
import androidx.compose.ui.graphics.shadow.Shadow as DropShadow

/*
 * The pieces of the Settings and Recovery screens: the page header, Glass buttons with text,
 * single-choice groups with a check mark, the switch row, flat panels and the action area.
 */

internal enum class SettingsButtonTone { Primary, Quiet, Destructive }

private val SettingsCorner = 12.dp
private val SettingsInnerCorner = 5.dp
private val SettingsPanelCorner = 14.dp

/** Corners of one button in a joined column: round outside, tight where it meets a neighbor. */
internal fun settingsJoinedShape(index: Int, count: Int): RoundedCornerShape {
    val top = if (index == 0) SettingsCorner else SettingsInnerCorner
    val bottom = if (index == count - 1) SettingsCorner else SettingsInnerCorner
    return RoundedCornerShape(top, top, bottom, bottom)
}

@Composable
private fun isLightGround(): Boolean = MaterialTheme.colorScheme.background.luminance() > 0.5f

/** The soft blue glow at the top left of a Settings screen. */
@Composable
internal fun Modifier.settingsGlow(): Modifier {
    val color = MaterialTheme.colorScheme.primary.copy(alpha = if (isLightGround()) 0.10f else 0.14f)
    return drawBehind {
        val radiusX = size.width * 1.1f
        val radiusY = size.height * 0.45f
        if (radiusX <= 0f || radiusY <= 0f) return@drawBehind
        scale(1f, radiusY / radiusX, Offset.Zero) {
            drawCircle(
                Brush.radialGradient(0f to color, 0.7f to Color.Transparent, center = Offset.Zero, radius = radiusX),
                radius = radiusX,
                center = Offset.Zero,
            )
        }
    }
}

/**
 * The Glass surface of ui/ProgramButtons.kt for a clickable of any content. [interaction] must be
 * the one given to the clickable, so a press brightens the face and shrinks it.
 */
@Composable
internal fun Modifier.settingsGlass(
    tone: SettingsButtonTone,
    shape: Shape,
    interaction: MutableInteractionSource,
    enabled: Boolean = true,
): Modifier {
    val colors = LocalGlassColors.current
    val glass = when (tone) {
        SettingsButtonTone.Primary -> colors.primary
        SettingsButtonTone.Quiet -> colors.tonal
        SettingsButtonTone.Destructive -> colors.destructive
    }
    val pressed by interaction.collectIsPressedAsState()
    val down = pressed && enabled
    val strength = if (enabled) 1f else 0.4f
    fun Color.faded() = copy(alpha = alpha * strength)
    val scaled = scale(if (down) 0.97f else 1f)
    val shadowed = if (enabled) {
        scaled.dropShadow(shape, DropShadow(radius = 14.dp, color = glass.shadow, offset = DpOffset(0.dp, 8.dp)))
    } else {
        scaled
    }
    return shadowed.drawWithCache {
        val face = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
        val below = Path().apply { addPath(face, Offset(0f, 1.dp.toPx())) }
        val highlight = Path.combine(PathOperation.Difference, face, below)
        val fill = Brush.verticalGradient(listOf(glass.fillTop.faded(), glass.fillBottom.faded()))
        val border = Stroke(2.dp.toPx())
        onDrawBehind {
            drawPath(face, fill)
            if (down) drawPath(face, glass.pressed)
            clipPath(face) { drawPath(face, glass.border.faded(), style = border) }
            if (enabled) drawPath(highlight, glass.highlight)
        }
    }.clip(shape)
}

@Composable
internal fun settingsGlassContent(tone: SettingsButtonTone, enabled: Boolean = true): Color {
    val colors = LocalGlassColors.current
    if (!enabled) return MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    return when (tone) {
        SettingsButtonTone.Primary -> colors.primary.content
        SettingsButtonTone.Quiet -> colors.tonal.content
        SettingsButtonTone.Destructive -> colors.destructive.content
    }
}

/** A Glass button with a text label and, optionally, an icon before it. */
@Composable
internal fun SettingsGlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: SettingsButtonTone = SettingsButtonTone.Quiet,
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
    shape: Shape = RoundedCornerShape(SettingsCorner),
    minHeight: Int = 48,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier
            .heightIn(min = minHeight.dp)
            .settingsGlass(tone, shape, interaction, enabled)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val content = settingsGlassContent(tone, enabled)
        if (icon != null) {
            Icon(painterResource(icon), contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = if (tone == SettingsButtonTone.Quiet) FontWeight.Medium else FontWeight.SemiBold,
            ),
            color = content,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * How many choices go on one row: all of them, else two rows, else one choice per row. A segment
 * must hold the widest choice.
 */
internal fun settingsChoiceColumns(widestPx: Int, count: Int, availablePx: Int, spacingPx: Int): Int {
    if (count <= 1) return 1
    return listOf(count, (count + 1) / 2)
        .firstOrNull { columns -> columns > 1 && widestPx <= (availablePx - (columns - 1) * spacingPx) / columns }
        ?: 1
}

/**
 * A named set of choices with the current one marked by the blue face and a check mark, so color
 * is not the only sign. At the largest text sizes it is one row per choice with a radio mark.
 */
@Composable
internal fun <T> SettingsChoiceGroup(
    label: String,
    options: List<T>,
    selected: T,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Text(
            label,
            modifier = Modifier.padding(bottom = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (isLargestText()) {
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(SettingsInnerCorner)) {
                options.forEachIndexed { index, option ->
                    SettingsChoice(
                        optionLabel(option),
                        option == selected,
                        settingsJoinedShape(index, options.size),
                        radio = true,
                        modifier = Modifier.fillMaxWidth(),
                    ) { onSelect(option) }
                }
            }
        } else {
            val measurer = rememberTextMeasurer()
            val style = MaterialTheme.typography.labelLarge
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // The label, its check mark and gap, and the segment's padding.
                val extra = with(LocalDensity.current) { 22.dp.roundToPx() }
                val widest = options.maxOf { measurer.measure(optionLabel(it), style, maxLines = 1).size.width } + extra
                val spacing = with(LocalDensity.current) { 4.dp.roundToPx() }
                val columns = settingsChoiceColumns(widest, options.size, constraints.maxWidth, spacing)
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    options.chunked(columns).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            row.forEachIndexed { index, option ->
                                val on = option == selected
                                val start = if (on || index == 0) SettingsCorner else SettingsInnerCorner
                                val end = if (on || index == row.lastIndex) SettingsCorner else SettingsInnerCorner
                                SettingsChoice(
                                    optionLabel(option),
                                    on,
                                    RoundedCornerShape(topStart = start, topEnd = end, bottomEnd = end, bottomStart = start),
                                    radio = false,
                                    modifier = Modifier.weight(1f),
                                ) { onSelect(option) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsChoice(
    text: String,
    selected: Boolean,
    shape: Shape,
    radio: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val tone = if (selected) SettingsButtonTone.Primary else SettingsButtonTone.Quiet
    Row(
        modifier
            .heightIn(min = 48.dp)
            .settingsGlass(tone, shape, interaction)
            .selectable(selected, interaction, indication = null, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = if (radio) 14.dp else 2.dp, vertical = 8.dp),
        horizontalArrangement = if (radio) Arrangement.spacedBy(12.dp) else Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val content = settingsGlassContent(tone)
        if (radio) {
            RadioButton(
                selected = selected,
                onClick = null,
                colors = RadioButtonDefaults.colors(selectedColor = content, unselectedColor = content),
            )
        } else if (selected) {
            Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = content, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(2.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = content,
        )
    }
}

/** A flat panel with a fine outline, for grouped facts. */
@Composable
internal fun SettingsPanel(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(SettingsPanelCorner),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth().settingsPanelSurface(shape), content = content)
}

@Composable
private fun Modifier.settingsPanelSurface(shape: Shape): Modifier {
    val light = isLightGround()
    val ink = MaterialTheme.colorScheme.onSurface
    val fill = if (light) Color.White.copy(alpha = 0.85f) else ink.copy(alpha = 0.05f)
    val line = ink.copy(alpha = if (light) 0.12f else 0.10f)
    return clip(shape).background(fill).drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val path = Path().apply { addOutline(outline) }
        onDrawBehind { clipPath(path) { drawPath(path, line, style = Stroke(2.dp.toPx())) } }
    }
}

/** The hairline between two facts in a panel. */
@Composable
internal fun SettingsPanelRule() {
    HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f))
}

/** A panel holding one setting that is on or off; the whole panel is the switch. */
@Composable
internal fun SettingsSwitchRow(
    title: String,
    supporting: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .settingsPanelSurface(RoundedCornerShape(SettingsCorner))
            .toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange)
            .heightIn(min = 72.dp)
            .padding(start = 16.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp, fontWeight = FontWeight.Medium))
            Text(
                supporting,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        SettingsSwitchMark(checked)
    }
}

/** The square Glass switch. Display only; its row carries the state. */
@Composable
private fun SettingsSwitchMark(checked: Boolean) {
    val interaction = remember { MutableInteractionSource() }
    val tone = if (checked) SettingsButtonTone.Primary else SettingsButtonTone.Quiet
    Box(
        Modifier.size(52.dp, 32.dp).settingsGlass(tone, RoundedCornerShape(SettingsCorner), interaction).padding(horizontal = 4.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .size(24.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (checked) Color.White else MaterialTheme.colorScheme.outline),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = Color(0xFF2B4C9E), modifier = Modifier.size(14.dp))
            }
        }
    }
}

/**
 * The round Back button on a plain ground: the dark disc in the dark theme, and in the light theme
 * the white quiet face the light mockups use away from artwork.
 */
@Composable
internal fun SettingsBackButton(onBack: () -> Unit) {
    val icon = painterResource(R.drawable.ic_arrow_back)
    if (!isLightGround()) {
        ProgramScrimIconButton(icon, "Back", onBack)
        return
    }
    val ink = MaterialTheme.colorScheme.onSurface
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.85f))
            .border(1.dp, ink.copy(alpha = 0.12f), CircleShape)
            .clickable(role = Role.Button, onClick = onBack),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = "Back", tint = ink, modifier = Modifier.size(22.dp))
    }
}

/** The round Back button and the page's name under it. */
@Composable
internal fun SettingsPageHeader(title: String, onBack: () -> Unit, subtitle: String? = null) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        SettingsBackButton(onBack)
        Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 14.dp)) {
            ProgramScreenTitle(title)
            if (subtitle != null) {
                Text(
                    subtitle,
                    modifier = Modifier.padding(top = 2.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** The fixed area at the bottom of a page, for its action or a confirmation. */
@Composable
internal fun SettingsActionArea(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 20.dp), content = content)
    }
}

/** Cancel beside the confirming action; stacked, confirm above cancel, at large text. */
@Composable
internal fun SettingsConfirmButtons(
    confirmText: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    confirmEnabled: Boolean = true,
    cancelEnabled: Boolean = true,
) {
    val cancel: @Composable (Modifier) -> Unit = { modifier ->
        SettingsGlassButton("Cancel", onCancel, modifier, enabled = cancelEnabled)
    }
    val confirm: @Composable (Modifier) -> Unit = { modifier ->
        SettingsGlassButton(confirmText, onConfirm, modifier, SettingsButtonTone.Destructive, confirmEnabled)
    }
    if (isLargeText()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            confirm(Modifier.fillMaxWidth())
            cancel(Modifier.fillMaxWidth())
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            cancel(Modifier.weight(1f))
            confirm(Modifier.weight(1f))
        }
    }
}

/** A title in the serif face for a confirmation or a failure message. */
@Composable
internal fun SettingsMessageTitle(text: String, size: Int, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineSmall.copy(fontSize = size.sp, lineHeight = (size + 5).sp),
        maxLines = 4,
        overflow = TextOverflow.Ellipsis,
    )
}
