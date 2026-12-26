package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.resilience.CorruptionRecoveryPolicy
import com.ekkus.offlineytplayer.R
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.DownloadSelectionOptions
import com.ekkus.offlineytplayer.coregateway.SourceAnalysisState
import com.ekkus.offlineytplayer.coregateway.SourceAnalysisUseCase
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The Add screen: link input, analysis and download (split from AppShell.kt). The pages it opens
// are in AddSubpages.kt.

/** Material 3 icon-button padding, narrowed so two icon buttons fit side by side at 320 dp. */
internal val IconButtonPadding = PaddingValues(start = 12.dp, top = 8.dp, end = 16.dp, bottom = 8.dp)

/** Under this height the analyzed video is drawn tighter, so it still fits without scrolling. */
private val CompactBodyHeight = 440.dp

/** The page the Add tab is showing. */
private enum class AddPage { Main, Quality, Languages, Subtitles }

@Composable
internal fun AddScreen(
    padding: PaddingValues,
    initialSharedUrl: String?,
    sourceGateway: AppSourceAnalysisGateway?,
    sourceGatewayStartupError: String?,
    downloadControlGateway: AppDownloadControlGateway?,
    settings: AppSettingsSnapshot,
    downloadSchedulerStarting: Boolean = false,
    /** True while the Library tab shows Recovery: nothing can be downloaded into it. */
    libraryUnopenable: Boolean = false,
) {
    val clipboard = LocalClipboardManager.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val sourceAnalysisUseCase = remember(sourceGateway) { sourceGateway?.let(::SourceAnalysisUseCase) }
    var url by rememberSaveable(initialSharedUrl) { mutableStateOf(initialSharedUrl.orEmpty()) }
    var setup by rememberSaveable(initialSharedUrl) { mutableStateOf<DownloadSetupState?>(null) }
    var page by rememberSaveable { mutableStateOf(AddPage.Main) }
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

    // Typing, clearing and pasting all replace the link and drop any earlier analysis.
    fun replaceLink(newUrl: String) {
        url = newUrl
        cancelSupersededAnalysis()
        setup = null
        page = AddPage.Main
        status = null
    }

    fun pasteFromClipboard() {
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
    }

    fun analyze() {
        val useCase = sourceAnalysisUseCase
        if (useCase == null) {
            status = sourceGatewayStartupError ?: "Video source resolver is not ready. Try reopening the app."
            statusIsError = true
            return
        }
        cancelSupersededAnalysis()
        val started = useCase.begin(url)
        if (started !is SourceAnalysisState.Loading) {
            status = sourceAnalysisStatusMessage(started)
            statusIsError = true
            setup = null
            return
        }
        // The keyboard would cover the size line, Download and the navigation bar.
        focus.clearFocus()
        keyboard?.hide()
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
            setup = downloadSetupFor(resolved.analysis, settings.defaultQuality, settings.subtitleDefault)
            status = null
        }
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
                            extraAudioTrackIds = setupState.audioLanguageChoice().selectedTrackIds,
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

    fun requestDownload(setupState: DownloadSetupState) {
        if (scheduling) return
        if (libraryUnopenable) {
            status = CorruptionRecoveryPolicy.SeeLibraryTab
            statusIsError = true
            return
        }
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

    val artwork = rememberSetupThumbnail(setup?.thumbnailUrl)
    val glow = rememberSetupGlow(artwork.bitmap)

    LaunchedEffect(awaitingScheduler, downloadControlGateway, downloadSchedulerStarting, libraryUnopenable) {
        val pending = awaitingScheduler ?: return@LaunchedEffect
        if (libraryUnopenable) {
            awaitingScheduler = null
            scheduling = false
            status = CorruptionRecoveryPolicy.SeeLibraryTab
            statusIsError = true
            return@LaunchedEffect
        }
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

    val activeSetup = setup
    if (activeSetup != null && page != AddPage.Main) {
        val apply = { applied: DownloadSetupState ->
            setup = applied
            page = AddPage.Main
        }
        val back = { page = AddPage.Main }
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (page) {
                AddPage.Quality -> AddQualityPage(activeSetup, glow, apply, back)
                AddPage.Languages -> AddLanguagesPage(activeSetup, glow, apply, back)
                AddPage.Subtitles -> AddSubtitlesPage(activeSetup, glow, apply, back)
                AddPage.Main -> Unit
            }
        }
        return
    }

    val large = isLargeText()
    val largest = isLargestText()
    Column(Modifier.fillMaxSize().padding(padding).videoGlow(glow, if (activeSetup != null) 0.36f else 0.28f)) {
        // ADR 0005: the title and the Download action stay fixed; what is between them fits, and
        // scrolls only when text is too large for it to.
        Column(Modifier.padding(start = AddSideMargin, end = AddSideMargin, top = if (large) 8.dp else 14.dp)) {
            ProgramScreenTitle("Add a video")
            if (activeSetup == null && !large) {
                Text(
                    "Paste a link, pick a quality, watch offline.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val compact = maxHeight < CompactBodyHeight
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = AddSideMargin, end = AddSideMargin, top = if (compact) 10.dp else 16.dp, bottom = 8.dp),
            ) {
                if (sourceGateway == null && sourceGatewayStartupError != null && status != sourceGatewayStartupError) {
                    AddMessage(sourceGatewayStartupError, isError = true, modifier = Modifier.padding(bottom = 10.dp))
                }
                AddLinkField(
                    url = url,
                    onUrlChange = { replaceLink(it) },
                    isError = statusIsError && status != null && activeSetup == null,
                    enabled = !scheduling,
                    onAnalyze = { if (AddWorkflowPolicy.canAnalyze(url, analyzing, scheduling)) analyze() },
                )
                if (activeSetup == null) {
                    status?.let { AddMessage(it, statusIsError, Modifier.padding(top = 10.dp)) }
                    AddLinkActions(
                        onPaste = { pasteFromClipboard() },
                        onAnalyze = { analyze() },
                        pasteEnabled = !scheduling,
                        analyzeEnabled = AddWorkflowPolicy.canAnalyze(url, analyzing, scheduling),
                        analyzing = analyzing,
                        stacked = largest,
                        modifier = Modifier.padding(top = 20.dp),
                    )
                    if (status == null && !large) {
                        Text(
                            "Supports YouTube video links and direct links to .mp4, .m4v, .webm, .m4a or .mp3 files. Playlists and channel pages are not supported.",
                            modifier = Modifier.padding(top = 16.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    AddSetupContent(
                        setup = activeSetup,
                        artwork = artwork,
                        glow = glow,
                        compact = compact,
                        enabled = !scheduling,
                        onSetupChange = { setup = it },
                        onQuality = { page = AddPage.Quality },
                        onLanguages = { page = AddPage.Languages },
                        onSubtitles = { page = AddPage.Subtitles },
                    )
                }
            }
        }
        if (activeSetup != null) {
            Column(
                Modifier.fillMaxWidth().padding(start = AddSideMargin, end = AddSideMargin, bottom = if (large) 10.dp else 18.dp),
            ) {
                status?.let { AddMessage(it, statusIsError, Modifier.padding(bottom = 8.dp), centered = true) }
                Text(
                    AddPresentation.sizeLine(activeSetup.estimatedSizeLabel, settings.wifiOnlyDownloads),
                    modifier = Modifier.fillMaxWidth().padding(bottom = if (large) 8.dp else 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                AddMainButton(
                    "Download",
                    onClick = { requestDownload(activeSetup) },
                    icon = R.drawable.ic_download,
                    enabled = !scheduling && activeSetup.readyForDownload &&
                        !activeSetup.selectedQualityChoiceId.isNullOrBlank(),
                )
            }
        }
    }
}

/** A line about what just happened; a failure carries the error color and icon. */
@Composable
private fun AddMessage(text: String, isError: Boolean, modifier: Modifier = Modifier, centered: Boolean = false) {
    val color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, if (centered) Alignment.CenterHorizontally else Alignment.Start),
    ) {
        if (isError) {
            Icon(
                painterResource(R.drawable.ic_error),
                contentDescription = null,
                modifier = Modifier.padding(top = 2.dp).size(16.dp),
                tint = color,
            )
        }
        Text(
            text,
            modifier = Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.bodyMedium,
            color = color,
            textAlign = if (centered) TextAlign.Center else null,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The link field. */
@Composable
private fun AddLinkField(
    url: String,
    onUrlChange: (String) -> Unit,
    isError: Boolean,
    enabled: Boolean,
    onAnalyze: () -> Unit,
) {
    val light = isLightGround()
    val shape = RoundedCornerShape(AddButtonCorner)
    val ground = if (light) {
        MaterialTheme.colorScheme.surfaceContainerLowest
    } else {
        MaterialTheme.colorScheme.background.copy(alpha = 0.5f)
    }
    val line = when {
        isError -> MaterialTheme.colorScheme.error
        light -> MaterialTheme.colorScheme.outline
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    }
    val style = MaterialTheme.typography.bodyLarge.copy(
        fontSize = 15.sp,
        color = MaterialTheme.colorScheme.onBackground,
    )
    BasicTextField(
        value = url,
        onValueChange = onUrlChange,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Video link" },
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { onAnalyze() }),
        textStyle = style,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
    ) { field ->
        Row(
            Modifier
                .heightIn(min = 52.dp)
                .background(ground, shape)
                .border(if (isError) 1.5.dp else 1.dp, line, shape)
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_link),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Box(Modifier.weight(1f)) {
                if (url.isEmpty()) {
                    Text("Video link", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                field()
            }
            if (url.isNotEmpty()) {
                IconButton(onClick = { onUrlChange("") }, enabled = enabled) {
                    Icon(
                        painterResource(R.drawable.ic_close),
                        contentDescription = "Clear link",
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/** Paste and Analyze: side by side, or one above the other at the largest text sizes. */
@Composable
private fun AddLinkActions(
    onPaste: () -> Unit,
    onAnalyze: () -> Unit,
    pasteEnabled: Boolean,
    analyzeEnabled: Boolean,
    analyzing: Boolean,
    stacked: Boolean,
    modifier: Modifier = Modifier,
) {
    val paste: @Composable (Modifier) -> Unit = { buttonModifier ->
        AddGlassButton(onPaste, buttonModifier, enabled = pasteEnabled, contentPadding = IconButtonPadding) {
            Icon(painterResource(R.drawable.ic_content_paste), contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            AddButtonText("Paste", strong = false)
        }
    }
    val analyze: @Composable (Modifier) -> Unit = { buttonModifier ->
        AddGlassButton(onAnalyze, buttonModifier, primary = true, enabled = analyzeEnabled) {
            if (analyzing) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                Spacer(Modifier.width(8.dp))
                AddButtonText("Analyzing…")
            } else {
                AddButtonText("Analyze")
            }
        }
    }
    if (stacked) {
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            paste(Modifier.fillMaxWidth())
            analyze(Modifier.fillMaxWidth())
        }
    } else {
        // Larger text does not fit Paste's share of a narrow screen: it then takes the width its
        // label needs, and Analyze the rest.
        val enlarged = LocalDensity.current.fontScale > 1f
        Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            paste(if (enlarged) Modifier else Modifier.weight(1f))
            analyze(Modifier.weight(if (enlarged) 1f else 1.6f))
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
