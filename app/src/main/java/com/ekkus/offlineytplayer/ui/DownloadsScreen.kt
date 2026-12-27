package com.ekkus.offlineytplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.resilience.CorruptionRecoveryPolicy
import com.ekkus.offlineytplayer.R
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The Downloads screen: filters, rows and their controls (split from LibraryDownloads.kt).

internal object DownloadScreenPolicy {
    val Filters = listOf("All", "Active", "Paused", "Failed", "Completed", "Canceled")
    fun matchesFilter(row: DownloadRowModel, filter: String) = filter == "All" || row.state.name == filter
    fun legalActions(row: DownloadRowModel) = when (row.state) {
        DownloadUiState.Active -> listOf(DownloadRowAction.Pause, DownloadRowAction.Cancel)
        DownloadUiState.Paused -> listOf(DownloadRowAction.Resume, DownloadRowAction.Cancel)
        DownloadUiState.Failed -> listOfNotNull(
            if (DownloadPresentationPolicy.offersChooseAgain(row)) {
                DownloadRowAction.ChooseAgain
            } else {
                DownloadRowAction.Retry.takeIf { row.retryable }
            },
            DownloadRowAction.Remove,
        )
        DownloadUiState.Canceled -> listOf(DownloadRowAction.Remove)
        // Its video is in the Library, which is where it is removed.
        DownloadUiState.Completed -> emptyList()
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
    /**
     * The message that a stopped download was queued again, or that Android could not start it,
     * holds until that download starts. Returns the state to remember it by, or null once it is
     * out of date. The row reads as it did when stopped until the list is refreshed, so a stop
     * after it was seen queued is a new one.
     */
    fun queuedMessageState(rowId: String, remembered: String?, rows: List<DownloadRowModel>): String? {
        val row = rows.firstOrNull { it.id == rowId } ?: return null
        if (row.state == DownloadUiState.Active) {
            return row.state.name.takeIf { row.queued || row.waitingLabel != null }
        }
        return remembered.takeIf { it == row.state.name }
    }
    /** The value of the "Showing" row that stands in for the filters at the largest text. */
    fun showingLabel(filter: String, count: Int) = "$filter, $count ${if (count == 1) "download" else "downloads"}"
    fun detail(row: DownloadRowModel) = listOf(
        SourceMetadataPolicy.diagnostic(row.stateLabel),
        row.percent?.coerceIn(0, 100)?.let { "$it%" } ?: "Progress unknown",
        // A queued download of unknown size has none to report.
        row.size.takeIf { it.isNotEmpty() }?.let(SourceMetadataPolicy::diagnostic),
        SourceMetadataPolicy.diagnostic(row.speedLabel),
        SourceMetadataPolicy.diagnostic(row.etaLabel),
        // A failure the row's own line cannot name.
        row.takeIf { it.state == DownloadUiState.Failed }
            ?.let(DownloadPresentationPolicy::failureReason)?.let { "$ReasonLabel$it" },
    ).filterNotNull().joinToString(" · ")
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
    // Whether the message is a row's details, which tapping that row again puts away.
    var messageIsDetails by rememberSaveable { mutableStateOf(false) }
    // Whether the message holds until its download starts, whichever filter is on.
    var messageUntilStarted by rememberSaveable { mutableStateOf(false) }
    val rows = (state as? DownloadsScreenState.Ready)?.rows.orEmpty()
    val latestRows by rememberUpdatedState(rows)
    val clearMessage = {
        message = null
        messageRowId = null
        messageRowState = null
        messageIsDetails = false
        messageUntilStarted = false
    }
    val showMessage = { text: String, rowId: String ->
        messageIsDetails = false
        messageUntilStarted = false
        message = text
        messageRowId = rowId
        messageRowState = latestRows.firstOrNull { it.id == rowId }?.state?.name
    }
    LaunchedEffect(state, filter, messageRowId, messageRowState, messageUntilStarted) {
        val readyRows = (state as? DownloadsScreenState.Ready)?.rows ?: return@LaunchedEffect
        val rowId = messageRowId ?: return@LaunchedEffect
        if (messageUntilStarted) {
            val current = DownloadScreenPolicy.queuedMessageState(rowId, messageRowState, readyRows)
            if (current == null) clearMessage() else messageRowState = current
            return@LaunchedEffect
        }
        if (DownloadScreenPolicy.messageIsOutdated(rowId, messageRowState, readyRows) ||
            readyRows.any { it.id == rowId && !DownloadScreenPolicy.matchesFilter(it, filter) }
        ) {
            clearMessage()
        }
    }
    // The download whose missing files are being chosen; its screen stands in for the list.
    var choosingAgain by rememberSaveable { mutableStateOf<String?>(null) }
    choosingAgain?.let { jobId ->
        val ready = state as? DownloadsScreenState.Ready
        val row = ready?.rows?.firstOrNull { it.id == jobId }
        // Gone from the list: removed from its notification, say.
        if (ready != null && row == null) {
            LaunchedEffect(jobId) { choosingAgain = null }
        } else {
            ChooseAgainPage(
                jobId = jobId,
                videoTitle = row?.title.orEmpty(),
                gateway = controlGateway,
                onClose = { said ->
                    choosingAgain = null
                    said?.let {
                        showMessage(it, jobId)
                        messageUntilStarted = true
                    }
                },
            )
            return
        }
    }
    val visibleRows = rows.filter { DownloadScreenPolicy.matchesFilter(it, filter) }
    val largest = isLargestText()
    var choosingFilter by rememberSaveable { mutableStateOf(false) }
    val choosing = largest && choosingFilter && state is DownloadsScreenState.Ready
    BackHandler(enabled = choosing) { choosingFilter = false }

    val onAction: (DownloadRowModel, DownloadRowAction) -> Unit = { row, action ->
        val subject = DownloadPresentationPolicy.subject(row)
        val gateway = controlGateway
        if (action == DownloadRowAction.ChooseAgain) {
            clearMessage()
            choosingAgain = row.id
        } else if (gateway == null) {
            showMessage("Download control gateway is not connected for $subject.", row.id)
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
                        "${action.name} requested for $subject."
                    } else {
                        "${action.name} failed for $subject."
                    },
                    row.id,
                )
            }
        }
    }
    val onDetails: (DownloadRowModel) -> Unit = { selected ->
        if (messageIsDetails && messageRowId == selected.id) {
            clearMessage()
        } else {
            showMessage("${DownloadPresentationPolicy.subject(selected)}: ${DownloadScreenPolicy.detail(selected)}", selected.id)
            messageIsDetails = true
        }
    }
    val rowList: LazyListScope.() -> Unit = {
        items(visibleRows, key = { it.id }) { row ->
            DownloadRow(row, { onAction(row, it) }, { onDetails(row) })
        }
    }
    val emptyText = if (rows.isEmpty()) "No downloads yet" else "No downloads match the $filter filter"

    Column(Modifier.fillMaxSize().downloadsGlow()) {
        Column(Modifier.padding(start = 24.dp, top = 18.dp, end = 24.dp)) {
            ProgramScreenTitle("Downloads")
            // The largest text keeps only the title fixed; the "Showing" row says what is listed.
            if (!largest) {
                DownloadPresentationPolicy.summary(rows)?.let {
                    Text(it, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (!largest) {
            // The filters wrap onto extra lines and never scroll sideways (ADR 0005).
            FlowRow(
                Modifier.fillMaxWidth().padding(start = 24.dp, top = 8.dp, end = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DownloadScreenPolicy.Filters.forEach { value ->
                    DownloadsFilterButton(
                        label = value,
                        selected = filter == value,
                        enabled = state is DownloadsScreenState.Ready,
                        onClick = { filter = value },
                    )
                }
            }
            // Capped, so that a long reason cannot squeeze the list under it.
            message?.let {
                DownloadsMessage(it, clearMessage, Modifier.padding(horizontal = 24.dp, vertical = 4.dp), capped = true)
            }
        }
        when (state) {
            DownloadsScreenState.Loading -> RepositoryStatus("Loading download queue state…")
            is DownloadsScreenState.Unavailable -> RepositoryStatus(SourceMetadataPolicy.diagnostic(state.reason))
            is DownloadsScreenState.Failed -> RepositoryStatus(
                if (CorruptionRecoveryPolicy.blocksTheLibrary(state.message, state.temporary)) {
                    CorruptionRecoveryPolicy.SeeLibraryTab
                } else {
                    "Downloads repository failed: ${SourceMetadataPolicy.diagnostic(state.message)}"
                },
            )
            is DownloadsScreenState.Ready -> when {
                choosing -> LazyColumn(Modifier.weight(1f), contentPadding = ListPadding) {
                    items(DownloadScreenPolicy.Filters) { value ->
                        FilterOption(value, selected = filter == value) {
                            filter = value
                            choosingFilter = false
                        }
                    }
                }
                largest -> LazyColumn(
                    Modifier.weight(1f),
                    contentPadding = ListPadding,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "showing") {
                        ShowingRow(DownloadScreenPolicy.showingLabel(filter, visibleRows.size)) { choosingFilter = true }
                    }
                    // Part of the scrolling list here, so it is shown whole.
                    message?.let { text ->
                        item(key = "message") {
                            DownloadsMessage(text, clearMessage, Modifier.padding(horizontal = 8.dp), capped = false)
                        }
                    }
                    if (visibleRows.isEmpty()) {
                        item(key = "empty") { Text(emptyText, Modifier.padding(8.dp)) }
                    }
                    rowList()
                }
                visibleRows.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
                    Text(emptyText)
                }
                else -> LazyColumn(
                    Modifier.weight(1f),
                    contentPadding = ListPadding,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = rowList,
                )
            }
        }
    }
}

private const val ReasonLabel = "Reason: "
private const val ReasonSeparator = " · $ReasonLabel"

private val ListPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 8.dp)

/** Number of downloads that need the user's attention (failed); drives the Downloads nav badge. */
internal fun DownloadsScreenState.attentionCount(): Int =
    (this as? DownloadsScreenState.Ready)?.rows?.count { it.state == DownloadUiState.Failed } ?: 0

/** What happened, or a row's details, with its failure's reason on lines of its own. */
@Composable private fun DownloadsMessage(text: String, onDismiss: () -> Unit, modifier: Modifier, capped: Boolean) {
    val reasonAt = text.lastIndexOf(ReasonSeparator)
    val large = isLargeText()
    val lines = listOfNotNull(
        (if (reasonAt < 0) text else text.substring(0, reasonAt)) to if (large) 2 else 3,
        if (reasonAt < 0) null else text.substring(reasonAt + ReasonSeparator.length - ReasonLabel.length) to 2,
    )
    // Dismiss sits beside the words, so it takes no height from the list.
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            lines.forEach { (line, limit) ->
                Text(
                    line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (capped) limit else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onDismiss) {
            Icon(painterResource(R.drawable.ic_close), contentDescription = "Dismiss", modifier = Modifier.size(20.dp))
        }
    }
}

@Composable private fun ShowingRow(value: String, onClick: () -> Unit) {
    DownloadsPanel(onClick = onClick, onClickLabel = "Choose which downloads to show") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Showing", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.titleMedium)
            }
            Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null)
        }
    }
}

@Composable private fun FilterOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        RadioButton(selected = selected, onClick = null)
    }
}

/** One download as a panel: the video, what is happening to it, and what can be done. */
@Composable private fun DownloadRow(row: DownloadRowModel, onAction: (DownloadRowAction) -> Unit, onDetails: () -> Unit) {
    val largest = isLargestText()
    val actions = DownloadScreenPolicy.legalActions(row)
    DownloadsPanel(onClick = onDetails, onClickLabel = "Details") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!largest) DownloadThumbnail(row, Modifier.size(width = 84.dp, height = 52.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    SourceMetadataPolicy.title(row.title),
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp, lineHeight = 22.sp),
                    maxLines = if (isLargeText()) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                DownloadStatus(row, largest)
            }
        }
        when (row.state) {
            DownloadUiState.Active, DownloadUiState.Paused -> DownloadProgress(row, actions, largest, onAction)
            DownloadUiState.Failed, DownloadUiState.Canceled -> StoppedActions(actions, onAction)
            DownloadUiState.Completed -> Unit
        }
    }
}

@Composable private fun DownloadStatus(row: DownloadRowModel, largest: Boolean) {
    val icon = when (row.state) {
        DownloadUiState.Failed -> R.drawable.ic_error
        DownloadUiState.Completed -> R.drawable.ic_check
        else -> null
    }
    val color = when (row.state) {
        DownloadUiState.Failed -> MaterialTheme.colorScheme.error
        // The teal for small text.
        DownloadUiState.Completed -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        icon?.let { Icon(painterResource(it), contentDescription = null, modifier = Modifier.size(15.dp), tint = color) }
        Text(
            if (largest) DownloadPresentationPolicy.compactStatusLine(row) else DownloadPresentationPolicy.statusLine(row),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
            color = color,
        )
    }
}

/** The progress bar and the row's buttons; at the largest text the buttons take their own line. */
@Composable private fun DownloadProgress(
    row: DownloadRowModel,
    actions: List<DownloadRowAction>,
    largest: Boolean,
    onAction: (DownloadRowAction) -> Unit,
) {
    val percent = row.percent?.coerceIn(0, 100)
    val buttons: @Composable () -> Unit = {
        actions.forEach { action ->
            DownloadsActionButton(
                icon = painterResource(downloadActionIcon(action)),
                contentDescription = action.name,
                onClick = { onAction(action) },
                height = if (largest) 48.dp else 40.dp,
            )
        }
    }
    val bar: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier.height(6.dp).clip(RoundedCornerShape(3.dp)).background(downloadsTrackColor())) {
            val color = if (row.state == DownloadUiState.Active) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.outline
            Box(Modifier.fillMaxHeight().fillMaxWidth((percent ?: 0) / 100f).clip(RoundedCornerShape(3.dp)).background(color))
        }
    }
    if (largest) {
        bar(Modifier.fillMaxWidth().padding(top = 8.dp))
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) { buttons() }
    } else {
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            bar(Modifier.weight(1f))
            if (percent != null) {
                Text(
                    "$percent%",
                    Modifier.widthIn(min = 36.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    maxLines = 1,
                )
            }
            buttons()
        }
    }
}

/** Retry or Choose again joined to Remove, or Remove alone: it takes the download and its partial files away. */
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun StoppedActions(actions: List<DownloadRowAction>, onAction: (DownloadRowAction) -> Unit) {
    val first = actions.firstOrNull { it == DownloadRowAction.Retry || it == DownloadRowAction.ChooseAgain }
    // Wraps rather than squeezes the labels when large text makes the pair wider than the panel.
    FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        first?.let { action ->
            DownloadsLabelButton(
                text = if (action == DownloadRowAction.ChooseAgain) "Choose again" else "Retry",
                icon = painterResource(downloadActionIcon(action)),
                onClick = { onAction(action) },
                shape = RoundedCornerShape(topStart = 10.dp, topEnd = 5.dp, bottomEnd = 5.dp, bottomStart = 10.dp),
            )
        }
        if (DownloadRowAction.Remove in actions) {
            // Joined to the first button, its near side is squared off.
            val near = if (first != null) 5.dp else 10.dp
            DownloadsLabelButton(
                text = "Remove",
                icon = painterResource(R.drawable.ic_delete),
                onClick = { onAction(DownloadRowAction.Remove) },
                shape = RoundedCornerShape(topStart = near, topEnd = 10.dp, bottomEnd = 10.dp, bottomStart = near),
                destructive = true,
            )
        }
    }
}

/** Test tag of a row's decoded artwork, followed by the row's id. */
internal const val DownloadThumbnailLoadedTag = "download-thumbnail-loaded:"

/** Rows are small, so their artwork is decoded far below the Library's size. */
internal const val DownloadThumbnailTargetEdge = 160

/**
 * The video's thumbnail when the phone has one, over a 16:9 tile tinted from the id like the
 * Library's; dimmed unless actively downloading.
 */
@Composable private fun DownloadThumbnail(row: DownloadRowModel, modifier: Modifier) {
    val tint = libraryTint(row.id)
    val alpha = if (row.state == DownloadUiState.Active) 1f else 0.7f
    val artwork = rememberLibraryArtwork(row.thumbnailPath, DownloadThumbnailTargetEdge)
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(tint.copy(alpha = alpha))) {
        artwork?.let {
            Image(
                it.image,
                contentDescription = null,
                modifier = Modifier.fillMaxSize().testTag(DownloadThumbnailLoadedTag + row.id),
                contentScale = ContentScale.Crop,
                alpha = alpha,
            )
        }
    }
}

private fun downloadActionIcon(action: DownloadRowAction): Int = when (action) {
    DownloadRowAction.Pause -> R.drawable.ic_pause_fill1
    DownloadRowAction.Resume -> R.drawable.ic_play_arrow
    DownloadRowAction.Retry, DownloadRowAction.ChooseAgain -> R.drawable.ic_refresh
    DownloadRowAction.Cancel -> R.drawable.ic_close
    DownloadRowAction.Remove -> R.drawable.ic_delete
}
