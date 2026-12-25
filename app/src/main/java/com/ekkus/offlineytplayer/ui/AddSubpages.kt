package com.ekkus.offlineytplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.R
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy

/**
 * The frame the Add subpages share: a fixed Back button and title, a list that may scroll
 * (ADR 0005, ADR 0008) and a fixed confirm action. Back keeps the previous choice.
 */
@Composable
private fun AddSubpage(
    title: String,
    videoTitle: String,
    backDescription: String,
    glow: Color,
    onBack: () -> Unit,
    footer: @Composable () -> Unit,
    list: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    BackHandler(onBack = onBack)
    HideNavigationWhileShown()
    Column(Modifier.fillMaxSize().videoGlow(glow, 0.28f)) {
        AddBackButton(backDescription, onBack, Modifier.padding(start = 16.dp, top = 12.dp))
        Column(Modifier.padding(start = AddSideMargin, end = AddSideMargin, top = if (isLargeText()) 4.dp else 14.dp)) {
            ProgramScreenTitle(title)
            // The video's name is context only, so it gives way to the list at the largest sizes.
            if (!isLargestText()) {
                Text(
                    SourceMetadataPolicy.title(SourceMetadataPolicy.diagnostic(videoTitle)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (isLargeText()) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 14.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            content = list,
        )
        footer()
    }
}

/** A row's own panel, drawn only while it is selected. */
@Composable
private fun Modifier.selectedPanel(selected: Boolean): Modifier {
    val shape = RoundedCornerShape(AddButtonCorner)
    if (!selected) return clip(shape)
    val light = isLightGround()
    val fill = if (light) MaterialTheme.colorScheme.surfaceContainerLowest
    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
    val line = if (light) MaterialTheme.colorScheme.outlineVariant
    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
    return clip(shape).background(fill).border(BorderStroke(1.dp, line), shape)
}

@Composable
private fun RowText(name: String, detail: String?, detailColor: Color, modifier: Modifier) {
    Column(modifier) {
        Text(
            name,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        if (detail != null) {
            Text(
                detail,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = detailColor,
            )
        }
    }
}

@Composable
private fun RadioRow(name: String, detail: String?, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectedPanel(selected)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        RowText(name, detail, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.weight(1f))
        val ring = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        Box(Modifier.size(22.dp).border(2.dp, ring, CircleShape), contentAlignment = Alignment.Center) {
            if (selected) Box(Modifier.size(12.dp).background(ring, CircleShape))
        }
    }
}

@Composable
private fun LanguageRow(choice: AudioLanguageChoice, track: SetupAudioTrack, onToggle: () -> Unit) {
    val checked = choice.isChecked(track)
    Row(
        Modifier
            .fillMaxWidth()
            .selectedPanel(checked)
            .toggleable(
                value = checked,
                enabled = choice.canToggle(track),
                role = Role.Checkbox,
                onValueChange = { onToggle() },
            )
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        RowText(
            choice.name(track),
            AddPresentation.audioTrackDetail(track, insideVideo = choice.unavailableReason != null),
            if (track.isOriginal) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
            Modifier.weight(1f),
        )
        val box = RoundedCornerShape(6.dp)
        // Teal is state (the locked original); blue is what was chosen. The icon tells them apart too.
        val fill = if (track.isOriginal) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
        val mark = if (track.isOriginal) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onPrimary
        Box(
            Modifier.size(24.dp).then(
                if (checked) Modifier.background(fill, box)
                else Modifier.border(1.5.dp, MaterialTheme.colorScheme.outline, box),
            ),
            contentAlignment = Alignment.Center,
        ) {
            when {
                !checked -> Unit
                track.isOriginal -> LockMark(mark)
                else -> Icon(
                    painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = mark,
                )
            }
        }
    }
}

/** A padlock, drawn here because it is the one mark the icon set bundled with the app lacks. */
@Composable
private fun LockMark(color: Color) {
    Canvas(Modifier.size(14.dp)) {
        val unit = size.width / 14f
        val stroke = Stroke(1.6f * unit, cap = StrokeCap.Round)
        drawRoundRect(color, Offset(2.5f * unit, 6f * unit), Size(9f * unit, 6.5f * unit), CornerRadius(1.5f * unit), stroke)
        val shackle = Path().apply {
            moveTo(4.5f * unit, 6f * unit)
            lineTo(4.5f * unit, 4f * unit)
            arcTo(Rect(4.5f * unit, 1.5f * unit, 9.5f * unit, 6.5f * unit), 180f, 180f, false)
            lineTo(9.5f * unit, 6f * unit)
        }
        drawPath(shackle, color, style = stroke)
    }
}

@Composable
internal fun AddLanguagesPage(
    setup: DownloadSetupState,
    glow: Color,
    onConfirm: (DownloadSetupState) -> Unit,
    onBack: () -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf(ArrayList(setup.selectedExtraAudioTrackIds)) }
    val choice = setup.audioLanguageChoice(draft)
    AddSubpage(
        title = "Audio languages",
        videoTitle = setup.title,
        backDescription = "Back to Add a video",
        glow = glow,
        onBack = onBack,
        footer = {
            AddSubpageFooter(
                note = choice.unavailableReason ?: AddPresentation.audioFooter(choice),
                confirmLabel = "Use these languages",
                enabled = choice.unavailableReason == null,
            ) { onConfirm(setup.withExtraAudioTracks(draft)) }
        },
    ) {
        items(choice.tracks, key = { it.trackId }) { track ->
            LanguageRow(choice, track) {
                draft = ArrayList(AudioLanguageSelectionPolicy.toggle(choice, track.trackId))
            }
        }
    }
}

@Composable
internal fun AddSubtitlesPage(
    setup: DownloadSetupState,
    glow: Color,
    onConfirm: (DownloadSetupState) -> Unit,
    onBack: () -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf(setup.selectedSubtitleTrackId) }
    val selectedLabel = setup.subtitleTrackIdsByLabel.entries.firstOrNull { it.value == draft }?.key
    AddSubpage(
        title = "Subtitles",
        videoTitle = setup.title,
        backDescription = "Back",
        glow = glow,
        onBack = onBack,
        footer = {
            AddSubpageFooter(
                note = "Subtitles add less than 1 MB.".takeIf { draft != null },
                confirmLabel = AddPresentation.subtitleConfirmLabel(selectedLabel),
                enabled = true,
            ) { onConfirm(setup.copy(selectedSubtitleTrackId = draft)) }
        },
    ) {
        item { RadioRow("No subtitles", null, draft == null) { draft = null } }
        items(setup.subtitleOptions) { label ->
            val trackId = setup.subtitleTrackIdsByLabel[label]
            val shown = AddWorkflowPolicy.displayLabel(label)
            val native = setup.subtitleLanguagesByLabel[label]?.let { AddPresentation.nativeLanguageName(it, shown) }
            RadioRow(shown, native, trackId != null && draft == trackId) { draft = trackId }
        }
    }
}

/** For more qualities than the Add screen's segments hold, and for the largest text sizes. */
@Composable
internal fun AddQualityPage(
    setup: DownloadSetupState,
    glow: Color,
    onConfirm: (DownloadSetupState) -> Unit,
    onBack: () -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf(setup.qualityLabel) }
    AddSubpage(
        title = "Quality",
        videoTitle = setup.title,
        backDescription = "Back",
        glow = glow,
        onBack = onBack,
        footer = {
            AddSubpageFooter(
                note = null,
                confirmLabel = "Use ${AddPresentation.qualityShortLabel(AddWorkflowPolicy.displayLabel(draft))}",
                enabled = true,
            ) { onConfirm(setupWithQuality(setup, draft)) }
        },
    ) {
        items(setup.qualityOptions) { quality ->
            val bytes = setupWithQuality(setup, quality).estimatedBytesWithExtraAudio()
            RadioRow(
                AddWorkflowPolicy.displayLabel(quality),
                bytes?.let { "About ${DisplayFormat.setupBytes(it)}" } ?: "Size unavailable",
                quality == draft,
            ) { draft = quality }
        }
    }
}
