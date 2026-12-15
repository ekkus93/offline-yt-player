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

// The Downloads screen: filters, rows and their controls (split from LibraryDownloads.kt).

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
