package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.R
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetails
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.storedAudioLanguageName
import java.util.Locale

// Video details, a page for the viewer, with renaming and the removal confirmation.

/** The facts shown in panels. Quality and source come only from the repository's details. */
internal fun libraryFacts(row: LibraryRowModel, details: CoreLibraryDetails?): List<Pair<String, String>> = buildList {
    (details?.durationMs ?: row.durationMs)?.let { add("Length" to libraryLength(it)) }
    details?.let { add("Quality" to SourceMetadataPolicy.qualityLabel(it.qualityLabel)) }
    (row.totalBytes ?: details?.totalBytes)?.takeIf { it > 0L }?.let { add("Size on this phone" to DisplayFormat.bytes(it)) }
    setupProviderLabel(details?.provider)?.let { add("From" to it) }
}

/** The subtitle languages stored with the video, or "None". */
internal fun librarySubtitleNames(row: LibraryRowModel, locale: Locale = Locale.getDefault()): String =
    row.subtitleTracks
        .mapNotNull { storedAudioLanguageName(it.language, null, locale) }
        .distinct()
        .joinToString(", ")
        .ifEmpty { "None" }

/** The languages on the Audio languages row, or "Original" when its language is not recorded. */
internal fun libraryAudioSummary(row: LibraryRowModel): String =
    libraryLanguageNames(row).joinToString(", ").ifEmpty { "Original" }

/** A video's details. [message] reports loading, failures and the result of a change. */
@Composable
internal fun LibraryDetailsPage(
    row: LibraryRowModel,
    details: CoreLibraryDetails?,
    message: String?,
    onBack: () -> Unit,
    onPlay: (LocalPlaybackAsset) -> Unit,
    onAudioLanguages: () -> Unit,
    onRename: () -> Unit,
    onRemove: () -> Unit,
    onManage: () -> Unit,
) {
    val large = isLargeText()
    val largest = isLargestText()
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val heroHeight = (maxHeight * 0.4f).coerceIn(160.dp, 300.dp)
        Column(Modifier.fillMaxSize()) {
            when {
                largest -> {
                    LibraryPageBar("Back to library", onBack)
                    LibraryFocusTitle(row, Modifier.padding(horizontal = ScreenMargin))
                }
                large -> {
                    LibraryPageBar("Back to library", onBack)
                    LibraryThumbnailTitle(row)
                }
                else -> LibraryHero(row, heroHeight) {
                    LibraryBack("Back to library", onBack)
                    Text(
                        SourceMetadataPolicy.title(row.title),
                        modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                            .libraryFade(MaterialTheme.colorScheme.background, reach = 90.dp)
                            .padding(horizontal = ScreenMargin)
                            .semantics { heading() },
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 34.sp, lineHeight = 38.sp, letterSpacing = (-0.5).sp),
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            LibraryDetailsPlay(row, onPlay, Modifier.padding(start = ScreenMargin, end = ScreenMargin, top = if (large) 12.dp else 20.dp))
            message?.let { LibraryMessage(it) }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = ScreenMargin, end = ScreenMargin, top = if (large) 12.dp else 20.dp, bottom = 12.dp),
            ) {
                LibraryFactGrid(libraryFacts(row, details))
                Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    // Only a video whose original audio is its own file can hold other languages.
                    val languages = row.audioPath != null && LibraryPlaybackRoute.assetFor(row) != null
                    val count = if (languages) 2 else 1
                    if (languages) {
                        LibraryValueRow(
                            "Audio languages",
                            libraryAudioSummary(row),
                            joinedShape(0, count),
                            onAudioLanguages,
                            shortValue = AddPresentation.audioShortValue(
                                libraryLanguageNames(row).ifEmpty { listOf(libraryAudioSummary(row)) },
                            ),
                        )
                    }
                    LibraryValueRow("Subtitles", librarySubtitleNames(row), joinedShape(count - 1, count), null)
                }
            }
            val bottom = Modifier.fillMaxWidth().padding(start = ScreenMargin, end = ScreenMargin, top = 8.dp, bottom = 22.dp)
            if (largest) {
                Column(bottom) { LibraryValueRow("Rename or remove", "", joinedShape(0, 1), onManage) }
            } else {
                Row(bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProgramTextButton("Rename", onRename, GlassButtonTone.Quiet, Modifier.weight(1f), icon = R.drawable.ic_edit)
                    ProgramTextButton("Remove", onRemove, GlassButtonTone.Destructive, Modifier.weight(1f), icon = R.drawable.ic_delete)
                }
            }
        }
    }
}

@Composable
private fun LibraryDetailsPlay(row: LibraryRowModel, onPlay: (LocalPlaybackAsset) -> Unit, modifier: Modifier) {
    val asset = LibraryPlaybackRoute.assetFor(row)
    val resuming = row.resumePositionMs > 0 && (row.durationMs == null || row.resumePositionMs < row.durationMs)
    Column(modifier) {
        ProgramPrimaryButton(
            text = if (resuming) "Continue at ${DisplayFormat.duration(row.resumePositionMs)}" else "Play",
            icon = painterResource(R.drawable.ic_play_arrow_fill1),
            onClick = { asset?.let(onPlay) },
            modifier = Modifier.fillMaxWidth(),
            enabled = asset != null,
        )
        LibraryPlaybackRoute.unavailableReason(row)?.let {
            Text(
                it,
                modifier = Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** At the largest text sizes, the two changes that normally sit at the foot of the details. */
@Composable
internal fun LibraryManagePage(row: LibraryRowModel, onBack: () -> Unit, onRename: () -> Unit, onRemove: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        LibraryPageBar("Back to video details", onBack)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = ScreenMargin)) {
            LibraryFocusTitle(row)
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = ScreenMargin, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ProgramTextButton("Rename", onRename, GlassButtonTone.Quiet, Modifier.fillMaxWidth(), icon = R.drawable.ic_edit)
            ProgramTextButton("Remove", onRemove, GlassButtonTone.Destructive, Modifier.fillMaxWidth(), icon = R.drawable.ic_delete)
        }
    }
}

@Composable
internal fun LibraryRenamePage(
    row: LibraryRowModel,
    details: CoreLibraryDetails?,
    draft: String,
    message: String?,
    onDraftChange: (String) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    val large = isLargeText()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The keyboard takes much of the height, so the artwork gives way first.
        val heroHeight = when {
            maxHeight >= 600.dp -> 200.dp
            maxHeight >= 440.dp -> 110.dp
            else -> 0.dp
        }
        Column(Modifier.fillMaxSize()) {
            if (!large && heroHeight > 0.dp) {
                LibraryHero(row, heroHeight) {
                    LibraryFootFade(heroHeight * 0.5f)
                    LibraryBack("Back to video details", onCancel)
                }
            } else {
                LibraryPageBar("Back to video details", onCancel)
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = ScreenMargin, end = ScreenMargin, top = 12.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (large && !isLargestText()) LibraryThumbnail(row, Modifier.width(120.dp).height(68.dp))
                OutlinedTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Display title") },
                    textStyle = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (draft.isNotBlank()) onSave() }),
                    shape = MaterialTheme.shapes.medium,
                )
                if (!large) {
                    Text(
                        "Only the name shown in this app changes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                message?.let { LibraryMessage(it, inset = false) }
                LibraryButtonPair(
                    stacked = large,
                    cancelLabel = "Cancel rename",
                    onCancel = onCancel,
                    confirmLabel = "Save rename",
                    onConfirm = onSave,
                    confirmTone = GlassButtonTone.Primary,
                    confirmEnabled = draft.isNotBlank(),
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (!large) LibraryFactGrid(libraryFacts(row, details).filter { it.first != "From" }, Modifier.padding(top = 10.dp))
            }
        }
    }
}

/**
 * The removal confirmation: it takes over the action area at the bottom of the video's page.
 * At the largest text sizes it is its own page, the message scrolling over the fixed buttons.
 */
@Composable
internal fun LibraryRemovePage(
    row: LibraryRowModel,
    details: CoreLibraryDetails?,
    message: String?,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val large = isLargeText()
    val largest = isLargestText()
    val warning: @Composable ColumnScope.() -> Unit = {
        Text(
            "Remove this video?",
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall.copy(fontSize = if (large) 24.sp else 22.sp, lineHeight = 28.sp),
        )
        Text(
            libraryRemoveWarning(row),
            modifier = Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        message?.let { LibraryMessage(it, inset = false) }
    }
    val buttons: @Composable () -> Unit = {
        LibraryButtonPair(
            stacked = large,
            cancelLabel = "Cancel remove",
            onCancel = onCancel,
            confirmLabel = "Confirm remove",
            onConfirm = onConfirm,
            confirmTone = GlassButtonTone.Destructive,
        )
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val heroHeight = (maxHeight * 0.36f).coerceIn(150.dp, 300.dp)
        Column(Modifier.fillMaxSize()) {
            if (largest) {
                LibraryPageBar("Back to video details", onCancel)
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = ScreenMargin)) {
                    LibraryFocusTitle(row, Modifier.padding(bottom = 12.dp))
                    warning()
                }
            } else {
                if (large) {
                    LibraryPageBar("Back to video details", onCancel)
                } else {
                    LibraryHero(row, heroHeight) {
                        LibraryFootFade(heroHeight * 0.5f)
                        LibraryBack("Back to video details", onCancel)
                    }
                }
                // The confirmation has priority: what is above it scrolls in what is left.
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    if (large) {
                        LibraryThumbnailTitle(row)
                    } else {
                        LibraryFocusTitle(row, Modifier.padding(horizontal = ScreenMargin))
                        LibraryFactGrid(
                            libraryFacts(row, details).filter { it.first == "Length" || it.first == "Size on this phone" },
                            Modifier.padding(horizontal = ScreenMargin, vertical = 16.dp),
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(start = ScreenMargin, end = ScreenMargin, top = 16.dp, bottom = 20.dp),
            ) {
                if (!largest) {
                    warning()
                    androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
                }
                buttons()
            }
        }
    }
}

/** Cancel beside the confirming action, or under it at large text. */
@Composable
internal fun LibraryButtonPair(
    stacked: Boolean,
    cancelLabel: String,
    onCancel: () -> Unit,
    confirmLabel: String,
    onConfirm: () -> Unit,
    confirmTone: GlassButtonTone,
    modifier: Modifier = Modifier,
    confirmEnabled: Boolean = true,
) {
    if (stacked) {
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ProgramTextButton(confirmLabel, onConfirm, confirmTone, Modifier.fillMaxWidth(), enabled = confirmEnabled)
            ProgramTextButton(cancelLabel, onCancel, GlassButtonTone.Quiet, Modifier.fillMaxWidth())
        }
    } else {
        Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProgramTextButton(cancelLabel, onCancel, GlassButtonTone.Quiet, Modifier.weight(1f))
            ProgramTextButton(confirmLabel, onConfirm, confirmTone, Modifier.weight(1f), enabled = confirmEnabled)
        }
    }
}

/** The round back button over artwork or on the ground, below the status bar. */
@Composable
internal fun LibraryBack(description: String, onBack: () -> Unit) {
    ProgramScrimIconButton(
        icon = painterResource(R.drawable.ic_arrow_back),
        contentDescription = description,
        onClick = onBack,
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
            .padding(start = 16.dp, top = 12.dp),
    )
}

/** The back button on its own line, for pages without artwork behind it. */
@Composable
internal fun LibraryPageBar(description: String, onBack: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) { LibraryBack(description, onBack) }
}

/** The video's title on a page about it, two lines at most. */
@Composable
internal fun LibraryFocusTitle(row: LibraryRowModel, modifier: Modifier = Modifier) {
    val large = isLargeText()
    Text(
        SourceMetadataPolicy.title(row.title),
        modifier = modifier.semantics { heading() },
        style = MaterialTheme.typography.titleLarge.copy(
            fontSize = if (large) 26.sp else 34.sp,
            lineHeight = if (large) 30.sp else 38.sp,
        ),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/** At large text, the artwork shrinks to a thumbnail beside the title. */
@Composable
private fun LibraryThumbnailTitle(row: LibraryRowModel) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = ScreenMargin),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LibraryThumbnail(row, Modifier.width(96.dp).height(54.dp), corner = 8.dp)
        Text(
            SourceMetadataPolicy.title(row.title),
            modifier = Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, lineHeight = 26.sp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun LibraryMessage(text: String, inset: Boolean = true) {
    Text(
        text,
        modifier = Modifier.padding(start = if (inset) ScreenMargin else 0.dp, end = if (inset) ScreenMargin else 0.dp, top = 8.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 4,
        overflow = TextOverflow.Ellipsis,
    )
}
