package com.ekkus.offlineytplayer.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.R
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryDetailsGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetails
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.export.AudioExportFormat
import com.ekkus.offlineytplayer.export.AudioExportOffer
import com.ekkus.offlineytplayer.export.AudioExportPlan
import com.ekkus.offlineytplayer.export.AudioExportProgress
import com.ekkus.offlineytplayer.export.AudioExporter
import com.ekkus.offlineytplayer.export.exportFileName
import com.ekkus.offlineytplayer.export.exportMimeType
import com.ekkus.offlineytplayer.export.originalExportExtension
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.LocalPlaybackPolicy
import com.ekkus.offlineytplayer.resilience.CorruptionRecoveryPolicy
import com.ekkus.offlineytplayer.settings.AppSettingsMutation
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import com.ekkus.offlineytplayer.settings.LibraryLayoutSetting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The Library screen: the featured video, the grid and list, and the pages opened from them.

internal object LibraryPlaybackRoute {
    fun assetFor(row: LibraryRowModel): LocalPlaybackAsset? = playbackAssetCandidate(row)?.let { candidate ->
        runCatching { LocalPlaybackPolicy.validate(candidate) }.getOrNull()
    }

    fun unavailableReason(row: LibraryRowModel): String? {
        if (!row.completed) return "Download is not complete yet."
        val candidate = playbackAssetCandidate(row) ?: return "Completed item is missing a local video asset."
        val error = runCatching { LocalPlaybackPolicy.validate(candidate) }.exceptionOrNull() ?: return null
        val message = error.message?.takeIf { it.isNotBlank() } ?: return "Local playback asset is unavailable."
        return "Local playback asset is unavailable: $message"
    }

    private fun playbackAssetCandidate(row: LibraryRowModel): LocalPlaybackAsset? {
        if (!row.completed) return null
        val videoPath = row.videoPath?.takeIf { it.isNotBlank() } ?: return null
        return LocalPlaybackAsset(
            videoPath = videoPath,
            audioPath = row.audioPath,
            title = row.title,
            startPositionMs = row.resumePositionMs,
            subtitleTracks = row.subtitleTracks,
            itemId = row.id,
            storedAudio = row.storedAudio,
            audioOnly = row.audioOnly,
        )
    }
}

/** Longer than the Library's reload interval (AppStateRefresher). */
private const val LibraryReloadSettleMs = 2_500L

/** The page open over the Library list. */
private enum class LibraryPage { Details, Manage, Rename, Remove, Audio, Subtitles, Export }

/** Everything [AudioExporter] needs for the export the system file picker is about to run. */
private data class PendingAudioExport(
    val asset: LocalPlaybackAsset,
    val offer: AudioExportOffer,
    val format: AudioExportFormat,
    val fileName: String,
    val sourcePath: String,
)

@Composable
internal fun LibraryScreen(
    onAdd: () -> Unit,
    onPlay: (LocalPlaybackAsset) -> Unit,
    state: LibraryScreenState = LibraryScreenState.Unavailable("Library repository is not connected yet; no empty-library claim is being made."),
    settings: AppSettingsSnapshot = AppSettingsSnapshot(),
    onUpdateSettings: (AppSettingsMutation.() -> Unit) -> Unit,
    detailsGatewayProvider: () -> AppLibraryDetailsGateway? = { null },
    mutationGatewayProvider: () -> AppLibraryMutationGateway? = { null },
    libraryRootPath: String? = null,
    onQueryChanged: (String) -> Unit,
    downloadControlGateway: AppDownloadControlGateway? = null,
    sourceAnalysisGateway: AppSourceAnalysisGateway? = null,
    /** True while a page about one video is open, which hides the bottom navigation. */
    onSubpageChanged: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val audioChanges = remember { AudioLanguageChanges.of(context) }
    val audioResults by audioChanges.log.changes.collectAsState()
    val audioReplacements by audioChanges.log.replacements.collectAsState()
    val subtitleChanges = remember { SubtitleChanges.of() }
    val subtitleResults by subtitleChanges.changes.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    // Only a tap on Search takes the keyboard; a restored screen does not.
    var focusSearch by remember { mutableStateOf(false) }
    val layout = if (settings.libraryLayout == LibraryLayoutSetting.Grid) LibraryLayout.Grid else LibraryLayout.List
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var openedId by rememberSaveable { mutableStateOf<String?>(null) }
    var page by rememberSaveable { mutableStateOf(LibraryPage.Details) }
    var selectedDetails by remember { mutableStateOf<CoreLibraryDetails?>(null) }
    var detailsRequestGeneration by remember { mutableStateOf(0L) }
    var renameTitle by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(query) { onQueryChanged(query) }
    val isReady = state is LibraryScreenState.Ready
    val readyRows = (state as? LibraryScreenState.Ready)?.rows.orEmpty()
    // A repository refresh can change metadata while preserving the same item IDs.
    // Invalidate loaded details and pending gateway callbacks on any row-content change.
    val repositoryToken = remember(isReady, readyRows) { Any() }
    val currentRepositoryToken by rememberUpdatedState(repositoryToken)
    val opened = openedId?.let { id -> readyRows.firstOrNull { it.id == id } }
    val visibleItems = readyRows.filter { it.matchesLibraryQuery(query) }

    fun loadDetails(row: LibraryRowModel, announce: Boolean, keepShown: Boolean = false) {
        detailsRequestGeneration += 1
        val requestGeneration = detailsRequestGeneration
        // Discard metadata from any previously selected row.
        if (!keepShown || selectedDetails?.itemId != row.id) selectedDetails = null
        val unavailable = "Library details are unavailable for ${SourceMetadataPolicy.title(row.title)}."
        val gateway = detailsGatewayProvider()
        if (gateway == null) {
            // A summary row is not authoritative repository details.
            // Never present cached preview text as successful detail retrieval.
            message = unavailable
            return
        }
        if (announce) message = "Loading details for ${SourceMetadataPolicy.title(row.title)}…"
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) { gateway.getDetails(row.id) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (requestGeneration == detailsRequestGeneration &&
                    repositoryToken === currentRepositoryToken) {
                    message = unavailable
                }
                return@launch
            }
            if (requestGeneration != detailsRequestGeneration ||
                repositoryToken !== currentRepositoryToken) return@launch
            val details = result.value?.takeIf { it.itemId == row.id }
            val failure = result.error?.let { "Library details failed: ${SourceMetadataPolicy.diagnostic(it.message)}" }
                ?: unavailable.takeIf { details == null }
            selectedDetails = details.takeIf { result.error == null }
            if (failure != null) message = failure else if (announce) message = null
        }
    }

    fun openDetails(row: LibraryRowModel) {
        openedId = row.id
        page = LibraryPage.Details
        loadDetails(row, announce = true)
    }

    fun closePage() {
        detailsRequestGeneration += 1
        selectedDetails = null
        openedId = null
        page = LibraryPage.Details
        message = null
    }

    fun showDetails() {
        page = LibraryPage.Details
        message = null
    }

    // Audio export (ADR 0009): the picker, the job and the progress the page shows.
    // The job lives with this screen; leaving the Library tab cancels it (v1 scope).
    var pendingAudioExport by remember { mutableStateOf<PendingAudioExport?>(null) }
    var exportRun by remember { mutableStateOf<AudioExportRun?>(null) }
    var exportJob by remember { mutableStateOf<Job?>(null) }

    fun beginAudioExport(pending: PendingAudioExport, destination: Uri) {
        exportRun = AudioExportRun(pending.format, pending.fileName, null, SystemClock.elapsedRealtime())
        exportJob = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val onProgress: (AudioExportProgress) -> Unit = { progress ->
                        exportRun = exportRun?.copy(progress = progress)
                    }
                    when (pending.format) {
                        AudioExportFormat.Mp3 -> AudioExporter.exportMp3(
                            context, pending.asset, pending.offer, destination, onProgress,
                        )
                        AudioExportFormat.Original -> AudioExporter.exportOriginal(
                            context, pending.sourcePath, destination, onProgress,
                        )
                    }
                }
                exportRun = null
                showDetails()
                message = "Saved ${pending.fileName}."
            } catch (cancelled: CancellationException) {
                exportRun = null
                message = "Audio export cancelled."
            } catch (error: Exception) {
                exportRun = null
                message = "Audio export failed: ${SourceMetadataPolicy.diagnostic(error.message ?: error.toString())}"
            } finally {
                exportJob = null
            }
        }
    }

    fun cancelAudioExport() {
        exportJob?.cancel()
    }

    val audioExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val pending = pendingAudioExport
        pendingAudioExport = null
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.data
        if (pending == null || uri == null) message = "Audio export needs a save location."
        else beginAudioExport(pending, uri)
    }

    fun startAudioExport(row: LibraryRowModel) {
        val asset = LibraryPlaybackRoute.assetFor(row)
        if (asset == null) {
            message = LibraryPlaybackRoute.unavailableReason(row) ?: "Audio export is unavailable."
            return
        }
        val offer = AudioExportPlan.offerFor(asset)
        if (offer is AudioExportOffer.Unavailable) {
            message = offer.reason
            return
        }
        message = null
        page = LibraryPage.Export
    }

    fun startAudioExportPicker(format: AudioExportFormat) {
        val row = opened ?: return
        val asset = LibraryPlaybackRoute.assetFor(row) ?: return
        val offer = AudioExportPlan.offerFor(asset)
        if (offer is AudioExportOffer.Unavailable) {
            message = offer.reason
            page = LibraryPage.Details
            return
        }
        val sourcePath = when (offer) {
            is AudioExportOffer.Mp3AndOriginal -> offer.target.sourcePath
            is AudioExportOffer.Mp3Only -> offer.target.sourcePath
            is AudioExportOffer.Unavailable -> error("unreachable: guarded above")
        }
        val extension =
            if (format == AudioExportFormat.Mp3) "mp3" else originalExportExtension(sourcePath)
        val fileName = exportFileName(SourceMetadataPolicy.title(row.title), extension)
        pendingAudioExport = PendingAudioExport(asset, offer, format, fileName, sourcePath)
        audioExportLauncher.launch(
            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = exportMimeType(extension)
                putExtra(Intent.EXTRA_TITLE, fileName)
            },
        )
    }

    LaunchedEffect(repositoryToken) {
        // The Audio languages page stays through a refresh, and through the first load after
        // recreation: its own changes refresh the Library, and it checks its draft against the rows.
        val row = openedId?.let { id -> readyRows.firstOrNull { it.id == id } }
        // The Subtitles page stays for the same reason.
        val keepAudio = (page == LibraryPage.Audio || page == LibraryPage.Subtitles) && (!isReady || row != null)
        // A running export keeps its page; if the row is gone the export is cancelled below.
        val keepExport = page == LibraryPage.Export && exportRun != null && (!isReady || row != null)
        // Confirmations and drafts never outlive the data they were shown for.
        if (!keepAudio && !keepExport) page = LibraryPage.Details
        renameTitle = ""
        message = null
        if (!keepAudio && !keepExport) selectedDetails = null
        if (exportRun != null && page != LibraryPage.Export) cancelAudioExport()
        if (isReady) {
            if (row != null) loadDetails(row, announce = false, keepShown = keepAudio) else openedId = null
        }
    }

    // The stored languages and their downloads decide what became of each change: at once when
    // they change, and again a little after a change is made, when a reload has had time to see it.
    val latestRows by rememberUpdatedState(readyRows)
    fun reconcileAudioChanges() =
        latestRows.forEach { row -> row.audioInventory?.let { audioChanges.log.reconcile(row.id, it) } }
    LaunchedEffect(readyRows) { reconcileAudioChanges() }
    // What Downloads and the stored files now show supersedes what was asked for.
    LaunchedEffect(readyRows, subtitleResults) {
        latestRows.forEach { row -> row.subtitleInventory?.let { subtitleChanges.reconcile(row.id, it) } }
    }
    LaunchedEffect(audioResults) {
        delay(LibraryReloadSettleMs)
        reconcileAudioChanges()
    }

    fun saveRename(row: LibraryRowModel) {
        val gateway = mutationGatewayProvider()
        if (gateway == null) {
            message = "Library rename is unavailable."
        } else {
            scope.launch {
                val result = try {
                    withContext(Dispatchers.IO) { gateway.renameDisplayTitle(row.id, renameTitle) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    message = "Library rename is unavailable."
                    return@launch
                }
                if (repositoryToken !== currentRepositoryToken) return@launch
                val renamed = result.error?.let { "Rename failed: ${SourceMetadataPolicy.diagnostic(it.message)}" }
                    ?: result.value?.let { "Renamed to ${SourceMetadataPolicy.title(it)}." }
                    ?: "Rename did not change the item."
                if (result.error == null && result.value != null) {
                    page = LibraryPage.Details
                    renameTitle = ""
                    // A successful rename invalidates the previous repository
                    // details snapshot and any in-flight pre-rename lookup.
                    loadDetails(row, announce = false)
                }
                message = renamed
            }
        }
    }

    fun confirmRemove(row: LibraryRowModel) {
        val gateway = mutationGatewayProvider()
        val root = libraryRootPath
        if (gateway == null || root == null) {
            message = "Library removal is unavailable."
        } else {
            scope.launch {
                val result = try {
                    withContext(Dispatchers.IO) {
                        gateway.removeLibraryItem(root, row.id, confirmed = true)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    message = "Library removal is unavailable."
                    return@launch
                }
                if (repositoryToken !== currentRepositoryToken) return@launch
                val removed = result.error?.let { "Remove failed: ${SourceMetadataPolicy.diagnostic(it.message)}" }
                    ?: if (result.value == true) "Removed ${SourceMetadataPolicy.title(row.title)} and its owned local assets." else "Remove did not change the item."
                if (result.error == null && result.value == true) {
                    audioChanges.log.forget(row.id)
                    subtitleChanges.forget(row.id)
                    // The deleted row must not leave its page open, nor may an earlier
                    // in-flight lookup resurrect removed metadata.
                    closePage()
                }
                message = removed
            }
        }
    }

    val subpage = opened != null
    val currentOnSubpageChanged by rememberUpdatedState(onSubpageChanged)
    LaunchedEffect(subpage) { currentOnSubpageChanged(subpage) }
    DisposableEffect(Unit) { onDispose { currentOnSubpageChanged(false) } }

    if (opened != null) {
        val details = selectedDetails?.takeIf { it.itemId == opened.id }
        val startRename = { renameTitle = SourceMetadataPolicy.title(opened.title); message = null; page = LibraryPage.Rename }
        val startRemove = { message = null; page = LibraryPage.Remove }
        BackHandler {
            when {
                page == LibraryPage.Details -> closePage()
                page == LibraryPage.Export && exportRun != null -> cancelAudioExport()
                else -> showDetails()
            }
        }
        when (page) {
            LibraryPage.Details -> LibraryDetailsPage(
                row = opened,
                details = details,
                message = message ?: (
                    audioChangeNotices(
                        audioResults.filter { it.itemId == opened.id },
                        audioReplacements.filter { it.itemId == opened.id },
                        opened.audioInventory,
                    ) +
                        subtitleChangeNotices(subtitleResults.filter { it.itemId == opened.id })
                    )
                    .takeIf { it.isNotEmpty() }?.joinToString(" "),
                onBack = { closePage() },
                onPlay = onPlay,
                onAudioLanguages = { message = null; page = LibraryPage.Audio },
                onSubtitles = { message = null; page = LibraryPage.Subtitles },
                onSaveAudio = { startAudioExport(opened) },
                onRename = startRename,
                onRemove = startRemove,
                onManage = { message = null; page = LibraryPage.Manage },
            )
            LibraryPage.Manage -> LibraryManagePage(opened, onBack = { showDetails() }, onRename = startRename, onRemove = startRemove)
            LibraryPage.Export -> {
                val exportOffer = LibraryPlaybackRoute.assetFor(opened)?.let(AudioExportPlan::offerFor)
                LibraryExportPage(
                    row = opened,
                    offer = exportOffer ?: AudioExportOffer.Unavailable("This video's audio is unavailable."),
                    run = exportRun,
                    message = message,
                    onBack = { showDetails() },
                    onChooseMp3 = { startAudioExportPicker(AudioExportFormat.Mp3) },
                    onChooseOriginal = { startAudioExportPicker(AudioExportFormat.Original) },
                    onCancel = { cancelAudioExport() },
                )
            }
            LibraryPage.Rename -> LibraryRenamePage(
                row = opened,
                details = details,
                draft = renameTitle,
                message = message,
                onDraftChange = { renameTitle = it },
                onCancel = { renameTitle = ""; showDetails() },
                onSave = { saveRename(opened) },
            )
            LibraryPage.Remove -> LibraryRemovePage(
                row = opened,
                details = details,
                message = message,
                onCancel = { showDetails() },
                onConfirm = { confirmRemove(opened) },
            )
            LibraryPage.Audio -> LibraryAudioPage(
                row = opened,
                details = details,
                sourceGateway = sourceAnalysisGateway,
                downloadGateway = downloadControlGateway,
                mutationGateway = mutationGatewayProvider,
                libraryRootPath = libraryRootPath,
                changes = audioChanges,
                onBack = { showDetails() },
            )
            LibraryPage.Subtitles -> LibrarySubtitlesPage(
                row = opened,
                details = details,
                sourceGateway = sourceAnalysisGateway,
                downloadGateway = downloadControlGateway,
                mutationGateway = mutationGatewayProvider,
                libraryRootPath = libraryRootPath,
                changes = subtitleChanges,
                onBack = { showDetails() },
            )
        }
        return
    }

    val largest = isLargestText()
    val hasRows = isReady && readyRows.isNotEmpty()
    // The repository may already be filtered by the query, so a search that matches nothing
    // must keep its field, or the query could not be cleared.
    val canSearch = isReady && (hasRows || searchOpen || query.isNotBlank())
    val showSearch = canSearch && (searchOpen || query.isNotBlank())
    // Searching shows every match in the list, so nothing leads the screen then.
    val featured = if (isReady && !showSearch) readyRows.featuredCandidate() else null
    val topInset = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))

    fun closeSearch() {
        query = ""
        searchOpen = false
    }
    BackHandler(enabled = showSearch) { closeSearch() }

    val buttons: @Composable (Boolean) -> Unit = { onArtwork ->
        LibraryHeaderButtons(
            onArtwork = onArtwork,
            onSearch = if (canSearch && !showSearch) {
                { searchOpen = true; focusSearch = true }
            } else {
                null
            },
            // At the largest sizes both layouts are the same text list, so there is nothing to switch.
            layout = layout.takeIf { hasRows && !largest },
            onToggleLayout = {
                onUpdateSettings {
                    libraryLayout = if (settings.libraryLayout == LibraryLayoutSetting.List) {
                        LibraryLayoutSetting.Grid
                    } else {
                        LibraryLayoutSetting.List
                    }
                }
            },
        )
    }

    if (featured != null && !largest) {
        // The featured video fills the top; only the other videos scroll, under it.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val inset = libraryTopInset()
            val heroHeight = (maxHeight * 0.62f - inset).coerceIn(300.dp, 478.dp).coerceAtMost(maxHeight - inset)
            Column(Modifier.fillMaxSize()) {
                LibraryHero(featured, heroHeight) {
                    Row(
                        Modifier.fillMaxWidth().then(topInset).padding(start = ScreenMargin, end = 16.dp, top = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LibraryTitle("Library", Modifier.weight(1f), color = Color.White)
                        buttons(true)
                    }
                    LibraryFeaturedText(
                        featured,
                        onPlay,
                        { openDetails(it) },
                        Modifier.align(Alignment.BottomStart).fillMaxWidth()
                            .libraryFade(MaterialTheme.colorScheme.background)
                            .padding(horizontal = ScreenMargin),
                    )
                }
                message?.let { LibraryMessage(it) }
                LibraryItems(
                    layout,
                    visibleItems.filter { it.id != featured.id },
                    { openDetails(it) },
                    Modifier.weight(1f),
                    topPadding = 30.dp,
                )
            }
        }
        return
    }

    Column(Modifier.fillMaxSize().then(topInset)) {
        Column(Modifier.fillMaxWidth().padding(start = ScreenMargin, end = 16.dp, top = if (largest) 10.dp else 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LibraryTitle("Library", Modifier.weight(1f))
                buttons(false)
            }
            // Under the whole row, so the buttons never squeeze it onto a second line.
            if (hasRows && !largest && visibleItems.isNotEmpty()) {
                Text(
                    libraryCountLabel(visibleItems, searching = query.isNotBlank()),
                    modifier = Modifier.padding(top = 2.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (showSearch) {
            LibrarySearchField(
                query,
                { query = it },
                onClose = { closeSearch() },
                requestFocus = focusSearch,
                onFocusRequested = { focusSearch = false },
            )
        }
        message?.let { LibraryMessage(it) }
        when (state) {
            LibraryScreenState.Loading -> LibraryStatusPage("Loading library repository state…", onAdd)
            is LibraryScreenState.Unavailable -> LibraryStatusPage(SourceMetadataPolicy.diagnostic(state.reason), onAdd)
            is LibraryScreenState.Failed -> {
                val recovery = CorruptionRecoveryPolicy.startupCondition(state.message, state.temporary)
                    ?.let(CorruptionRecoveryPolicy::uiState)
                if (recovery == null) {
                    LibraryStatusPage("Library repository failed: ${SourceMetadataPolicy.diagnostic(state.message)}", onAdd)
                } else {
                    ProgramRecoveryStatus(recovery, SourceMetadataPolicy.diagnostic(state.message))
                }
            }
            is LibraryScreenState.Ready -> {
                if (visibleItems.isEmpty()) {
                    LibraryEmptyState(searching = query.isNotBlank(), onAdd = onAdd)
                } else {
                    // Reached with a featured video only at the largest text sizes, where the
                    // whole body scrolls and the featured video leads it.
                    LibraryItems(
                        layout,
                        visibleItems.filter { it.id != featured?.id },
                        { openDetails(it) },
                        Modifier.weight(1f),
                        topPadding = if (largest) 8.dp else 18.dp,
                        header = featured?.let { item ->
                            {
                                Column(Modifier.padding(bottom = 8.dp)) {
                                    LibraryThumbnail(item, Modifier.fillMaxWidth().height(120.dp).libraryOpensDetails(item) { openDetails(it) })
                                    LibraryFeaturedText(item, onPlay, { openDetails(it) }, Modifier.padding(top = 8.dp))
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

/** Grid or list, and search: round buttons, dark over artwork and quiet on the ground. */
@Composable
private fun LibraryHeaderButtons(
    onArtwork: Boolean,
    onSearch: (() -> Unit)?,
    layout: LibraryLayout?,
    onToggleLayout: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        @Composable
        fun round(icon: Int, description: String, onClick: () -> Unit) {
            if (onArtwork) {
                ProgramScrimIconButton(painterResource(icon), description, onClick)
            } else {
                IconButton(onClick = onClick, modifier = Modifier.size(MidnightTransit.MinimumTouchTarget)) {
                    Icon(painterResource(icon), contentDescription = description)
                }
            }
        }
        layout?.let {
            round(
                if (it == LibraryLayout.List) R.drawable.ic_grid_view else R.drawable.ic_view_list,
                if (it == LibraryLayout.List) "Show as grid" else "Show as list",
                onToggleLayout,
            )
        }
        onSearch?.let { round(R.drawable.ic_search, "Search your library", it) }
    }
}

@Composable
private fun LibrarySearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    requestFocus: Boolean,
    onFocusRequested: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(requestFocus) {
        if (requestFocus) {
            focus.requestFocus()
            onFocusRequested()
        }
    }
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth().padding(start = ScreenMargin, end = ScreenMargin, top = 8.dp).focusRequester(focus),
        placeholder = { Text("Search your library", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
        trailingIcon = {
            IconButton(onClick = onClose) {
                Icon(painterResource(R.drawable.ic_close), contentDescription = "Close search")
            }
        },
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
    )
}

@Composable
private fun AddVideoButton(onAdd: () -> Unit, modifier: Modifier = Modifier) {
    ProgramTextButton("Add video", onAdd, GlassButtonTone.Primary, modifier, minHeight = 54.dp)
}

/**
 * A Library with nothing to list: [content] in the middle with "Add video" under it. At the
 * largest text sizes the content scrolls and the button is fixed above the navigation.
 */
@Composable
private fun ColumnScope.LibraryStatePage(onAdd: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    if (isLargestText()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenMargin, vertical = 12.dp),
            content = content,
        )
        AddVideoButton(
            onAdd,
            Modifier.fillMaxWidth().padding(start = ScreenMargin, end = ScreenMargin, top = 12.dp, bottom = 14.dp),
        )
    } else {
        Column(
            Modifier.weight(1f).fillMaxWidth().padding(start = ScreenMargin, end = ScreenMargin, bottom = 40.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            content()
            Spacer(Modifier.height(22.dp))
            AddVideoButton(onAdd, Modifier.widthIn(min = 124.dp))
        }
    }
}

@Composable
private fun ColumnScope.LibraryStatusPage(text: String, onAdd: () -> Unit) {
    LibraryStatePage(onAdd) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** No rows to show: an empty library, or a search with no matches. */
@Composable
private fun ColumnScope.LibraryEmptyState(searching: Boolean, onAdd: () -> Unit) {
    val largest = isLargestText()
    LibraryStatePage(onAdd) {
        if (!searching && !largest) {
            Box(Modifier.size(width = 96.dp, height = 54.dp).libraryPanel(), contentAlignment = Alignment.Center) {
                Icon(
                    painterResource(R.drawable.ic_download),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(20.dp))
        }
        Text(
            if (searching) "No matching videos" else "Nothing saved yet",
            style = MaterialTheme.typography.headlineSmall.copy(fontSize = 26.sp, lineHeight = 31.sp),
        )
        if (!searching) {
            Text(
                "Add a link while you are online. The video stays on this phone and plays without a connection.",
                modifier = Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal fun LibraryRowModel.matchesLibraryQuery(query: String): Boolean {
    val normalized = query.trim()
    return normalized.isBlank() || title.contains(normalized, ignoreCase = true) || detail.contains(normalized, ignoreCase = true)
}
