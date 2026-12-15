package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Box
import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryDetailsGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetails
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.LocalPlaybackPolicy
import com.ekkus.offlineytplayer.playback.LocalSubtitleTrack
import com.ekkus.offlineytplayer.resilience.CorruptionRecoveryPolicy
import com.ekkus.offlineytplayer.resilience.RecoveryUiAction
import com.ekkus.offlineytplayer.resilience.RecoveryUiState
import com.ekkus.offlineytplayer.settings.AppSettingsMutation
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import com.ekkus.offlineytplayer.settings.LibraryLayoutSetting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import com.ekkus.offlineytplayer.R
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow

internal enum class LibraryLayout { List, Grid }
internal enum class DownloadUiState { Active, Paused, Failed, Completed, Canceled }
internal data class LibraryRowModel(
    val id: String,
    val title: String,
    val detail: String,
    val completed: Boolean = true,
    val videoPath: String? = null,
    val audioPath: String? = null,
    val subtitleTracks: List<LocalSubtitleTrack> = emptyList(),
    val resumePositionMs: Long = 0,
    val durationMs: Long? = null,
    val thumbnailPath: String? = null,
    val totalBytes: Long? = null,
    val quality: String? = null,
)
internal data class DownloadRowModel(
    val id: String,
    val title: String,
    val state: DownloadUiState,
    val percent: Int?,
    val size: String,
    val error: String? = null,
    val stateLabel: String = state.name,
    val speedLabel: String = "Speed unavailable",
    val etaLabel: String = "ETA unavailable",
    /** Non-null while the core holds the download in RETRY_WAIT: why it is not moving. */
    val waitingLabel: String? = null,
)
internal sealed class LibraryScreenState {
    object Loading : LibraryScreenState()
    data class Ready(val rows: List<LibraryRowModel>) : LibraryScreenState()
    data class Unavailable(val reason: String) : LibraryScreenState()
    data class Failed(val message: String) : LibraryScreenState()
}
internal sealed class DownloadsScreenState {
    object Loading : DownloadsScreenState()
    data class Ready(val rows: List<DownloadRowModel>) : DownloadsScreenState()
    data class Unavailable(val reason: String) : DownloadsScreenState()
    data class Failed(val message: String) : DownloadsScreenState()
}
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
        )
    }
}
internal object DownloadScreenPolicy {
    val Filters = listOf("All", "Active", "Paused", "Failed", "Completed", "Canceled")
    fun matchesFilter(row: DownloadRowModel, filter: String) = filter == "All" || row.state.name == filter
    fun legalActions(row: DownloadRowModel) = when (row.state) {
        DownloadUiState.Active -> listOf(DownloadRowAction.Pause, DownloadRowAction.Cancel)
        DownloadUiState.Paused -> listOf(DownloadRowAction.Resume, DownloadRowAction.Cancel)
        DownloadUiState.Failed -> listOf(DownloadRowAction.Retry, DownloadRowAction.Cancel)
        DownloadUiState.Completed,
        DownloadUiState.Canceled,
        -> emptyList()
    }
    /**
     * A message about one download ("Cancel requested for …", a failure, tapped details) is
     * out of date once that download has changed state or left the list. It used to stay
     * until the next action, so "Cancel requested" sat above the same video downloading
     * again after it was re-added (emulator, 2026-12-15).
     */
    fun messageIsOutdated(rowId: String, stateWhenShown: String?, rows: List<DownloadRowModel>): Boolean {
        val row = rows.firstOrNull { it.id == rowId } ?: return true
        return row.state.name != stateWhenShown
    }
    fun detail(row: DownloadRowModel) = listOf(
        SourceMetadataPolicy.diagnostic(row.stateLabel),
        row.percent?.coerceIn(0, 100)?.let { "$it%" } ?: "Progress unknown",
        SourceMetadataPolicy.diagnostic(row.size),
        SourceMetadataPolicy.diagnostic(row.speedLabel),
        SourceMetadataPolicy.diagnostic(row.etaLabel),
    ).joinToString(" · ")
}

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
) {
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    val layout = if (settings.libraryLayout == LibraryLayoutSetting.Grid) LibraryLayout.Grid else LibraryLayout.List
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedDetails by remember { mutableStateOf<CoreLibraryDetails?>(null) }
    var detailsRequestGeneration by remember { mutableStateOf(0L) }
    var renameRow by remember { mutableStateOf<LibraryRowModel?>(null) }
    var renameTitle by rememberSaveable { mutableStateOf("") }
    var pendingRemove by remember { mutableStateOf<LibraryRowModel?>(null) }
    LaunchedEffect(query) { onQueryChanged(query) }
    val isReady = state is LibraryScreenState.Ready
    val readyRows = (state as? LibraryScreenState.Ready)?.rows.orEmpty()
    val readyIds = readyRows.mapTo(mutableSetOf()) { it.id }
    // A repository refresh can change metadata while preserving the same item IDs.
    // Invalidate expanded details and pending gateway callbacks on any row-content change.
    val repositoryToken = remember(isReady, readyRows) { Any() }
    val currentRepositoryToken by rememberUpdatedState(repositoryToken)
    LaunchedEffect(repositoryToken) {
        detailsRequestGeneration += 1
        selectedDetails = null
        renameRow = null
        renameTitle = ""
        pendingRemove = null
        message = null
    }
    val visibleItems = readyRows.filter { it.matchesLibraryQuery(query) }
    Column(
        Modifier.fillMaxSize().padding(MidnightTransit.ScreenSpacing),
        verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Library",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            IconButton(
                onClick = {
                    onUpdateSettings {
                        libraryLayout = if (settings.libraryLayout == LibraryLayoutSetting.List) {
                            LibraryLayoutSetting.Grid
                        } else {
                            LibraryLayoutSetting.List
                        }
                    }
                },
                enabled = state is LibraryScreenState.Ready,
                modifier = Modifier.size(MidnightTransit.MinimumTouchTarget),
            ) {
                Icon(
                    painterResource(if (layout == LibraryLayout.List) R.drawable.ic_grid_view else R.drawable.ic_view_list),
                    contentDescription = if (layout == LibraryLayout.List) "Show as grid" else "Show as list",
                )
            }
        }
        TextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Search your library", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
            singleLine = true,
            enabled = state is LibraryScreenState.Ready,
            shape = RoundedCornerShape(LibrarySearchRadius),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
        )
        message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        renameRow?.takeIf { isReady && it.id in readyIds }?.let { row ->
            Surface(shape = RoundedCornerShape(LibraryPanelRadius), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(LibraryPanelPadding), verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing)) {
            OutlinedTextField(
                value = renameTitle,
                onValueChange = { renameTitle = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Display title") },
                leadingIcon = { Icon(painterResource(R.drawable.ic_edit), contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(MidnightTransit.SmallRadius),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing)) {
                OutlinedButton(
                    onClick = { renameRow = null; renameTitle = "" },
                    modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                    contentPadding = CompactButtonPadding,
                ) { Text("Cancel rename", maxLines = 1) }
                Button(
                    onClick = {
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
                                message = result.error?.let { "Rename failed: ${SourceMetadataPolicy.diagnostic(it.message)}" }
                                    ?: result.value?.let { "Renamed to ${SourceMetadataPolicy.title(it)}." }
                                    ?: "Rename did not change the item."
                                if (result.error == null && result.value != null) {
                                    // A successful rename invalidates the previous repository
                                    // details snapshot and any in-flight pre-rename lookup.
                                    detailsRequestGeneration += 1
                                    selectedDetails = null
                                    renameRow = null
                                    renameTitle = ""
                                }
                            }
                        }
                    },
                    enabled = renameTitle.isNotBlank(),
                    modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                    contentPadding = CompactButtonPadding,
                ) { Text("Save rename", maxLines = 1) }
            }
            }
            }
        }
        pendingRemove?.takeIf { isReady && it.id in readyIds }?.let { row ->
            Surface(shape = RoundedCornerShape(LibraryPanelRadius), color = MaterialTheme.colorScheme.errorContainer) {
            Column(Modifier.fillMaxWidth().padding(LibraryPanelPadding), verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(
                    painterResource(R.drawable.ic_delete),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text(
                    "Remove ${SourceMetadataPolicy.title(row.title)} and its owned local assets? This cannot be undone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing)) {
                OutlinedButton(
                    onClick = { pendingRemove = null },
                    modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                    contentPadding = CompactButtonPadding,
                ) { Text("Cancel remove", maxLines = 1) }
                Button(
                    onClick = {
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
                                message = result.error?.let { "Remove failed: ${SourceMetadataPolicy.diagnostic(it.message)}" }
                                    ?: if (result.value == true) "Removed ${SourceMetadataPolicy.title(row.title)} and its owned local assets." else "Remove did not change the item."
                                if (result.error == null && result.value == true) {
                                    // The deleted row must not leave a stale expanded Details panel,
                                    // nor may an earlier in-flight lookup resurrect removed metadata.
                                    detailsRequestGeneration += 1
                                    selectedDetails = null
                                    pendingRemove = null
                                }
                            }
                        }
                    },
                    modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                    contentPadding = CompactButtonPadding,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Text("Confirm remove", maxLines = 1) }
            }
            }
            }
        }
        // ADR 0005: rename/remove confirmation actions come before the bounded
        // Details panel so an open panel can never push them below the fold
        // on the compact portrait profile.
        selectedDetails?.takeIf { isReady && it.itemId in readyIds }?.let { details ->
            // Weighted (without fill) so the panel shrinks to share leftover height
            // with the library list instead of collapsing the list to nothing on
            // the compact portrait profile.
            LibraryDetailsPanel(details, Modifier.weight(1f, fill = false)) { selectedDetails = null }
        }
        when (state) {
            LibraryScreenState.Loading -> RepositoryStatus("Loading library repository state…")
            is LibraryScreenState.Unavailable -> RepositoryStatus(SourceMetadataPolicy.diagnostic(state.reason))
            is LibraryScreenState.Failed -> {
                val recovery = CorruptionRecoveryPolicy.uiState("startup", state.message)
                if (recovery == null) {
                    RepositoryStatus("Library repository failed: ${SourceMetadataPolicy.diagnostic(state.message)}")
                } else {
                    RecoveryStatus(recovery, SourceMetadataPolicy.diagnostic(state.message))
                }
            }
            is LibraryScreenState.Ready -> {
                if (visibleItems.isEmpty()) {
                    Column(
                        Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            painterResource(if (query.isBlank()) R.drawable.ic_video_library else R.drawable.ic_search),
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            if (query.isBlank()) "No offline videos yet" else "No matching videos",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (query.isBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Videos you download appear here for offline playback.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    Button(onClick = onAdd, modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget), contentPadding = IconButtonPaddingCompact) {
                        Icon(painterResource(R.drawable.ic_add_circle), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Add video")
                    }
                } else {
                    LibraryItems(
                        layout,
                        visibleItems,
                        if (query.isBlank()) readyRows.continueWatchingCandidate() else null,
                        onPlay,
                        { row ->
                            detailsRequestGeneration += 1
                            val requestGeneration = detailsRequestGeneration
                            // Discard expanded metadata from any previously selected row.
                            selectedDetails = null
                            val gateway = detailsGatewayProvider()
                            if (gateway == null) {
                                // A summary row is not authoritative repository details.
                                // Never present cached preview text as successful detail retrieval.
                                selectedDetails = null
                                message = "Library details are unavailable for ${SourceMetadataPolicy.title(row.title)}."
                            } else {
                                message = "Loading details for ${SourceMetadataPolicy.title(row.title)}…"
                                scope.launch {
                                    val result = try {
                                        withContext(Dispatchers.IO) { gateway.getDetails(row.id) }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        if (requestGeneration == detailsRequestGeneration &&
                                            repositoryToken === currentRepositoryToken) {
                                            message = "Library details are unavailable for ${SourceMetadataPolicy.title(row.title)}."
                                        }
                                        return@launch
                                    }
                                    if (requestGeneration != detailsRequestGeneration ||
                                        repositoryToken !== currentRepositoryToken) return@launch
                                    message = when {
                                        result.error != null -> "Library details failed: ${SourceMetadataPolicy.diagnostic(result.error.message)}"
                                        result.value == null -> "Library details are unavailable for ${SourceMetadataPolicy.title(row.title)}."
                                        result.value.itemId != row.id -> "Library details are unavailable for ${SourceMetadataPolicy.title(row.title)}."
                                        else -> libraryDetailsSummary(result.value).also { selectedDetails = result.value }
                                    }
                                }
                            }
                        },
                        { row -> renameRow = row; renameTitle = SourceMetadataPolicy.title(row.title); pendingRemove = null },
                        { row -> pendingRemove = row; renameRow = null },
                        // Weighted so an open Details panel shares, rather than takes,
                        // the space below the fixed controls.
                        Modifier.weight(1f),
                    )
                }
            }
        }
        if (state !is LibraryScreenState.Ready) {
            Button(onClick = onAdd, modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget)) {
                Text("Add video")
            }
        }
    }
}

@Composable
private fun LibraryItems(
    layout: LibraryLayout,
    rows: List<LibraryRowModel>,
    continueWatching: LibraryRowModel?,
    onPlay: (LocalPlaybackAsset) -> Unit,
    onDetails: (LibraryRowModel) -> Unit,
    onRename: (LibraryRowModel) -> Unit,
    onRemove: (LibraryRowModel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val header: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing)) {
            continueWatching?.let { ContinueWatchingCard(it, onPlay) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                LibrarySectionLabel("All videos", Modifier.weight(1f))
                Text(
                    libraryCountLabel(rows),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    when (layout) {
        LibraryLayout.List -> LazyColumn(
            modifier.weightedCollectionRegion(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item(key = "library-header") { header() }
            items(rows, key = { it.id }) { LibraryListItem(it, onPlay, onDetails, onRename, onRemove) }
        }
        LibraryLayout.Grid -> LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = modifier.weightedCollectionRegion(),
            verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
            horizontalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
        ) {
            item(key = "library-header", span = { GridItemSpan(maxLineSpan) }) { header() }
            gridItems(rows, key = { it.id }) { LibraryGridItem(it, onPlay, onDetails, onRename, onRemove) }
        }
    }
}

/** The most recent partly watched, playable item, shown as the Continue watching card. */
internal fun List<LibraryRowModel>.continueWatchingCandidate(): LibraryRowModel? =
    firstOrNull { it.resumePositionMs > 0 && LibraryPlaybackRoute.assetFor(it) != null &&
        (it.durationMs == null || it.resumePositionMs < it.durationMs) }

internal fun LibraryRowModel.watchedFraction(): Float? =
    durationMs?.takeIf { it > 0 && resumePositionMs > 0 }?.let { (resumePositionMs.toFloat() / it).coerceIn(0f, 1f) }

@Composable
private fun LibrarySectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier = modifier,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.4.sp,
        color = MaterialTheme.colorScheme.tertiary,
    )
}

@Composable
private fun ContinueWatchingCard(item: LibraryRowModel, onPlay: (LocalPlaybackAsset) -> Unit) {
    val asset = LibraryPlaybackRoute.assetFor(item) ?: return
    val title = SourceMetadataPolicy.title(item.title)
    val remaining = item.durationMs?.let { (it - item.resumePositionMs).coerceAtLeast(0L) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LibrarySectionLabel("Continue watching", Modifier.padding(horizontal = 4.dp))
        Surface(
            onClick = { onPlay(asset) },
            shape = RoundedCornerShape(LibraryCardRadius),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                Box(Modifier.fillMaxWidth().height(ContinueThumbnailHeight)) {
                    LibraryThumbnail(item, Modifier.fillMaxSize(), showDuration = false, corner = 0.dp)
                    FilledIconButton(
                        onClick = { onPlay(asset) },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp).size(56.dp),
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_play_arrow), contentDescription = "Resume $title")
                    }
                }
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(
                            remaining?.let { "${DisplayFormat.duration(it)} left" } ?: "Resume at ${DisplayFormat.duration(item.resumePositionMs)}",
                            item.quality?.takeIf { it.isNotBlank() },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Test tags: a thumbnail with a file, and its decoded image once loaded (decoding is async). */
internal const val LibraryThumbnailTag = "library-thumbnail"
internal const val LibraryThumbnailLoadedTag = "library-thumbnail-loaded"

/**
 * Library thumbnail: the downloaded thumbnail when there is one, over a stable tinted tile per
 * item, with the duration badge and watched progress.
 */
@Composable
private fun LibraryThumbnail(item: LibraryRowModel, modifier: Modifier, showDuration: Boolean = true, corner: androidx.compose.ui.unit.Dp = 12.dp) {
    val tints = ThumbnailTints
    val tint = tints[(item.id.hashCode() and Int.MAX_VALUE) % tints.size]
    val tagged = if (item.thumbnailPath != null) Modifier.testTag(LibraryThumbnailTag) else Modifier
    Box(modifier.then(tagged).clip(RoundedCornerShape(corner)).background(tint)) {
        item.thumbnailPath?.let { path ->
            val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, path) {
                value = withContext(Dispatchers.IO) { decodeLibraryThumbnail(path)?.asImageBitmap() }
            }
            bitmap?.let {
                Image(it, contentDescription = null, modifier = Modifier.fillMaxSize().testTag(LibraryThumbnailLoadedTag), contentScale = ContentScale.Crop)
            }
        }
        if (showDuration) {
            item.durationMs?.let { duration ->
                Text(
                    DisplayFormat.duration(duration),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp)
                        .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            }
        }
        item.watchedFraction()?.let { fraction ->
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.25f)))
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(fraction).height(3.dp).background(MaterialTheme.colorScheme.primary))
        }
    }
}

@Composable
private fun LibraryActionsMenu(
    item: LibraryRowModel,
    onDetails: (LibraryRowModel) -> Unit,
    onRename: (LibraryRowModel) -> Unit,
    onRemove: (LibraryRowModel) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.size(MidnightTransit.MinimumTouchTarget)) {
            Icon(
                painterResource(R.drawable.ic_more_vert),
                contentDescription = "More actions for ${SourceMetadataPolicy.title(item.title)}",
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("Details") },
                leadingIcon = { Icon(painterResource(R.drawable.ic_info), contentDescription = null) },
                onClick = { expanded = false; onDetails(item) },
            )
            DropdownMenuItem(
                text = { Text("Rename") },
                leadingIcon = { Icon(painterResource(R.drawable.ic_edit), contentDescription = null) },
                onClick = { expanded = false; onRename(item) },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Remove", color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                onClick = { expanded = false; onRemove(item) },
            )
        }
    }
}

@Composable
private fun LibraryListItem(
    item: LibraryRowModel,
    onPlay: (LocalPlaybackAsset) -> Unit,
    onDetails: (LibraryRowModel) -> Unit,
    onRename: (LibraryRowModel) -> Unit,
    onRemove: (LibraryRowModel) -> Unit,
) {
    val asset = LibraryPlaybackRoute.assetFor(item)
    val unavailableReason = LibraryPlaybackRoute.unavailableReason(item)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .clickable(enabled = asset != null, onClickLabel = "Play") { asset?.let(onPlay) }
            .padding(start = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Scale the thumbnail with the screen so compact and large-font profiles keep a
        // readable title column beside it.
        val screenWidth = LocalConfiguration.current.screenWidthDp.dp
        LibraryThumbnail(item, Modifier.width((screenWidth * 0.28f).coerceIn(MinListThumbnailWidth, ListThumbnailWidth)).aspectRatio(16f / 9f))
        Column(Modifier.weight(1f)) {
            Text(SourceMetadataPolicy.title(item.title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(SourceMetadataPolicy.diagnostic(item.detail), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            unavailableReason?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        LibraryActionsMenu(item, onDetails, onRename, onRemove)
    }
}

@Composable
private fun LibraryGridItem(
    item: LibraryRowModel,
    onPlay: (LocalPlaybackAsset) -> Unit,
    onDetails: (LibraryRowModel) -> Unit,
    onRename: (LibraryRowModel) -> Unit,
    onRemove: (LibraryRowModel) -> Unit,
) {
    val asset = LibraryPlaybackRoute.assetFor(item)
    val unavailableReason = LibraryPlaybackRoute.unavailableReason(item)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .clickable(enabled = asset != null, onClickLabel = "Play") { asset?.let(onPlay) },
    ) {
        LibraryThumbnail(item, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(start = 4.dp, top = 8.dp)) {
                Text(SourceMetadataPolicy.title(item.title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(SourceMetadataPolicy.diagnostic(item.detail), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                unavailableReason?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            LibraryActionsMenu(item, onDetails, onRename, onRemove)
        }
    }
}

private val ThumbnailTints = listOf(Color(0xFF2A3550), Color(0xFF3A2F45), Color(0xFF203A3A), Color(0xFF45392A), Color(0xFF2E3A2A))
private val LibrarySearchRadius = 28.dp
private val LibraryCardRadius = 24.dp
private val ContinueThumbnailHeight = 168.dp
private val ListThumbnailWidth = 120.dp
private val MinListThumbnailWidth = 80.dp

private fun Modifier.weightedCollectionRegion() = fillMaxWidth()
internal fun LibraryRowModel.matchesLibraryQuery(query: String): Boolean {
    val normalized = query.trim()
    return normalized.isBlank() || title.contains(normalized, ignoreCase = true) || detail.contains(normalized, ignoreCase = true)
}
@Composable private fun ColumnScope.RepositoryStatus(text: String) {
    Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) { Text(text) }
}
@Composable private fun ColumnScope.RecoveryStatus(state: RecoveryUiState, diagnostic: String) {
    val context = LocalContext.current
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center) {
        Text(state.title)
        Text(state.message)
        if (confirmReset) {
            Text("Reset removes this app's local library database and recovery metadata. Downloaded media files are left in place. This cannot be undone.")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing)) {
                OutlinedButton(onClick = { confirmReset = false }, modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget)) { Text("Cancel") }
                Button(onClick = { resetLocalDatabase(context.filesDir); (context as? Activity)?.recreate() }, modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget)) { Text("Confirm reset") }
            }
        } else {
            state.actions.forEach { action ->
                OutlinedButton(
                    onClick = {
                        when (action) {
                            RecoveryUiAction.RetryStartup -> (context as? Activity)?.recreate()
                            RecoveryUiAction.ExportDiagnostics -> context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_SUBJECT, "Offline YT Player recovery diagnostics"); putExtra(Intent.EXTRA_TEXT, SourceMetadataPolicy.diagnostic(diagnostic)) }, "Export diagnostics"))
                            RecoveryUiAction.OpenSupport -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ekkus93/offline-yt-player/issues")))
                            RecoveryUiAction.ResetLocalData -> confirmReset = true
                            RecoveryUiAction.UpgradeApplication -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ekkus93/offline-yt-player/releases")))
                        }
                    },
                    modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                ) { Text(action.label()) }

            }
        }
    }
}
internal fun RecoveryUiAction.label(): String = when (this) {
    RecoveryUiAction.RetryStartup -> "Retry recovery"
    RecoveryUiAction.ExportDiagnostics -> "Export diagnostics"
    RecoveryUiAction.OpenSupport -> "Support"
    RecoveryUiAction.ResetLocalData -> "Reset local data"
    RecoveryUiAction.UpgradeApplication -> "Upgrade app"
}
private fun resetLocalDatabase(filesDir: java.io.File) {
    listOf("offline-yt-player.sqlite3", "offline-yt-player.sqlite3-wal", "offline-yt-player.sqlite3-shm").forEach { java.io.File(filesDir, it).delete() }
}
@Composable
private fun LibraryDetailsPanel(details: CoreLibraryDetails, modifier: Modifier = Modifier, onClose: () -> Unit) {
    // A tonal card with a fixed header: the Close action stays visible while the
    // bounded body (which may list many assets) scrolls inside the card.
    Surface(
        modifier = modifier.fillMaxWidth().heightIn(max = 320.dp),
        shape = RoundedCornerShape(LibraryPanelRadius),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(LibraryPanelPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Library details",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                TextButton(
                    onClick = onClose,
                    modifier = Modifier.sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                    contentPadding = CompactButtonPadding,
                ) {
                    Icon(painterResource(R.drawable.ic_close), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Close details", maxLines = 1)
                }
            }
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(SourceMetadataPolicy.title(details.displayTitle), style = MaterialTheme.typography.titleMedium)
                LibraryDetailsFact("Quality", SourceMetadataPolicy.qualityLabel(details.qualityLabel))
                LibraryDetailsFact("Duration", details.durationMs?.let(DisplayFormat::duration) ?: "Unknown")
                LibraryDetailsFact("Managed size", "${details.totalBytes} bytes")
                LibraryDetailsFact("Resume position", "${details.playbackPositionMs} ms")
                LibraryDetailsNote("Source: ${SourceMetadataPolicy.diagnostic("${details.provider} / ${details.mediaId}")}")
                details.canonicalUrl?.takeIf { it.isNotBlank() }?.let { LibraryDetailsNote("Canonical source: ${SourceMetadataPolicy.diagnostic(it)}") }
                if (details.assets.isEmpty()) {
                    LibraryDetailsNote("No managed local assets are recorded.")
                } else {
                    details.assets.take(64).forEach { asset ->
                        val integrity = if (asset.hasSha256) "SHA-256 recorded" else "size/path validation"
                        LibraryDetailsNote("Asset: ${SourceMetadataPolicy.diagnostic("${asset.kind} · ${asset.relativePath} · ${asset.bytes} bytes · ${asset.mimeType ?: "unknown MIME"} · $integrity")}")
                    }
                    if (details.assets.size > 64) {
                        LibraryDetailsNote("Showing the first 64 of ${details.assets.size} recorded assets.")
                    }
                }
            }
        }
    }
}

/** Label/value fact inside the Library details card. */
@Composable
private fun LibraryDetailsFact(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Secondary diagnostic line (source, assets) inside the Library details card. */
@Composable
private fun LibraryDetailsNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private val LibraryPanelRadius = 24.dp
private val LibraryPanelPadding = 12.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadsScreen(
    state: DownloadsScreenState = DownloadsScreenState.Unavailable("Downloads repository is not connected yet; no empty-queue claim is being made."),
    controlGateway: AppDownloadControlGateway? = null,
) {
    val scope = rememberCoroutineScope()
    var filter by rememberSaveable { mutableStateOf("All") }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    // The download the message is about, and its state when the message was shown.
    var messageRowId by rememberSaveable { mutableStateOf<String?>(null) }
    var messageRowState by rememberSaveable { mutableStateOf<String?>(null) }
    val rows = (state as? DownloadsScreenState.Ready)?.rows.orEmpty()
    val latestRows by rememberUpdatedState(rows)
    val showMessage = { text: String, rowId: String ->
        message = text
        messageRowId = rowId
        messageRowState = latestRows.firstOrNull { it.id == rowId }?.state?.name
    }
    LaunchedEffect(state, messageRowId, messageRowState) {
        val readyRows = (state as? DownloadsScreenState.Ready)?.rows ?: return@LaunchedEffect
        val rowId = messageRowId ?: return@LaunchedEffect
        if (DownloadScreenPolicy.messageIsOutdated(rowId, messageRowState, readyRows)) {
            message = null
            messageRowId = null
            messageRowState = null
        }
    }
    val visibleRows = rows.filter { DownloadScreenPolicy.matchesFilter(it, filter) }
    Column(Modifier.fillMaxSize().padding(MidnightTransit.ScreenSpacing), verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing)) {
        Column {
            Text(
                "Downloads",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            DownloadPresentationPolicy.summary(rows)?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // Material 3 filter chips wrap onto extra lines (never scroll sideways, ADR 0005).
        // Material 3 filter chips wrap onto extra lines (never scroll sideways, ADR 0005). Labels
        // are sized so all six fit on two lines of the smallest supported width.
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DownloadScreenPolicy.Filters.forEach { value ->
                val selected = filter == value
                FilterChip(
                    selected = selected,
                    onClick = { filter = value },
                    label = {
                        Text(
                            value,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        )
                    },
                    enabled = state is DownloadsScreenState.Ready,
                    leadingIcon = if (selected) {
                        { Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else {
                        null
                    },
                )
            }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        when (state) {
            DownloadsScreenState.Loading -> RepositoryStatus("Loading download queue state…")
            is DownloadsScreenState.Unavailable -> RepositoryStatus(SourceMetadataPolicy.diagnostic(state.reason))
            is DownloadsScreenState.Failed -> RepositoryStatus("Downloads repository failed: ${SourceMetadataPolicy.diagnostic(state.message)}")
            is DownloadsScreenState.Ready -> {
                if (visibleRows.isEmpty()) {
                    Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (rows.isEmpty()) "No downloads yet" else "No downloads match the $filter filter")
                    }
                } else {
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(visibleRows, key = { it.id }) { row ->
                            DownloadRow(
                                row,
                                { action ->
                                    val gateway = controlGateway
                                    if (gateway == null) {
                                        showMessage("Download control gateway is not connected for ${SourceMetadataPolicy.title(row.title)}.", row.id)
                                    } else {
                                        // UniFFI download controls reject Android main-thread calls.
                                        // Only publish the result back to Compose after the IO dispatch.
                                        scope.launch {
                                            val updated = withContext(Dispatchers.IO) {
                                                runCatching {
                                                    DownloadRowControlBinding.invoke(action, row.id, gateway)
                                                }.getOrDefault(false)
                                            }
                                            showMessage(
                                                if (updated) {
                                                    "${action.name} requested for ${SourceMetadataPolicy.title(row.title)}."
                                                } else {
                                                    "${action.name} failed for ${SourceMetadataPolicy.title(row.title)}."
                                                },
                                                row.id,
                                            )
                                        }
                                    }
                                },
                                { selected -> showMessage("${SourceMetadataPolicy.title(selected.title)}: ${DownloadScreenPolicy.detail(selected)}", selected.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Number of downloads that need the user's attention (failed); drives the Downloads nav badge. */
internal fun DownloadsScreenState.attentionCount(): Int =
    (this as? DownloadsScreenState.Ready)?.rows?.count { it.state == DownloadUiState.Failed } ?: 0

/** Icon + label button padding, narrow enough for two-column grid cards. */
private val IconButtonPaddingCompact = PaddingValues(start = 10.dp, top = 8.dp, end = 12.dp, bottom = 8.dp)

/** Narrow horizontal padding so three row actions fit side by side at 320 dp. */
private val CompactButtonPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)

private val DownloadCardRadius = 24.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun DownloadRow(row: DownloadRowModel, onAction: (DownloadRowAction) -> Unit, onDetails: (DownloadRowModel) -> Unit) {
    val title = SourceMetadataPolicy.title(row.title)
    val status = DownloadPresentationPolicy.statusLine(row)
    if (row.state == DownloadUiState.Completed || row.state == DownloadUiState.Canceled) {
        // Finished rows collapse to a compact line; tapping it opens the details message.
        val done = row.state == DownloadUiState.Completed
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .clickable(onClickLabel = "Details") { onDetails(row) }
                .sizeIn(minHeight = MidnightTransit.MinimumTouchTarget)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DownloadStateBadge(row.state)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }
    val failed = row.state == DownloadUiState.Failed
    val actions = DownloadScreenPolicy.legalActions(row)
    val primaryAction = actions.firstOrNull { it != DownloadRowAction.Cancel }
    Surface(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(DownloadCardRadius)).clickable(onClickLabel = "Details") { onDetails(row) },
        shape = RoundedCornerShape(DownloadCardRadius),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 14.dp, top = 14.dp, end = 10.dp, bottom = if (failed) 12.dp else 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DownloadThumbnail(row, Modifier.width(88.dp).aspectRatio(16f / 9f))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        status,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (failed) FontWeight.SemiBold else null,
                        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!failed && primaryAction != null) {
                    val label = primaryAction.name
                    val iconModifier = Modifier.size(MidnightTransit.MinimumTouchTarget)
                    if (primaryAction == DownloadRowAction.Resume) {
                        FilledIconButton(onClick = { onAction(primaryAction) }, modifier = iconModifier) {
                            Icon(painterResource(downloadActionIcon(primaryAction)), contentDescription = label)
                        }
                    } else {
                        FilledTonalIconButton(onClick = { onAction(primaryAction) }, modifier = iconModifier) {
                            Icon(painterResource(downloadActionIcon(primaryAction)), contentDescription = label)
                        }
                    }
                }
            }
            if (!failed) {
                // Progress, percent and Cancel share one line, so the card stays a single compact block.
                Row(
                    Modifier.fillMaxWidth().padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val active = row.state == DownloadUiState.Active
                    val clamped = row.percent?.coerceIn(0, 100)
                    LinearProgressIndicator(
                        progress = { (clamped ?: 0) / 100f },
                        modifier = Modifier.weight(1f).height(6.dp),
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        strokeCap = StrokeCap.Round,
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                    )
                    if (clamped != null) {
                        Text(
                            "$clamped%",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (DownloadRowAction.Cancel in actions) {
                        IconButton(onClick = { onAction(DownloadRowAction.Cancel) }) {
                            Icon(
                                painterResource(R.drawable.ic_close),
                                contentDescription = "Cancel",
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                row.error?.let {
                    Surface(
                        Modifier.padding(top = 12.dp, end = 4.dp),
                        shape = RoundedCornerShape(MidnightTransit.SmallRadius),
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_error),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Text(
                                DownloadPresentationPolicy.friendlyError(it),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp, end = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (DownloadRowAction.Cancel in actions) {
                        TextButton(
                            onClick = { onAction(DownloadRowAction.Cancel) },
                            modifier = Modifier.sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                        ) { Text("Remove", maxLines = 1, fontWeight = FontWeight.Bold) }
                    }
                    if (primaryAction != null) {
                        FilledTonalButton(
                            onClick = { onAction(primaryAction) },
                            modifier = Modifier.sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                        ) {
                            Icon(painterResource(downloadActionIcon(primaryAction)), contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(primaryAction.name, maxLines = 1, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

/** 16:9 placeholder tile tinted from the id, matching the Library thumbnail; dimmed unless actively downloading. */
@Composable private fun DownloadThumbnail(row: DownloadRowModel, modifier: Modifier) {
    val tint = ThumbnailTints[(row.id.hashCode() and Int.MAX_VALUE) % ThumbnailTints.size]
    val alpha = if (row.state == DownloadUiState.Active) 1f else 0.7f
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(tint.copy(alpha = alpha)))
}

/** Leading state badge for compact finished rows: a tinted circle whose icon follows the state. */
@Composable private fun DownloadStateBadge(state: DownloadUiState) {
    val (icon, container, content) = when (state) {
        DownloadUiState.Completed -> Triple(R.drawable.ic_check, MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
        else -> Triple(R.drawable.ic_close, MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Box(Modifier.size(36.dp).clip(CircleShape).background(container), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(18.dp), tint = content)
    }
}

private fun downloadActionIcon(action: DownloadRowAction): Int = when (action) {
    DownloadRowAction.Pause -> R.drawable.ic_pause_fill1
    DownloadRowAction.Resume -> R.drawable.ic_play_arrow
    DownloadRowAction.Retry -> R.drawable.ic_refresh
    DownloadRowAction.Cancel -> R.drawable.ic_close
}

internal fun libraryDetailsSummary(details: CoreLibraryDetails): String {
    val title = SourceMetadataPolicy.title(details.displayTitle)
    val duration = details.durationMs?.let(DisplayFormat::duration) ?: "Unknown duration"
    val assetCount = details.assets.size
    return "$title · ${SourceMetadataPolicy.qualityLabel(details.qualityLabel)} · $duration · ${details.totalBytes} bytes · $assetCount ${if (assetCount == 1) "asset" else "assets"}"
}
