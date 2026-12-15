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

// The Add screen: link input, analysis and download (split from AppShell.kt).

/** Material 3 icon-button padding, narrowed so two icon buttons fit side by side at 320 dp. */
internal val IconButtonPadding = PaddingValues(start = 12.dp, top = 8.dp, end = 16.dp, bottom = 8.dp)

private val TrailingIconButtonPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 12.dp, bottom = 8.dp)

private val AddFieldRadius = 16.dp

private const val HowItWorksMaxFontScale = 1.15f

/** Label + spacing + 44 dp step circle + label, with a little slack. */
private val HowItWorksMinHeight = 108.dp

/**
 * Empty-state guide for the Add screen: three steps, centred in the leftover height.
 * It is guidance only, so it is omitted rather than clipped when the leftover height
 * (status bar, wrapped help text, font scale) cannot hold all of it.
 */
@Composable
private fun AddHowItWorks(modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        if (maxHeight >= HowItWorksMinHeight) AddHowItWorksContent()
    }
}

@Composable
private fun AddHowItWorksContent() {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("How it works", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            AddHowItWorksStep(R.drawable.ic_link, "Copy a link")
            AddHowItWorksStep(R.drawable.ic_tune, "Pick quality")
            AddHowItWorksStep(R.drawable.ic_video_library, "Watch offline")
        }
    }
}

@Composable
private fun AddHowItWorksStep(@DrawableRes icon: Int, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(icon),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun AddScreen(
    padding: PaddingValues,
    initialSharedUrl: String?,
    sourceGateway: AppSourceAnalysisGateway?,
    sourceGatewayStartupError: String?,
    downloadControlGateway: AppDownloadControlGateway?,
    settings: AppSettingsSnapshot,
    downloadSchedulerStarting: Boolean = false,
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val sourceAnalysisUseCase = remember(sourceGateway) { sourceGateway?.let(::SourceAnalysisUseCase) }
    var url by rememberSaveable(initialSharedUrl) { mutableStateOf(initialSharedUrl.orEmpty()) }
    var setup by rememberSaveable(initialSharedUrl) { mutableStateOf<DownloadSetupState?>(null) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var analyzing by remember { mutableStateOf(false) }
    // A Download tap made before startup published the scheduler; run it once it arrives.
    // Saved, so leaving Add (or recreating the activity) does not drop the tap.
    var awaitingScheduler by rememberSaveable { mutableStateOf<DownloadSetupState?>(null) }
    var scheduling by remember { mutableStateOf(awaitingScheduler != null) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var statusIsError by rememberSaveable { mutableStateOf(false) }
    var analysisJob by remember { mutableStateOf<Job?>(null) }

    fun cancelSupersededAnalysis() {
        sourceAnalysisUseCase?.cancelActive()
        analysisJob?.cancel()
        analysisJob = null
        analyzing = false
    }

    DisposableEffect(sourceAnalysisUseCase) {
        onDispose {
            sourceAnalysisUseCase?.cancelActive()
            analysisJob?.cancel()
        }
    }

    if (advanced) {
        val activeSetup = setup
        if (activeSetup != null) {
            AdvancedDownloadOptions(
                padding,
                activeSetup,
                { appliedSetup ->
                    setup = appliedSetup
                    advanced = false
                    status = "Download options applied."
                    statusIsError = false
                },
            ) { advanced = false }
            return
        }
    }

    Column(
        Modifier.fillMaxSize().padding(padding).padding(MidnightTransit.ScreenSpacing),
        verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
    ) {
        // ADR 0005: the subtitle, settings pill and how-it-works guide only decorate an
        // empty Add screen. Once a video is analyzed they would starve the setup card (and
        // its fixed Download action) of height on the compact portrait profile.
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "Add a video",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "Paste a link, pick a quality, watch offline.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (sourceGateway == null && sourceGatewayStartupError != null) {
            Text(sourceGatewayStartupError, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        val errorStatus = status?.takeIf { statusIsError }
        val supportingText: (@Composable () -> Unit)? = when {
            errorStatus != null -> {
                {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(painterResource(R.drawable.ic_error), contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(errorStatus)
                    }
                }
            }
            setup == null -> {
                { Text("Supports YouTube video links and direct links to .mp4, .m4v, .webm, .m4a or .mp3 files. Playlists and channel pages are not supported.") }
            }
            else -> null
        }
        OutlinedTextField(
            value = url,
            onValueChange = {
                url = it
                cancelSupersededAnalysis()
                setup = null
                status = null
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Video URL") },
            leadingIcon = { Icon(painterResource(R.drawable.ic_link), contentDescription = null) },
            trailingIcon = if (url.isNotEmpty()) {
                {
                    IconButton(
                        onClick = {
                            url = ""
                            cancelSupersededAnalysis()
                            setup = null
                            status = null
                        },
                        enabled = !scheduling,
                    ) {
                        Icon(painterResource(R.drawable.ic_close), contentDescription = "Clear link")
                    }
                }
            } else {
                null
            },
            supportingText = supportingText,
            isError = errorStatus != null,
            singleLine = true,
            shape = RoundedCornerShape(AddFieldRadius),
            enabled = !scheduling,
        )
        if (setup == null) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
            ) {
                FilledTonalButton(
                    onClick = {
                        val pasted = AddWorkflowPolicy.boundedClipboardText(clipboard.getText()?.text)
                        val acceptedText = pasted.acceptedText
                        if (acceptedText == null) {
                            status = pasted.statusMessage
                            statusIsError = true
                        } else {
                            cancelSupersededAnalysis()
                            url = acceptedText
                            setup = null
                            status = pasted.statusMessage
                            statusIsError = false
                        }
                    },
                    enabled = !scheduling,
                    modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                    contentPadding = IconButtonPadding,
                ) {
                    Icon(painterResource(R.drawable.ic_content_paste), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Paste")
                }
                Button(
                    onClick = {
                        val useCase = sourceAnalysisUseCase
                        if (useCase == null) {
                            status = sourceGatewayStartupError ?: "Video source resolver is not ready. Try reopening the app."
                            statusIsError = true
                            return@Button
                        }
                        cancelSupersededAnalysis()
                        val started = useCase.begin(url)
                        if (started !is SourceAnalysisState.Loading) {
                            status = sourceAnalysisStatusMessage(started)
                            statusIsError = true
                            setup = null
                            return@Button
                        }
                        analyzing = true
                        setup = null
                        status = "Resolving source…"
                        statusIsError = false
                        analysisJob = scope.launch {
                            val resolved = withContext(Dispatchers.IO) {
                                useCase.analyzeBlocking(started.ticket)
                            }
                            if (resolved is SourceAnalysisState.Superseded) return@launch
                            analyzing = false
                            analysisJob = null
                            if (resolved !is SourceAnalysisState.Resolved) {
                                status = sourceAnalysisStatusMessage(resolved)
                                statusIsError = true
                                return@launch
                            }
                            val analysis = resolved.analysis
                            val qualityLabels = AddWorkflowPolicy.qualityLabels(
                                analysis.qualityOptions.map { it.label },
                                analysis.qualityLabel,
                            )
                            val preferredQualityLabel = AddWorkflowPolicy.preferredQualityLabel(
                                qualityLabels,
                                settings.defaultQuality,
                                analysis.qualityLabel,
                            )
                            val keyedQuality = qualityLabels.zip(analysis.qualityOptions)
                            val qualityChoiceIdsByLabel =
                                keyedQuality.associate { (label, option) -> label to option.choiceId }
                            val qualityEstimatedBytesByLabel =
                                keyedQuality.associate { (label, option) -> label to option.estimatedBytes }
                            val qualitySeparateAudioByLabel =
                                keyedQuality.associate { (label, option) -> label to option.separateAudio }
                            val subtitleLabels = AddWorkflowPolicy.selectionKeys(
                                analysis.subtitleOptions.map { option ->
                                    sourceSubtitleLabel(option.label, option.language, option.autoGenerated)
                                },
                            )
                            val subtitleTrackIdsByLabel =
                                subtitleLabels.zip(analysis.subtitleOptions).associate { (label, option) ->
                                    label to option.trackId
                                }
                            val audioLabels =
                                AddWorkflowPolicy.selectionKeys(analysis.audioOptions.map { it.label })
                            val audioFormatIdsByLabel =
                                audioLabels.zip(analysis.audioOptions).associate { (label, option) ->
                                    label to option.formatId
                                }
                            val preferredSubtitleTrackId =
                                if (settings.subtitleDefault == "None") null
                                else analysis.subtitleOptions.firstOrNull { !it.autoGenerated }?.trackId
                                    ?: analysis.subtitleOptions.firstOrNull()?.trackId
                            setup = DownloadSetupState(
                                sourceUrl = analysis.sourceUrl,
                                title = analysis.title,
                                durationLabel = analysis.durationMs?.let(DisplayFormat::duration)
                                    ?: UnknownDurationLabel,
                                qualityLabel = preferredQualityLabel,
                                estimatedSizeLabel = qualityEstimatedBytesByLabel[preferredQualityLabel]
                                    ?.let(DisplayFormat::setupBytes) ?: "Size unavailable",
                                // A resolver with no executable quality/format choice
                                // must not expose an enabled action that only fails on enqueue.
                                readyForDownload = !qualityChoiceIdsByLabel[preferredQualityLabel].isNullOrBlank(),
                                thumbnailUrl = analysis.thumbnailUrl,
                                sourceProvider = analysis.sourceProvider,
                                sourceMediaId = analysis.sourceMediaId,
                                qualityOptions = qualityLabels,
                                subtitleOptions = subtitleTrackIdsByLabel.keys.toList(),
                                audioOptions = audioFormatIdsByLabel.keys.toList(),
                                containerOptions = analysis.containerOptions,
                                qualityChoiceIdsByLabel = qualityChoiceIdsByLabel,
                                qualityEstimatedBytesByLabel = qualityEstimatedBytesByLabel,
                                qualitySeparateAudioByLabel = qualitySeparateAudioByLabel,
                                subtitleTrackIdsByLabel = subtitleTrackIdsByLabel,
                                audioFormatIdsByLabel = audioFormatIdsByLabel,
                                selectedQualityChoiceId = qualityChoiceIdsByLabel[preferredQualityLabel],
                                selectedSubtitleTrackId = preferredSubtitleTrackId,
                                selectedAudioFormatId = null,
                            )
                            status = null
                        }
                    },
                    enabled = AddWorkflowPolicy.canAnalyze(url, analyzing, scheduling),
                    modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                    contentPadding = TrailingIconButtonPadding,
                ) {
                    if (analyzing) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                        Spacer(Modifier.width(8.dp))
                        Text("Analyzing…")
                    } else {
                        Text("Analyze")
                        Spacer(Modifier.width(8.dp))
                        Icon(painterResource(R.drawable.ic_arrow_forward), contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        if (setup == null) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_wifi),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        "Settings: ${AddWorkflowPolicy.downloadSettingsSummary(settings.wifiOnlyDownloads, settings.maxConcurrentDownloads)}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }
        status?.takeUnless { statusIsError }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (setup == null && LocalDensity.current.fontScale <= HowItWorksMaxFontScale) {
            AddHowItWorks(Modifier.weight(1f))
        }
        fun startDownload(gateway: AppDownloadControlGateway, setupState: DownloadSetupState) {
            scheduling = true
            statusIsError = false
            status =
                "Scheduling ${AddWorkflowPolicy.displayLabel(setupState.qualityLabel)} download with ${AddWorkflowPolicy.downloadSettingsSummary(settings.wifiOnlyDownloads, settings.maxConcurrentDownloads)}…"
            val jobId = setupState.sourceUrl
            scope.launch {
                val result = try {
                    withContext(Dispatchers.IO) {
                        gateway.enqueue(
                            jobId,
                            DownloadSelectionOptions(
                                qualityChoiceId = setupState.selectedQualityChoiceId,
                                subtitleTrackId = setupState.selectedSubtitleTrackId,
                                audioFormatId = setupState.selectedAudioFormatId,
                            ),
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    scheduling = false
                    status = AddWorkflowPolicy.SchedulerUnavailableMessage
                    statusIsError = true
                    return@launch
                }
                scheduling = false
                result.error?.let {
                    val notice = AddWorkflowPolicy.existingDownloadNotice(it.message)
                    status = notice?.message ?: SourceMetadataPolicy.diagnostic(it.message)
                    statusIsError = notice?.isError ?: true
                    return@launch
                }
                statusIsError = result.value != true
                status = if (result.value == true) {
                    "Download scheduled for ${AddWorkflowPolicy.displayLabel(setupState.qualityLabel)} with ${AddWorkflowPolicy.downloadSettingsSummary(settings.wifiOnlyDownloads, settings.maxConcurrentDownloads)}."
                } else {
                    "Download was not queued."
                }
            }
        }
        LaunchedEffect(awaitingScheduler, downloadControlGateway, downloadSchedulerStarting) {
            val pending = awaitingScheduler ?: return@LaunchedEffect
            when (AddWorkflowPolicy.schedulerAvailability(downloadControlGateway != null, downloadSchedulerStarting)) {
                DownloadSchedulerAvailability.Starting -> Unit
                DownloadSchedulerAvailability.Ready -> {
                    awaitingScheduler = null
                    scheduling = false
                    startDownload(downloadControlGateway!!, pending)
                }
                DownloadSchedulerAvailability.Unavailable -> {
                    awaitingScheduler = null
                    scheduling = false
                    status = AddWorkflowPolicy.SchedulerUnavailableMessage
                    statusIsError = true
                }
            }
        }
        setup?.let { setupState ->
            DownloadSetupPreview(
                setupState,
                settings,
                { setup = it },
                { advanced = true },
                scheduling,
            ) {
                if (scheduling) return@DownloadSetupPreview
                val gateway = downloadControlGateway
                when (AddWorkflowPolicy.schedulerAvailability(gateway != null, downloadSchedulerStarting)) {
                    DownloadSchedulerAvailability.Ready -> startDownload(gateway!!, setupState)
                    DownloadSchedulerAvailability.Starting -> {
                        awaitingScheduler = setupState
                        scheduling = true
                        statusIsError = false
                        status = AddWorkflowPolicy.SchedulerStartingMessage
                    }
                    DownloadSchedulerAvailability.Unavailable -> {
                        status = AddWorkflowPolicy.SchedulerUnavailableMessage
                        statusIsError = true
                    }
                }
            }
        }
    }
}

internal fun sourceAnalysisStatusMessage(state: SourceAnalysisState): String = when (state) {
    SourceAnalysisState.Idle -> "Source resolver is idle."
    is SourceAnalysisState.Loading -> "Resolving source…"
    is SourceAnalysisState.Resolved -> ""
    is SourceAnalysisState.Unsupported -> state.message
    is SourceAnalysisState.NetworkFailure -> state.error.message
    is SourceAnalysisState.SourceChanged -> state.error.message
    is SourceAnalysisState.Failed -> state.error.message
    is SourceAnalysisState.Superseded -> "Source analysis was superseded."
}
