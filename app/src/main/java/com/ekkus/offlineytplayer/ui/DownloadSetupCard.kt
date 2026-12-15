package com.ekkus.offlineytplayer.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryDetailsGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.DownloadSelectionOptions
import com.ekkus.offlineytplayer.coregateway.SourceAnalysisState
import com.ekkus.offlineytplayer.coregateway.SourceAnalysisUseCase
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.settings.AppSettingsMutation
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import com.ekkus.offlineytplayer.settings.AppearanceSetting
import com.ekkus.offlineytplayer.settings.LibraryLayoutSetting
import com.ekkus.offlineytplayer.settings.ManagedCleanup
import com.ekkus.offlineytplayer.settings.ManagedStorageOperations
import com.ekkus.offlineytplayer.settings.ManagedStorageSummary
import com.ekkus.offlineytplayer.settings.StorageSettingsManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import androidx.annotation.DrawableRes
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import com.ekkus.offlineytplayer.R
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ElevatedCard
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.Surface
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.height
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.IconButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role

// The Add screen's download setup card: preview, quality and options, thumbnail (split from AppShell.kt).

private val SetupCardRadius = 28.dp

private val SetupThumbnailMaxHeight = 186.dp

/** Smallest thumbnail worth drawing; below this the card drops it for the inline badge. */
private val SetupThumbnailMinHeight = 110.dp

private const val SetupVisibleQualityChoices = 4

internal const val UnknownDurationLabel = "Unknown duration"

/** Decimal units, matching the Library ("412 MB"); tiny sizes stay in plain bytes. */
internal fun setupProviderLabel(provider: String?): String? {
    // Check for blank first: the diagnostic redactor turns blank input into "Unknown error".
    val clean = provider?.takeIf { it.isNotBlank() }?.let(SourceMetadataPolicy::diagnostic)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        clean.equals("youtube", ignoreCase = true) -> "YouTube"
        clean.equals("direct-link", ignoreCase = true) -> "Direct link"
        else -> clean.replaceFirstChar { it.uppercase() }
    }
}

/** At most [SetupVisibleQualityChoices] quality choices fit a 320 dp segmented row; the rest live on the options page. */
internal fun visibleQualityChoices(options: List<String>, selected: String): List<String> {
    if (options.size <= SetupVisibleQualityChoices) return options
    val head = options.take(SetupVisibleQualityChoices)
    return if (selected in head || selected !in options) head else head.dropLast(1) + selected
}

@Composable
internal fun ColumnScope.DownloadSetupPreview(
    setup: DownloadSetupState,
    settings: AppSettingsSnapshot,
    onSetupChange: (DownloadSetupState) -> Unit,
    onOptions: () -> Unit,
    isScheduling: Boolean,
    onDownload: () -> Unit,
) {
    // ADR 0005: the card is the only flexible region; the size line and Download stay fixed.
    Box(Modifier.fillMaxWidth().weight(1f)) {
        SetupPreviewCard(setup, onSetupChange, onOptions, isScheduling)
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (setup.estimatedSizeLabel == "Size unavailable") setup.estimatedSizeLabel else "About ${setup.estimatedSizeLabel}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            AddWorkflowPolicy.downloadSettingsSummary(settings.wifiOnlyDownloads, settings.maxConcurrentDownloads),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    Button(
        onClick = onDownload,
        enabled = !isScheduling && setup.readyForDownload && !setup.selectedQualityChoiceId.isNullOrBlank(),
        modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 56.dp),
    ) {
        Icon(painterResource(R.drawable.ic_download), contentDescription = null, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Text("Download", style = MaterialTheme.typography.titleMedium)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SetupPreviewCard(
    setup: DownloadSetupState,
    onSetupChange: (DownloadSetupState) -> Unit,
    onOptions: () -> Unit,
    isScheduling: Boolean,
    modifier: Modifier = Modifier,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // ADR 0005: measured, not estimated. The details render in full unless they really do not
        // fit the height this card is given; only then do they switch (once) to the compact form.
        // The thumbnail only takes height that is left over, and only when that is enough to read.
        var compact by remember(maxHeight, fontScale, setup.title, setup.subtitleOptions.isEmpty()) { mutableStateOf(false) }
        // Whether the last measure pass fitted the thumbnail: the readiness badge then sits on it.
        var thumbnailShown by remember(maxHeight, fontScale, setup.title, setup.subtitleOptions.isEmpty()) { mutableStateOf(false) }
        Surface(
            shape = RoundedCornerShape(SetupCardRadius),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Layout(
                content = {
                    if (!compact) {
                        Box(Modifier.layoutId(SetupCardThumbnailId)) {
                            SetupThumbnail(setup.thumbnailUrl, Modifier.fillMaxSize())
                            if (thumbnailShown && setup.readyForDownload) {
                                ReadyToDownloadBadge(Modifier.align(Alignment.TopStart).padding(10.dp))
                            }
                            // An unknown length is already stated under the title; don't repeat it on the picture.
                            if (setup.durationLabel != UnknownDurationLabel) {
                                DurationBadge(setup.durationLabel, Modifier.align(Alignment.BottomEnd).padding(10.dp))
                            }
                        }
                    }
                    Column(Modifier.layoutId(SetupCardDetailsId).padding(16.dp)) {
                        SetupCardDetails(setup, compact, inlineBadge = !thumbnailShown, onSetupChange, onOptions, isScheduling)
                    }
                },
            ) { measurables, constraints ->
                val width = constraints.maxWidth
                val details = measurables.first { it.layoutId == SetupCardDetailsId }
                    .measure(Constraints(minWidth = width, maxWidth = width))
                if (!compact && details.height > constraints.maxHeight) compact = true
                val room = constraints.maxHeight - details.height
                val thumbnailCap = minOf(SetupThumbnailMaxHeight.roundToPx(), width * 9 / 16)
                val thumbnail = measurables.firstOrNull { it.layoutId == SetupCardThumbnailId }
                    ?.takeIf { room >= SetupThumbnailMinHeight.roundToPx() }
                    ?.measure(Constraints.fixed(width, minOf(room, thumbnailCap)))
                val thumbnailHeight = thumbnail?.height ?: 0
                if ((thumbnail != null) != thumbnailShown) thumbnailShown = thumbnail != null
                layout(width, minOf(thumbnailHeight + details.height, constraints.maxHeight)) {
                    thumbnail?.place(0, 0)
                    details.place(0, thumbnailHeight)
                }
            }
        }
    }
}

private const val SetupCardThumbnailId = "setup-thumbnail"

private const val SetupCardDetailsId = "setup-details"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.SetupCardDetails(
    setup: DownloadSetupState,
    compact: Boolean,
    inlineBadge: Boolean,
    onSetupChange: (DownloadSetupState) -> Unit,
    onOptions: () -> Unit,
    isScheduling: Boolean,
) {
    if (!compact && inlineBadge && setup.readyForDownload) {
        ReadyToDownloadBadge(Modifier.padding(bottom = 8.dp))
    }
    Text(
        SourceMetadataPolicy.title(SourceMetadataPolicy.diagnostic(setup.title)),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        maxLines = if (compact) 1 else 2,
        overflow = TextOverflow.Ellipsis,
    )
    if (!compact) {
        Text(
            listOfNotNull(setupProviderLabel(setup.sourceProvider), setup.durationLabel).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // On compact screens the readiness badge takes the section label's place in
        // this row, which the Options button already makes touch-target tall.
        if (compact && setup.readyForDownload) {
            ReadyToDownloadBadge()
        } else {
            Text(
                "QUALITY",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.4.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(
            onClick = onOptions,
            enabled = !isScheduling,
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) {
            Icon(painterResource(R.drawable.ic_tune), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Options")
        }
    }
    val choices = visibleQualityChoices(setup.qualityOptions, setup.qualityLabel)
    // On narrow phones four segments leave no room for "1080p" beside the check mark: the
    // check is dropped (the fill still marks the selection) and the padding tightened.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val segmentWidth = maxWidth / choices.size.coerceAtLeast(1)
        val showCheck = segmentWidth >= 80.dp
        val segmentPadding = if (segmentWidth >= 72.dp) SegmentedButtonDefaults.ContentPadding else PaddingValues(horizontal = 4.dp)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            choices.forEachIndexed { index, quality ->
                SegmentedButton(
                    selected = quality == setup.qualityLabel,
                    onClick = {
                        onSetupChange(
                            setupWithQuality(setup, quality).copy(
                                selectedAudioFormatId = if (setup.qualitySeparateAudioByLabel[quality] == true) {
                                    setup.selectedAudioFormatId
                                } else {
                                    null
                                },
                            ),
                        )
                    },
                    shape = SegmentedButtonDefaults.itemShape(index, choices.size),
                    enabled = !isScheduling,
                    modifier = Modifier.sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                    contentPadding = segmentPadding,
                    icon = { if (showCheck) SegmentedButtonDefaults.Icon(quality == setup.qualityLabel) },
                    label = {
                        val full = AddWorkflowPolicy.displayLabel(quality)
                        val short = if (full.equals("Audio only", ignoreCase = true)) "Audio" else full
                        Text(
                            short,
                            modifier = if (short != full) Modifier.semantics { contentDescription = full } else Modifier,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }
    }
    if (setup.subtitleOptions.isNotEmpty()) {
        val selectedLabel = setup.subtitleTrackIdsByLabel.entries
            .firstOrNull { it.value == setup.selectedSubtitleTrackId }?.key
        val subtitlesOn = setup.selectedSubtitleTrackId != null
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_subtitles),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(Modifier.weight(1f)) {
                Text("Subtitles", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    selectedLabel?.let(AddWorkflowPolicy::displayLabel)
                        ?: if (subtitlesOn) "On" else "Off",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(
                checked = subtitlesOn,
                onCheckedChange = { on ->
                    val trackId = if (on) {
                        setup.subtitleTrackIdsByLabel[setup.subtitleOptions.first()]
                    } else {
                        null
                    }
                    onSetupChange(setup.copy(selectedSubtitleTrackId = trackId))
                },
                enabled = !isScheduling,
            )
        }
    }
}

@Composable
private fun ReadyToDownloadBadge(modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = modifier,
    ) {
        Row(
            Modifier.padding(start = 8.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(14.dp))
            Text("Ready to download", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun DurationBadge(label: String, modifier: Modifier = Modifier) {
    Text(
        label,
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = Color.White,
    )
}

@Composable
internal fun AdvancedDownloadOptions(
    padding: PaddingValues,
    setup: DownloadSetupState,
    onApply: (DownloadSetupState) -> Unit,
    onBack: () -> Unit,
) {
    var edited by remember(setup) { mutableStateOf(setup) }
    val requiresSeparateAudio = edited.qualitySeparateAudioByLabel[edited.qualityLabel] == true
    // ADR 0005: the header (Back) and the primary Apply action stay fixed;
    // only the provider-reported choice list, which can be arbitrarily long,
    // scrolls in the bounded region between them.
    Column(
        Modifier.fillMaxSize().padding(padding).padding(MidnightTransit.ScreenSpacing),
        verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Download options")
            OutlinedButton(
                onClick = onBack,
                modifier = Modifier.sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
            ) { Text("Back") }
        }
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
        ) {
            SettingValue("Quality choices", AddWorkflowPolicy.displaySummary(edited.qualityOptions, edited.qualityLabel))
            edited.qualityOptions.forEach { quality ->
                OutlinedButton(
                    onClick = {
                        edited = setupWithQuality(edited, quality).copy(
                            selectedAudioFormatId = if (edited.qualitySeparateAudioByLabel[quality] == true) {
                                edited.selectedAudioFormatId
                            } else {
                                null
                            },
                        )
                    },
                    modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                ) { Text("Select ${AddWorkflowPolicy.displayLabel(quality)}") }
            }

            SettingValue(
                "Audio choices",
                if (requiresSeparateAudio) {
                    AddWorkflowPolicy.displaySummary(edited.audioOptions, "Automatic compatible audio")
                } else {
                    "Embedded in selected format"
                },
            )
            if (requiresSeparateAudio && edited.audioOptions.size > 1) {
                OutlinedButton(
                    onClick = { edited = edited.copy(selectedAudioFormatId = null) },
                    modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                ) { Text("Select automatic audio") }
                edited.audioOptions.forEach { label ->
                    OutlinedButton(
                        onClick = {
                            edited = edited.copy(
                                selectedAudioFormatId = edited.audioFormatIdsByLabel[label],
                            )
                        },
                        modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                    ) { Text("Select ${AddWorkflowPolicy.displayLabel(label)}") }
                }
            }

            SettingValue(
                "Subtitle tracks",
                AddWorkflowPolicy.displaySummary(edited.subtitleOptions, "None reported by source"),
            )
            OutlinedButton(
                onClick = { edited = edited.copy(selectedSubtitleTrackId = null) },
                modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
            ) { Text("Select no subtitles") }
            edited.subtitleOptions.forEach { label ->
                OutlinedButton(
                    onClick = {
                        edited = edited.copy(
                            selectedSubtitleTrackId = edited.subtitleTrackIdsByLabel[label],
                        )
                    },
                    modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                ) { Text("Select ${AddWorkflowPolicy.displayLabel(label)}") }
            }

            SettingValue(
                "Container paths",
                AddWorkflowPolicy.displaySummary(edited.containerOptions, "No compatible container"),
            )
            Text("Container follows the selected source quality; conversion and mux-only paths are not offered.")
            val sourceIdentity = listOfNotNull(edited.sourceProvider, edited.sourceMediaId)
                .takeIf { it.isNotEmpty() }
                ?.joinToString(" / ")
            Text(
                "Source: ${SourceMetadataPolicy.diagnostic(sourceIdentity ?: edited.sourceUrl)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Canonical URL: ${SourceMetadataPolicy.diagnostic(edited.sourceUrl)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Button(
            onClick = { onApply(edited) },
            modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
        ) { Text("Apply options") }
    }
}

/**
 * Fills its parent with the real setup thumbnail when one decodes, otherwise a tinted
 * gradient placeholder (the tint is decorative, so it is the one hard-coded colour here).
 */
@Composable
private fun SetupThumbnail(thumbnailUrl: String?, modifier: Modifier = Modifier) {
    val accepted = SetupThumbnailPolicy.acceptedUrl(thumbnailUrl)
    val bitmap by produceState<android.graphics.Bitmap?>(null, accepted) {
        value = if (accepted == null) null else withContext(Dispatchers.IO) {
            loadBoundedSetupThumbnail(accepted)
        }
    }
    val loaded = bitmap
    if (loaded == null) {
        BoxWithConstraints(
            modifier.background(SetupPlaceholderBase).semantics { contentDescription = "Preview unavailable" },
        ) {
            val w = constraints.maxWidth.toFloat()
            val h = constraints.maxHeight.toFloat()
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(
                        listOf(SetupPlaceholderGlowA, Color.Transparent),
                        center = Offset(w * 0.3f, h * 0.35f),
                        radius = maxOf(w, h) * 0.5f,
                    ),
                ),
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(
                        listOf(SetupPlaceholderGlowB, Color.Transparent),
                        center = Offset(w * 0.8f, h * 0.75f),
                        radius = maxOf(w, h) * 0.45f,
                    ),
                ),
            )
        }
    } else {
        Image(
            bitmap = loaded.asImageBitmap(),
            contentDescription = "Video thumbnail",
            modifier = modifier,
            contentScale = ContentScale.Crop,
        )
    }
}

private val SetupPlaceholderBase = Color(0xFF2A3550)

private val SetupPlaceholderGlowA = Color(0xFF5B76B5)

private val SetupPlaceholderGlowB = Color(0xFF276F68)

private fun loadBoundedSetupThumbnail(url: String): android.graphics.Bitmap? = runCatching {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.instanceFollowRedirects = false
    connection.connectTimeout = SetupThumbnailPolicy.ConnectTimeoutMs
    connection.readTimeout = SetupThumbnailPolicy.ReadTimeoutMs
    connection.requestMethod = "GET"
    try {
        connection.connect()
        if (connection.responseCode !in 200..299) return@runCatching null
        val declared = connection.contentLengthLong
        if (declared > SetupThumbnailPolicy.MaxBytes) return@runCatching null
        val bytes = connection.inputStream.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                if (output.size() + read > SetupThumbnailPolicy.MaxBytes) return@runCatching null
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        }
        decodeBoundedSetupThumbnail(bytes)
    } finally {
        connection.disconnect()
    }
}.getOrNull()

/** Reject decoded-image bombs before allocating pixel memory. HTTP byte limits alone are insufficient. */
internal fun decodeBoundedSetupThumbnail(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (!SetupThumbnailDecodePolicy.acceptsDimensions(bounds.outWidth, bounds.outHeight)) return null

    val bitmap = BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 },
    ) ?: return null
    if (!SetupThumbnailDecodePolicy.acceptsDimensions(bitmap.width, bitmap.height)) {
        bitmap.recycle()
        return null
    }
    return bitmap
}

internal fun sourceSubtitleLabel(label: String?, language: String, autoGenerated: Boolean): String {
    val base = label?.takeIf { it.isNotBlank() } ?: language
    return if (autoGenerated) "$base (auto)" else base
}

internal fun setupWithQuality(setup: DownloadSetupState, qualityLabel: String): DownloadSetupState = setup.copy(
    qualityLabel = qualityLabel,
    estimatedSizeLabel = setup.qualityEstimatedBytesByLabel[qualityLabel]?.let(DisplayFormat::setupBytes) ?: "Size unavailable",
    selectedQualityChoiceId = AddWorkflowPolicy.selectedQuality(setup.qualityChoiceIdsByLabel, qualityLabel).choiceId,
    readyForDownload = AddWorkflowPolicy.selectedQuality(setup.qualityChoiceIdsByLabel, qualityLabel).readyForDownload,
)
