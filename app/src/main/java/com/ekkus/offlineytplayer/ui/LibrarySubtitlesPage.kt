package com.ekkus.offlineytplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetails
import com.ekkus.offlineytplayer.coregateway.CoreSourceSubtitleChoice
import com.ekkus.offlineytplayer.coregateway.CoreSubtitleInventoryTrack
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.playback.NamedSubtitle
import com.ekkus.offlineytplayer.playback.SubtitleNames
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Subtitles of a video already in the Library (ADR 0008): add or remove them later. It follows
// the Audio languages page. Every saved track is optional, so nothing on it is locked.

/** One row of the page. [saved] is the inventory's account of a track this video records. */
internal data class LibrarySubtitleRow(
    val trackId: String,
    val name: String,
    val bytes: Long?,
    val saved: CoreSubtitleInventoryTrack? = null,
)

/** What a row says and allows. Only a saved and an offered row have a checkbox. */
internal enum class SubtitleRowStatus {
    Offered, Saved, Missing, Damaged, Inaccessible, Unsafe, Downloading, Paused, Failed, Canceled;

    val checkable: Boolean get() = this == Offered || this == Saved
}

internal fun subtitleRowStatus(row: LibrarySubtitleRow): SubtitleRowStatus {
    val track = row.saved ?: return SubtitleRowStatus.Offered
    when (track.fileState) {
        CoreAudioFileState.Present -> return SubtitleRowStatus.Saved
        CoreAudioFileState.UnsafePath -> return SubtitleRowStatus.Unsafe
        CoreAudioFileState.Inaccessible -> return SubtitleRowStatus.Inaccessible
        else -> Unit
    }
    return when (track.downloadState) {
        CoreDownloadState.FAILED -> SubtitleRowStatus.Failed
        CoreDownloadState.CANCELED -> SubtitleRowStatus.Canceled
        CoreDownloadState.PAUSED -> SubtitleRowStatus.Paused
        null, CoreDownloadState.COMPLETED -> when (track.fileState) {
            CoreAudioFileState.Damaged -> SubtitleRowStatus.Damaged
            CoreAudioFileState.NotSaved -> SubtitleRowStatus.Canceled
            else -> SubtitleRowStatus.Missing
        }
        else -> SubtitleRowStatus.Downloading
    }
}

/** A record whose file is confirmed gone or wrong can be removed; nothing else can from its row. */
internal fun subtitleRowRemovable(row: LibrarySubtitleRow): Boolean =
    (row.saved?.fileState == CoreAudioFileState.Missing || row.saved?.fileState == CoreAudioFileState.Damaged) &&
        subtitleRowStatus(row) !in setOf(SubtitleRowStatus.Downloading, SubtitleRowStatus.Paused)

/** "Repair" for stored subtitles, "Retry" for a failed download, or null. */
internal fun subtitleRowFetchLabel(row: LibrarySubtitleRow, offeredNow: Boolean?): String? {
    if (offeredNow == false) return null
    return when (subtitleRowStatus(row)) {
        SubtitleRowStatus.Missing, SubtitleRowStatus.Damaged -> "Repair"
        SubtitleRowStatus.Failed, SubtitleRowStatus.Canceled -> "Retry"
        else -> null
    }
}

/**
 * Every stored track whatever state its file is in, then those the source still offers. A stored
 * track is never offered as a new one, and nothing is offered while the stored ones cannot be read.
 */
internal fun librarySubtitleRows(
    row: LibraryRowModel,
    details: CoreLibraryDetails?,
    offered: List<CoreSourceSubtitleChoice>,
    locale: Locale = Locale.getDefault(),
): List<LibrarySubtitleRow> {
    val inventory = row.subtitleInventory ?: return emptyList()
    val stored = inventory.filter { it.trackId.isNotBlank() }.distinctBy { it.trackId }
    val have = stored.mapTo(mutableSetOf()) { it.trackId }
    val more = offered.filter { it.trackId.isNotBlank() && it.trackId !in have }.distinctBy { it.trackId }
    // One naming for the whole page, so a stored and an offered twin are told apart too.
    val names = SubtitleNames.names(
        stored.map { NamedSubtitle(it.trackId, it.language, it.displayName, it.autoGenerated) } +
            more.map { NamedSubtitle(it.trackId, it.language, it.label, it.autoGenerated) },
        locale,
    )
    fun storedBytes(trackId: String): Long? = details?.assets?.firstOrNull {
        // "subtitle:{language}:{trackId}", split as the core splits it.
        it.assetId.startsWith("subtitle:") && it.assetId.removePrefix("subtitle:").substringAfter(':') == trackId
    }?.bytes
    return stored.mapIndexed { index, track ->
        LibrarySubtitleRow(track.trackId, names[index], storedBytes(track.trackId) ?: track.sizeBytes, saved = track)
    } + more.mapIndexed { index, choice ->
        LibrarySubtitleRow(choice.trackId, names[stored.size + index], choice.estimatedBytes)
    }
}

/**
 * The second line of a row: what it costs, and for stored subtitles that cannot be shown what is
 * wrong with them. [offeredNow] is false only when the source was read and no longer lists them.
 */
internal fun librarySubtitleDetail(row: LibrarySubtitleRow, offeredNow: Boolean? = null): String {
    val size = row.bytes?.let(DisplayFormat::bytes)
    val gone = if (offeredNow == false) {
        " The video no longer offers these subtitles, so they can only be removed."
    } else {
        " Repair it or remove it."
    }
    return when (subtitleRowStatus(row)) {
        SubtitleRowStatus.Saved -> size ?: "On this phone"
        SubtitleRowStatus.Offered -> size ?: "Size unknown"
        SubtitleRowStatus.Missing -> "File is missing.$gone"
        SubtitleRowStatus.Damaged -> "File is damaged.$gone"
        SubtitleRowStatus.Inaccessible ->
            "This file can't be checked right now. It may still be on this phone. Try again later."
        SubtitleRowStatus.Unsafe -> "This file's location is unsafe. It can't be repaired or removed here."
        SubtitleRowStatus.Downloading -> when (row.saved?.downloadState) {
            CoreDownloadState.QUEUED -> "Waiting to download. See Downloads."
            CoreDownloadState.RETRY_WAIT -> "Waiting to retry. See Downloads."
            else -> "Downloading. See Downloads."
        }
        SubtitleRowStatus.Paused -> "Paused. See Downloads."
        SubtitleRowStatus.Failed -> "Download failed: ${audioFailureReason(row.saved?.downloadError)}"
        SubtitleRowStatus.Canceled -> "Download canceled."
    }
}

/** "2 subtitle tracks chosen" for the checked rows; the size only when every one states it. */
internal fun librarySubtitleTotal(rows: List<LibrarySubtitleRow>, checked: Set<String>): String {
    val chosen = rows.filter { it.trackId in checked }
    if (chosen.isEmpty()) return "No subtitles chosen"
    val count = if (chosen.size == 1) "1 subtitle track" else "${chosen.size} subtitle tracks"
    if (chosen.any { it.bytes == null }) return count
    return "$count, ${DisplayFormat.bytes(chosen.sumOf { it.bytes ?: 0L })}"
}

/** What the separate removal step asks, naming each track; [adding] are downloaded by it too. */
internal fun librarySubtitleRemovalQuestion(
    removing: List<LibrarySubtitleRow>,
    adding: List<LibrarySubtitleRow> = emptyList(),
): String {
    val names = removing.joinToString(", ") { it.name }
    val missing = removing.all {
        subtitleRowStatus(it) != SubtitleRowStatus.Saved && it.saved?.fileState == CoreAudioFileState.Missing
    }
    val question = if (missing) {
        val its = if (removing.size == 1) "Its file is" else "Their files are"
        "Remove $names subtitles from this video? $its already missing."
    } else {
        "Remove $names subtitles from this phone? The video stays."
    }
    if (adding.isEmpty()) return question
    return "$question ${adding.joinToString(", ") { it.name }} will be downloaded."
}

/** The heading above the rows when the removal step lists them one by one. */
internal fun librarySubtitleRemovalHeading(removing: List<LibrarySubtitleRow>): String {
    val count = if (removing.size == 1) "this subtitle track" else "these ${removing.size} subtitle tracks"
    val missing = removing.all {
        subtitleRowStatus(it) != SubtitleRowStatus.Saved && it.saved?.fileState == CoreAudioFileState.Missing
    }
    if (!missing) return "Remove $count from this phone? The video stays."
    val its = if (removing.size == 1) "Its file is" else "Their files are"
    return "Remove $count from this video? $its already missing."
}

/** The note below the rows, or null when the list says everything. */
internal fun librarySubtitleNote(readable: Boolean, offer: SubtitleOffer, rows: List<LibrarySubtitleRow>): String? {
    if (!readable) return "Saved subtitles could not be checked. Try again later."
    val nothingSaved = rows.none { it.saved != null }
    val saved = if (nothingSaved) "No subtitles are saved with this video. " else ""
    return when (offer) {
        SubtitleOffer.Looking -> saved + "Looking for more subtitles…"
        is SubtitleOffer.Failed -> saved + offer.reason
        is SubtitleOffer.Found -> if (rows.any { it.saved == null }) {
            saved.trim().ifEmpty { null }
        } else if (nothingSaved) {
            saved + "This source offers none."
        } else {
            "This source offers no other subtitles."
        }
    }
}

internal sealed interface SubtitleOffer {
    data object Looking : SubtitleOffer
    data class Found(val tracks: List<CoreSourceSubtitleChoice>) : SubtitleOffer
    data class Failed(val reason: String) : SubtitleOffer
}

private const val OfflineNote = "More subtitles could not be listed. Adding one needs a connection."

/** Below the rows and above them. Their own types, so no track id can collide with them. */
private data object SubtitleNoteKey : java.io.Serializable

private data object SubtitleResultKey : java.io.Serializable

@Composable
internal fun LibrarySubtitlesPage(
    row: LibraryRowModel,
    details: CoreLibraryDetails?,
    sourceGateway: AppSourceAnalysisGateway?,
    downloadGateway: AppDownloadControlGateway?,
    mutationGateway: () -> AppLibraryMutationGateway?,
    libraryRootPath: String?,
    changes: SubtitleChanges,
    onBack: () -> Unit,
) {
    val url = details?.canonicalUrl?.takeIf(String::isNotBlank)
    var offer by remember(row.id) { mutableStateOf<SubtitleOffer>(SubtitleOffer.Looking) }
    LaunchedEffect(row.id, url, sourceGateway) {
        offer = when {
            sourceGateway == null || downloadGateway == null ->
                SubtitleOffer.Failed("Adding subtitles is unavailable.")
            url == null -> SubtitleOffer.Failed("Adding subtitles needs the video's source link.")
            else -> try {
                val result = withContext(Dispatchers.IO) { sourceGateway.analyze(url) }
                val analysis = result.value
                if (analysis == null) {
                    val reason = result.error?.message?.let(SourceMetadataPolicy::diagnostic).orEmpty()
                    SubtitleOffer.Failed("$OfflineNote $reason".trim())
                } else {
                    SubtitleOffer.Found(analysis.subtitleOptions)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                SubtitleOffer.Failed(OfflineNote)
            }
        }
    }
    val found = (offer as? SubtitleOffer.Found)?.tracks
    val rows = librarySubtitleRows(row, details, found.orEmpty())
    fun offeredNow(subtitle: LibrarySubtitleRow): Boolean? =
        found?.let { tracks -> tracks.any { it.trackId == subtitle.trackId } }

    val allChanges by changes.changes.collectAsState()
    val mine = allChanges.filter { it.itemId == row.id }
    fun change(subtitle: LibrarySubtitleRow): SubtitleChange? = mine.firstOrNull { it.trackId == subtitle.trackId }
    val busy = mine.any { it.phase == SubtitleChangePhase.Starting }

    // The unconfirmed draft, kept by track id so it survives recreation.
    var unwanted by rememberSaveable(row.id) { mutableStateOf(arrayListOf<String>()) }
    var wanted by rememberSaveable(row.id) { mutableStateOf(arrayListOf<String>()) }
    // The track ids the removal step is asking about; nothing is deleted until it is confirmed.
    var confirming by rememberSaveable(row.id) { mutableStateOf(arrayListOf<String>()) }
    // The track ids the same step said it would download.
    var confirmingAdding by rememberSaveable(row.id) { mutableStateOf(arrayListOf<String>()) }
    // The control that asked, and the one to give focus back to as the removal step closes.
    var invoker by rememberSaveable(row.id) { mutableStateOf("") }
    var returnTo by remember(row.id) { mutableStateOf<String?>(null) }

    /** Asked for, and the inventory does not show its download yet. */
    fun requested(subtitle: LibrarySubtitleRow): Boolean {
        val asked = change(subtitle)?.takeIf { it.kind != SubtitleChangeKind.Remove } ?: return false
        return when (subtitleRowStatus(subtitle)) {
            SubtitleRowStatus.Offered -> asked.underway || asked.phase == SubtitleChangePhase.NotScheduled
            SubtitleRowStatus.Missing, SubtitleRowStatus.Damaged, SubtitleRowStatus.Failed,
            SubtitleRowStatus.Canceled,
            -> asked.underway
            else -> false
        }
    }

    fun checked(subtitle: LibrarySubtitleRow): Boolean = when (subtitleRowStatus(subtitle)) {
        SubtitleRowStatus.Saved -> subtitle.trackId !in unwanted
        SubtitleRowStatus.Offered -> subtitle.trackId in wanted
        else -> false
    }

    val checkedIds = rows.filter(::checked).map { it.trackId }.toSet()
    val removing = rows.filter {
        it.trackId in confirming && (subtitleRowRemovable(it) || subtitleRowStatus(it) == SubtitleRowStatus.Saved)
    }
    val adding = rows.filter { subtitleRowStatus(it) == SubtitleRowStatus.Offered && checked(it) && !requested(it) }
    val dropping = rows.filter { subtitleRowStatus(it) == SubtitleRowStatus.Saved && !checked(it) }
    val reviewing = confirming.isNotEmpty()
    // Only what was asked about, and is still all there, can be confirmed.
    val changed = reviewing && (
        removing.map { it.trackId }.toSet() != confirming.toSet() ||
            adding.map { it.trackId }.toSet() != confirmingAdding.toSet()
        )
    val scope = rememberCoroutineScope()

    fun ask(trackIds: List<String>, from: String) {
        confirming = ArrayList(trackIds)
        confirmingAdding = ArrayList(adding.map { it.trackId })
        invoker = from
    }

    fun dismiss() {
        returnTo = invoker
        confirming = arrayListOf()
    }

    @Composable
    fun focusFor(control: String): Modifier = returnFocus(returnTo == control) { returnTo = null }

    BackHandler(enabled = reviewing) { dismiss() }

    fun target(subtitle: LibrarySubtitleRow) = AudioTarget(subtitle.trackId, subtitle.name)

    fun apply() {
        when {
            dropping.isNotEmpty() -> ask(dropping.map { it.trackId }, ApplyControl)
            adding.isNotEmpty() -> {
                val outcome = changes.add(row.id, adding.map(::target), downloadGateway)
                wanted = arrayListOf()
                scope.launch { if (outcome.await()) onBack() }
            }
            else -> onBack()
        }
    }

    fun confirmRemoval() {
        if (changed) return
        val targets = removing.map(::target)
        val removal = changes.remove(row.id, targets, libraryRootPath, mutationGateway)
        val addition = adding.takeIf { it.isNotEmpty() }
            ?.let { changes.add(row.id, it.map(::target), downloadGateway) }
        unwanted = ArrayList(unwanted - targets.map { it.trackId }.toSet())
        wanted = arrayListOf()
        confirming = arrayListOf()
        scope.launch {
            val removed = removal.await()
            val added = addition?.await() ?: true
            if (removed && added) onBack()
        }
    }

    val notices = subtitleChangeNotices(mine)
    // The control that asked may be gone by now; the page's own action is always there.
    val gone = returnTo?.let { control ->
        control != ApplyControl && rows.none { RowControl + it.trackId == control && subtitleRowRemovable(it) }
    }
    if (!reviewing && gone == true) returnTo = ApplyControl
    val list = rememberLazyListState()
    // A result must not arrive above what the viewer can see.
    LaunchedEffect(notices) { if (notices.isNotEmpty()) list.animateScrollToItem(0) }

    val artwork = rememberLibraryArtwork(row.thumbnailPath)
    val glow = (artwork?.color ?: libraryTint(row.id)).copy(alpha = if (isLightGround()) 0.14f else 0.28f)
    Column(Modifier.fillMaxSize().videoGlow(glow)) {
        LibraryPageBar("Back to video details") { if (reviewing) dismiss() else onBack() }
        Column(Modifier.padding(horizontal = ScreenMargin)) {
            LibraryTitle("Subtitles")
            if (!isLargestText()) {
                Text(
                    SourceMetadataPolicy.title(row.title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (reviewing) {
            val listed = removing.size > 1 || adding.size > 1
            RemovalReview(
                when {
                    removing.isEmpty() -> ""
                    listed -> librarySubtitleRemovalHeading(removing)
                    else -> librarySubtitleRemovalQuestion(removing, adding)
                },
                listOf(
                    RemovalReviewSection(
                        "To be removed",
                        removing.takeIf { listed }.orEmpty().map {
                            val saved = subtitleRowStatus(it) == SubtitleRowStatus.Saved
                            val detail = removalRowDetail(it.saved?.fileState, saved, it.bytes)
                            RemovalReviewRow(it.trackId, it.name, detail)
                        },
                    ),
                    RemovalReviewSection(
                        "To be downloaded",
                        adding.takeIf { listed }.orEmpty().map {
                            RemovalReviewRow(it.trackId, it.name, librarySubtitleDetail(it))
                        },
                    ),
                ),
                changed,
                Modifier.weight(1f),
            )
        } else LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 12.dp),
            state = list,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (notices.isNotEmpty()) {
                item(key = SubtitleResultKey) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            notices.joinToString("\n"),
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (mine.any { !it.underway }) {
                            ProgramTextButton(
                                "Dismiss",
                                onClick = { changes.acknowledge(row.id) },
                                tone = GlassButtonTone.Quiet,
                            )
                        }
                    }
                }
            }
            items(rows, key = { it.trackId }) { subtitle ->
                val spoken = "${subtitle.name} subtitles"
                val queued = subtitle.saved?.takeIf {
                    change(subtitle)?.phase == SubtitleChangePhase.NotScheduled &&
                        it.downloadState == CoreDownloadState.QUEUED
                }
                val status = subtitleRowStatus(subtitle)
                when {
                    queued != null -> StoredAudioProblemRow(
                        subtitle.name,
                        "Queued, but Android could not start it.",
                        fetch = "Retry",
                        enabled = !busy,
                        onFetch = {
                            queued.downloadJobId?.let {
                                changes.schedule(row.id, queued.trackId, it, downloadGateway)
                            }
                        },
                        kind = "subtitles",
                        description = "$spoken, queued, but Android could not start it.",
                    )
                    requested(subtitle) -> StoredAudioProblemRow(
                        subtitle.name,
                        "Waiting to download. See Downloads.",
                        kind = "subtitles",
                        description = "$spoken, waiting to download. See Downloads.",
                    )
                    status.checkable -> LibraryCheckRow(
                        subtitle.name,
                        librarySubtitleDetail(subtitle),
                        checked = checked(subtitle),
                        enabled = !busy,
                        description = "$spoken, ${if (status == SubtitleRowStatus.Saved) "saved, " else ""}" +
                            librarySubtitleDetail(subtitle),
                    ) {
                        val id = subtitle.trackId
                        if (status == SubtitleRowStatus.Saved) {
                            unwanted = ArrayList(if (id in unwanted) unwanted - id else unwanted + id)
                        } else {
                            wanted = ArrayList(if (id in wanted) wanted - id else wanted + id)
                        }
                    }
                    else -> StoredAudioProblemRow(
                        subtitle.name,
                        librarySubtitleDetail(subtitle, offeredNow(subtitle)),
                        fetch = subtitleRowFetchLabel(subtitle, offeredNow(subtitle)),
                        removable = subtitleRowRemovable(subtitle),
                        enabled = !busy,
                        onFetch = {
                            changes.repair(
                                row.id,
                                target(subtitle),
                                libraryRootPath,
                                downloadGateway,
                                neverSaved = subtitle.saved?.fileState == CoreAudioFileState.NotSaved,
                            )
                        },
                        onRemove = { ask(listOf(subtitle.trackId), RowControl + subtitle.trackId) },
                        removeModifier = focusFor(RowControl + subtitle.trackId),
                        kind = "subtitles",
                        description = "$spoken, ${librarySubtitleDetail(subtitle, offeredNow(subtitle))}",
                    )
                }
            }
            librarySubtitleNote(row.subtitleInventory != null, offer, rows)?.let {
                item(key = SubtitleNoteKey) {
                    Text(
                        it,
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(start = ScreenMargin, end = ScreenMargin, top = 14.dp, bottom = 20.dp),
        ) {
            if (reviewing) {
                LibraryButtonPair(
                    stacked = isLargeText(),
                    cancelLabel = "Cancel removal",
                    onCancel = { dismiss() },
                    confirmLabel = "Confirm removal",
                    onConfirm = { confirmRemoval() },
                    confirmTone = GlassButtonTone.Destructive,
                    confirmEnabled = !busy && !changed,
                )
            } else {
                AudioFooterText(librarySubtitleTotal(rows, checkedIds))
                ProgramTextButton(
                    "Use these subtitles",
                    onClick = { apply() },
                    tone = GlassButtonTone.Primary,
                    modifier = Modifier.fillMaxWidth().then(focusFor(ApplyControl)),
                    enabled = !busy,
                    minHeight = 54.dp,
                )
            }
        }
    }
}
