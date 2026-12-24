package com.ekkus.offlineytplayer.ui

import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.activity.compose.BackHandler
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.ekkus.offlineytplayer.coregateway.AppLibraryDetailsGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetails
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.LocalPlaybackPolicy
import com.ekkus.offlineytplayer.resilience.CorruptionRecoveryPolicy
import com.ekkus.offlineytplayer.settings.AppSettingsMutation
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import com.ekkus.offlineytplayer.settings.LibraryLayoutSetting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import com.ekkus.offlineytplayer.R
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import android.app.Activity
import androidx.compose.foundation.BorderStroke
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.ui.platform.LocalContext
import com.ekkus.offlineytplayer.resilience.RecoveryUiAction
import com.ekkus.offlineytplayer.resilience.RecoveryUiState
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi

// The Library screen: the video to continue, grid and list, details and recovery (split from LibraryDownloads.kt).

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
        )
    }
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
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    // Only a tap on Search takes the keyboard; a restored screen does not.
    var focusSearch by remember { mutableStateOf(false) }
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
    }

    fun openDetails(row: LibraryRowModel) {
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
    }

    val large = isLargeText()
    val largest = isLargestText()
    val hasRows = isReady && readyRows.isNotEmpty()
    // The repository may already be filtered by the query, so a search that matches nothing
    // must keep its field, or the query could not be cleared.
    val canSearch = isReady && (hasRows || searchOpen || query.isNotBlank())
    val showSearch = canSearch && (searchOpen || query.isNotBlank())
    val renaming = renameRow?.takeIf { isReady && it.id in readyIds }
    val removing = pendingRemove?.takeIf { isReady && it.id in readyIds }
    val details = selectedDetails?.takeIf { isReady && it.itemId in readyIds }
    // At the largest text sizes a panel takes the list's place instead of sharing it.
    val panelTakesOver = largest && (renaming != null || removing != null || details != null)

    fun closeSearch() {
        query = ""
        searchOpen = false
    }
    BackHandler(enabled = showSearch) { closeSearch() }

    Column(Modifier.fillMaxSize()) {
        LibraryHeader(
            subtitle = if (hasRows && !largest && visibleItems.isNotEmpty()) {
                libraryCountLabel(visibleItems, searching = query.isNotBlank())
            } else {
                null
            },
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
        if (showSearch) {
            LibrarySearchField(
                query,
                { query = it },
                onClose = { closeSearch() },
                requestFocus = focusSearch,
                onFocusRequested = { focusSearch = false },
            )
        }
        message?.let {
            Text(
                it,
                modifier = Modifier.padding(start = ScreenMargin, end = ScreenMargin, top = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        renaming?.let { row ->
            LibraryRenamePanel(
                title = renameTitle,
                onTitleChange = { renameTitle = it },
                onCancel = { renameRow = null; renameTitle = "" },
                onSave = { saveRename(row) },
                modifier = if (largest) Modifier.weight(1f).verticalScroll(rememberScrollState()) else Modifier,
            )
        }
        // ADR 0005: the rename actions sit above, and the remove actions below, the bounded
        // Details panel and the list, so neither can be pushed off the screen.
        details?.takeIf { renaming == null && removing == null || !largest }?.let {
            // Weighted (without fill) so the panel shrinks to share leftover height
            // with the library list instead of collapsing the list to nothing on
            // the compact portrait profile.
            LibraryDetailsPanel(it, Modifier.weight(1f, fill = false), bounded = !largest) { selectedDetails = null }
        }
        if (!panelTakesOver) {
            when (state) {
                LibraryScreenState.Loading -> LibraryStatusPage("Loading library repository state…", onAdd)
                is LibraryScreenState.Unavailable -> LibraryStatusPage(SourceMetadataPolicy.diagnostic(state.reason), onAdd)
                is LibraryScreenState.Failed -> {
                    val recovery = CorruptionRecoveryPolicy.uiState("startup", state.message)
                    if (recovery == null) {
                        LibraryStatusPage("Library repository failed: ${SourceMetadataPolicy.diagnostic(state.message)}", onAdd)
                    } else {
                        RecoveryStatus(recovery, SourceMetadataPolicy.diagnostic(state.message))
                        AddVideoButton(onAdd, Modifier.fillMaxWidth().padding(horizontal = ScreenMargin, vertical = 12.dp))
                    }
                }
                is LibraryScreenState.Ready -> {
                    if (visibleItems.isEmpty()) {
                        LibraryEmptyState(searching = query.isNotBlank(), onAdd = onAdd)
                    } else {
                        LibraryItems(
                            layout,
                            visibleItems,
                            if (query.isBlank()) readyRows.continueWatchingCandidate() else null,
                            onPlay,
                            { row -> openDetails(row) },
                            { row -> renameRow = row; renameTitle = SourceMetadataPolicy.title(row.title); pendingRemove = null },
                            { row -> pendingRemove = row; renameRow = null },
                            // Weighted so an open Details panel shares, rather than takes,
                            // the space below the fixed controls.
                            Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        removing?.let { row ->
            LibraryRemovePanel(
                row = row,
                stacked = large,
                fill = largest && renaming == null,
                onCancel = { pendingRemove = null },
                onConfirm = { confirmRemove(row) },
            )
        }
    }
}

@Composable
private fun LibraryHeader(subtitle: String?, onSearch: (() -> Unit)?, layout: LibraryLayout?, onToggleLayout: () -> Unit) {
    val largest = isLargestText()
    Column(
        Modifier.fillMaxWidth().padding(
            start = ScreenMargin,
            end = 12.dp,
            top = if (largest) 10.dp else 20.dp,
            bottom = if (largest) 8.dp else 0.dp,
        ),
    ) {
        Row(verticalAlignment = if (largest) Alignment.CenterVertically else Alignment.Top) {
            ProgramScreenTitle("Library", Modifier.weight(1f))
            layout?.let {
                IconButton(onClick = onToggleLayout, modifier = Modifier.size(MidnightTransit.MinimumTouchTarget)) {
                    Icon(
                        painterResource(if (it == LibraryLayout.List) R.drawable.ic_grid_view else R.drawable.ic_view_list),
                        contentDescription = if (it == LibraryLayout.List) "Show as grid" else "Show as list",
                    )
                }
            }
            onSearch?.let {
                IconButton(onClick = it, modifier = Modifier.size(MidnightTransit.MinimumTouchTarget)) {
                    Icon(painterResource(R.drawable.ic_search), contentDescription = "Search your library")
                }
            }
        }
        // Under the whole row, so the icons never squeeze it onto a second line.
        subtitle?.let {
            Text(
                it,
                modifier = Modifier.padding(top = 2.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (largest) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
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
        shape = MaterialTheme.shapes.small,
    )
}

@Composable
private fun LibraryRenamePanel(
    title: String,
    onTitleChange: (String) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val large = isLargeText()
    Column(
        modifier.fillMaxWidth().padding(horizontal = ScreenMargin, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
    ) {
        OutlinedTextField(
            value = title,
            onValueChange = onTitleChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Display title") },
            singleLine = true,
            shape = MaterialTheme.shapes.small,
        )
        if (!large) {
            Text(
                "Only the name shown in this app changes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ConfirmationButtons(
            stacked = large,
            cancelLabel = "Cancel rename",
            onCancel = onCancel,
            confirmLabel = "Save rename",
            onConfirm = onSave,
            confirmEnabled = title.isNotBlank(),
        )
    }
}

/**
 * Confirmation for removing one video. It takes the fixed area at the bottom of the screen; at
 * the largest text sizes ([fill]) the message scrolls above the two fixed actions.
 */
@Composable
private fun ColumnScope.LibraryRemovePanel(
    row: LibraryRowModel,
    stacked: Boolean,
    fill: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val message: @Composable ColumnScope.() -> Unit = {
        Text("Remove this video?", style = MaterialTheme.typography.headlineSmall)
        Text(
            libraryRemoveWarning(row),
            modifier = Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (fill) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = ScreenMargin, vertical = 8.dp),
            content = message,
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(start = ScreenMargin, end = ScreenMargin, top = if (fill) 12.dp else 20.dp, bottom = if (fill) 14.dp else 22.dp),
    ) {
        if (!fill) {
            message()
            Spacer(Modifier.height(16.dp))
        }
        ConfirmationButtons(
            stacked = stacked,
            cancelLabel = "Cancel remove",
            onCancel = onCancel,
            confirmLabel = "Confirm remove",
            onConfirm = onConfirm,
            destructive = true,
        )
    }
}

/** Cancel beside the confirming action, or under it at large text. */
@Composable
private fun ConfirmationButtons(
    stacked: Boolean,
    cancelLabel: String,
    onCancel: () -> Unit,
    confirmLabel: String,
    onConfirm: () -> Unit,
    confirmEnabled: Boolean = true,
    destructive: Boolean = false,
) {
    val cancel: @Composable (Modifier) -> Unit = { modifier ->
        OutlinedButton(
            onClick = onCancel,
            modifier = modifier.heightIn(min = PrimaryButtonHeight),
            contentPadding = CompactButtonPadding,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) { Text(cancelLabel, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface) }
    }
    val confirm: @Composable (Modifier) -> Unit = { modifier ->
        Button(
            onClick = onConfirm,
            enabled = confirmEnabled,
            modifier = modifier.heightIn(min = PrimaryButtonHeight),
            contentPadding = CompactButtonPadding,
            colors = if (destructive) {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                )
            } else {
                ButtonDefaults.buttonColors()
            },
        ) { Text(confirmLabel, textAlign = TextAlign.Center) }
    }
    if (stacked) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            confirm(Modifier.fillMaxWidth())
            cancel(Modifier.fillMaxWidth())
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing)) {
            cancel(Modifier.weight(1f))
            confirm(Modifier.weight(1f))
        }
    }
}

@Composable
private fun AddVideoButton(onAdd: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick = onAdd,
        modifier = modifier.heightIn(min = PrimaryButtonHeight),
        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 8.dp),
    ) {
        Text("Add video", style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp, lineHeight = 24.sp))
    }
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
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        AddVideoButton(
            onAdd,
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(start = ScreenMargin, end = ScreenMargin, top = 12.dp, bottom = 14.dp),
        )
    } else {
        Column(
            Modifier.weight(1f).fillMaxWidth().padding(start = ScreenMargin, end = ScreenMargin, bottom = 40.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            content()
            Spacer(Modifier.height(24.dp))
            AddVideoButton(onAdd)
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
            DownloadPlaceholder()
            Spacer(Modifier.height(20.dp))
        }
        val heading = MaterialTheme.typography.headlineSmall
        Text(
            if (searching) "No matching videos" else "Nothing saved yet",
            style = if (largest) {
                heading.copy(fontSize = 26.sp, lineHeight = 30.sp)
            } else {
                heading.copy(fontSize = 30.sp, lineHeight = 35.sp)
            },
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

/** An empty 16:9 frame with the download arrow: where the first video will be. */
@Composable
private fun DownloadPlaceholder() {
    val outline = MaterialTheme.colorScheme.outline
    Box(
        Modifier.size(width = 96.dp, height = 54.dp).drawBehind {
            drawRoundRect(
                color = outline,
                cornerRadius = CornerRadius(MidnightTransit.SmallRadius.toPx()),
                style = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
            )
        },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_download),
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal fun LibraryRowModel.matchesLibraryQuery(query: String): Boolean {
    val normalized = query.trim()
    return normalized.isBlank() || title.contains(normalized, ignoreCase = true) || detail.contains(normalized, ignoreCase = true)
}

@Composable private fun ColumnScope.RecoveryStatus(state: RecoveryUiState, diagnostic: String) {
    val context = LocalContext.current
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    val scroll = if (isLargestText()) Modifier.verticalScroll(rememberScrollState()) else Modifier
    Column(
        Modifier.weight(1f).fillMaxWidth().then(scroll).padding(horizontal = ScreenMargin),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(state.title, style = MaterialTheme.typography.headlineSmall)
        Text(
            state.message,
            modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LibraryDetailsPanel(details: CoreLibraryDetails, modifier: Modifier = Modifier, bounded: Boolean = true, onClose: () -> Unit) {
    // A tonal card with a fixed header: the Close action stays visible while the
    // bounded body (which may list many assets) scrolls inside the card.
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = ScreenMargin, vertical = 8.dp)
            .then(if (bounded) Modifier.heightIn(max = 320.dp) else Modifier),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(LibraryPanelPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically) {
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

private val LibraryPanelPadding = 12.dp

internal fun libraryDetailsSummary(details: CoreLibraryDetails): String {
    val title = SourceMetadataPolicy.title(details.displayTitle)
    val duration = details.durationMs?.let(DisplayFormat::duration) ?: "Unknown duration"
    val assetCount = details.assets.size
    return "$title · ${SourceMetadataPolicy.qualityLabel(details.qualityLabel)} · $duration · ${details.totalBytes} bytes · $assetCount ${if (assetCount == 1) "asset" else "assets"}"
}

private val PrimaryButtonHeight = 52.dp
