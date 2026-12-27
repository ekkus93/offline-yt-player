package com.ekkus.offlineytplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.R
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreAudioInventoryTrack
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.AppLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetails
import com.ekkus.offlineytplayer.coregateway.CoreSourceAudioTrack
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.playback.AudioTrackKey
import com.ekkus.offlineytplayer.playback.AudioTrackNames
import com.ekkus.offlineytplayer.playback.NamedAudioTrack
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Audio languages of a video already in the Library (ADR 0008): add or remove them later.

/**
 * One row of the page. A stored row is recorded for this video already, or has its own
 * download; the others can be added. [saved] is the inventory's account of a stored extra.
 */
internal data class LibraryAudioRow(
    val key: AudioTrackKey,
    val name: String,
    val bytes: Long?,
    val stored: Boolean,
    val saved: CoreAudioInventoryTrack? = null,
) {
    val original: Boolean get() = key == AudioTrackKey.Original
}

/** What a row says and allows. Only the original, a saved and an offered row have a checkbox. */
internal enum class AudioRowStatus {
    Original, Offered, Saved, Missing, Damaged, Inaccessible, Unsafe, Downloading, Paused, Failed, Canceled;

    val checkable: Boolean get() = this == Original || this == Offered || this == Saved
}

internal fun audioRowStatus(row: LibraryAudioRow): AudioRowStatus {
    if (row.original) return AudioRowStatus.Original
    if (!row.stored) return AudioRowStatus.Offered
    val track = row.saved ?: return AudioRowStatus.Saved
    when (track.fileState) {
        CoreAudioFileState.Present -> return AudioRowStatus.Saved
        CoreAudioFileState.UnsafePath -> return AudioRowStatus.Unsafe
        CoreAudioFileState.Inaccessible -> return AudioRowStatus.Inaccessible
        else -> Unit
    }
    return when (track.downloadState) {
        CoreDownloadState.FAILED -> AudioRowStatus.Failed
        CoreDownloadState.CANCELED -> AudioRowStatus.Canceled
        CoreDownloadState.PAUSED -> AudioRowStatus.Paused
        null, CoreDownloadState.COMPLETED -> when (track.fileState) {
            CoreAudioFileState.Damaged -> AudioRowStatus.Damaged
            CoreAudioFileState.NotSaved -> AudioRowStatus.Canceled
            else -> AudioRowStatus.Missing
        }
        else -> AudioRowStatus.Downloading
    }
}

/** A record whose file is confirmed gone or wrong can be removed; nothing else can from its row. */
internal fun audioRowRemovable(row: LibraryAudioRow): Boolean =
    !row.original && (row.saved?.fileState == CoreAudioFileState.Missing || row.saved?.fileState == CoreAudioFileState.Damaged) &&
        audioRowStatus(row) !in setOf(AudioRowStatus.Downloading, AudioRowStatus.Paused)

/** "Repair" for a stored language, "Retry" for a failed download, or null. */
internal fun audioRowFetchLabel(row: LibraryAudioRow, offeredNow: Boolean?): String? {
    if (offeredNow == false) return null
    return when (audioRowStatus(row)) {
        AudioRowStatus.Missing, AudioRowStatus.Damaged -> "Repair"
        AudioRowStatus.Failed, AudioRowStatus.Canceled -> "Retry"
        else -> null
    }
}

/** A download's reason, already redacted and bounded, with what to do when space ran out. */
internal fun audioFailureReason(raw: String?): String {
    if (raw.isNullOrBlank()) return "something went wrong"
    val reason = SourceMetadataPolicy.diagnostic(raw).trim().trimEnd('.')
    val lower = reason.lowercase(Locale.ROOT)
    val full = "not enough" in lower && ("storage" in lower || "space" in lower) ||
        "no space left" in lower || "disk full" in lower
    return if (full) "not enough storage space. Free some space, then try again." else reason
}

/** The note below the rows. Its own type, so no track id can collide with it. */
private data object LibraryAudioNoteKey : java.io.Serializable

/** The results above the rows. */
private data object LibraryAudioResultKey : java.io.Serializable

/**
 * The original, then every stored language whatever state its file is in, then those the source
 * still offers. A stored language is never offered as a new one, and nothing is offered while
 * the stored ones cannot be read.
 */
internal fun libraryAudioRows(
    row: LibraryRowModel,
    details: CoreLibraryDetails?,
    offered: List<CoreSourceAudioTrack>,
    locale: Locale = Locale.getDefault(),
): List<LibraryAudioRow> {
    val stored = row.storedAudio
    fun storedBytes(trackId: String): Long? = details?.assets?.firstOrNull {
        // "audio:{language}:{trackId}", split as the core splits it.
        it.assetId.startsWith("audio:") && it.assetId.removePrefix("audio:").substringAfter(':') == trackId
    }?.bytes
    val inventory = row.audioInventory.orEmpty().filter { it.trackId.isNotBlank() }.distinctBy { it.trackId }
    val listed = inventory.mapTo(mutableSetOf()) { it.trackId }
    val extras = inventory.map { NamedAudioTrack(it.trackId, it.language, it.displayName) to it } +
        stored.extraTracks.filter { it.trackId.isNotBlank() && it.trackId !in listed }.distinctBy { it.trackId }
            .map { NamedAudioTrack(it.trackId, it.language, it.displayName) to null }
    val have = extras.mapTo(mutableSetOf()) { it.first.trackId }
    val more = if (row.audioInventory == null) {
        emptyList()
    } else {
        offered.filter { !it.isOriginal && it.trackId !in have }.distinctBy { it.trackId }
    }
    // One naming for the whole page, so a stored and an offered twin are told apart too.
    val names = AudioTrackNames.names(
        row.id,
        listOf(NamedAudioTrack(null, stored.originalLanguage, stored.originalDisplayName)) +
            extras.map { it.first } +
            more.map { NamedAudioTrack(it.trackId, it.language, it.displayName) },
        locale,
    )
    // A language added now arrives beside the stored original, so its container picks the stream.
    val originalContainer = details?.assets?.firstOrNull { it.assetId == "audio" }
        ?.relativePath?.substringAfterLast('.', "")?.takeIf(String::isNotEmpty)
    val original = LibraryAudioRow(
        key = AudioTrackKey.Original,
        name = names.first(),
        // The stored original audio file, when it is separate from the video.
        bytes = details?.assets?.firstOrNull { it.assetId == "audio" }?.bytes,
        stored = true,
    )
    return listOf(original) +
        extras.mapIndexed { index, (named, track) ->
            val trackId = named.trackId.orEmpty()
            LibraryAudioRow(
                AudioTrackKey.Extra(trackId),
                names[1 + index],
                storedBytes(trackId) ?: track?.sizeBytes,
                stored = true,
                saved = track,
            )
        } +
        more.mapIndexed { index, it ->
            val bytes = sizeBesideOriginal(it.estimatedBytes, it.containerSizes, originalContainer)
            LibraryAudioRow(AudioTrackKey.Extra(it.trackId), names[1 + extras.size + index], bytes, stored = false)
        }
}

/**
 * The second line of a row: what it costs, for the original why it cannot be unchecked, and
 * for a stored language that cannot be played what is wrong with it. [offeredNow] is false
 * only when the source was read and no longer lists the track.
 */
internal fun libraryAudioDetail(row: LibraryAudioRow, offeredNow: Boolean? = null): String {
    val size = row.bytes?.let(DisplayFormat::bytes)
    val gone = if (offeredNow == false) {
        " The video no longer offers this language, so it can only be removed."
    } else {
        " Repair it or remove it."
    }
    return when (audioRowStatus(row)) {
        AudioRowStatus.Original -> "Original, always kept, ${size ?: "size unknown"}"
        AudioRowStatus.Saved -> size ?: "On this phone"
        AudioRowStatus.Offered -> size ?: "Size unknown"
        AudioRowStatus.Missing -> "File is missing.$gone"
        AudioRowStatus.Damaged -> "File is damaged.$gone"
        AudioRowStatus.Inaccessible ->
            "This file can't be checked right now. It may still be on this phone. Try again later."
        AudioRowStatus.Unsafe -> "This file's location is unsafe. It can't be repaired or removed here."
        AudioRowStatus.Downloading -> when (row.saved?.downloadState) {
            CoreDownloadState.QUEUED -> "Waiting to download. See Downloads."
            CoreDownloadState.RETRY_WAIT -> "Waiting to retry. See Downloads."
            else -> "Downloading. See Downloads."
        }
        AudioRowStatus.Paused -> "Paused. See Downloads."
        AudioRowStatus.Failed -> "Download failed: ${audioFailureReason(row.saved?.downloadError)}"
        AudioRowStatus.Canceled -> "Download canceled."
    }
}

/**
 * What a removal beside an addition waits for. Null unless the draft has both: additions are
 * made first, and the unchecked languages stay until their removal is confirmed on its own.
 */
internal fun libraryAudioReplacementNote(adding: List<String>, keeping: List<String>): String? {
    if (adding.isEmpty() || keeping.isEmpty()) return null
    val stays = if (keeping.size == 1) "stays" else "stay"
    val them = if (keeping.size == 1) "it" else "them"
    val downloaded = if (adding.size == 1) "is" else "are"
    return "${adding.joinToString(", ")} $downloaded downloaded first. " +
        "${keeping.joinToString(", ")} $stays on this phone until you remove $them."
}

/** The languages asked for that are not on this phone yet, leaving out those being removed. */
private fun libraryAudioUnsaved(changes: List<AudioChange>, removing: List<String>): List<AudioChange> = changes.filter {
    it.kind != AudioChangeKind.Remove && it.phase != AudioChangePhase.Done && it.trackId !in removing
}

/**
 * Warns beside a removal that a language asked for is not on this phone yet. The tracks being
 * removed do not count, even when their own repair failed.
 */
internal fun libraryAudioUnsavedNote(changes: List<AudioChange>, removing: List<String>): String {
    val unsaved = libraryAudioUnsaved(changes, removing).map { it.name }
    if (unsaved.isEmpty()) return ""
    return " ${unsaved.joinToString(", ")} ${if (unsaved.size == 1) "is" else "are"} not saved yet."
}

/** "2 languages, 78 MB of audio" for the checked rows; "size unknown" unless every one states it. */
internal fun libraryAudioTotal(rows: List<LibraryAudioRow>, checked: Set<AudioTrackKey>): String {
    val chosen = rows.filter { it.original || it.key in checked }
    val count = if (chosen.size == 1) "1 language" else "${chosen.size} languages"
    val total = sumSizes(chosen.map { it.bytes }) ?: return "$count, size unknown"
    return "$count, ${DisplayFormat.bytes(total)} of audio"
}

/** Names what confirming will delete, or null when nothing is. */
internal fun libraryAudioRemovalWarning(rows: List<LibraryAudioRow>, checked: Set<AudioTrackKey>): String? {
    val gone = rows.filter { audioRowStatus(it) == AudioRowStatus.Saved && it.key !in checked }.map { it.name }
    if (gone.isEmpty()) return null
    val verb = if (gone.size == 1) "is" else "are"
    return "${gone.joinToString(", ")} $verb deleted from this phone."
}

/** What the separate removal step asks, naming each track and the space its file takes. */
internal fun libraryAudioRemovalQuestion(removing: List<LibraryAudioRow>): String {
    val names = removing.joinToString(", ") { it.name }
    if (removing.all { audioRowStatus(it) != AudioRowStatus.Saved && it.saved?.fileState == CoreAudioFileState.Missing }) {
        val its = if (removing.size == 1) "Its file is" else "Their files are"
        return "Remove $names from this video? $its already missing."
    }
    val saved = removing.filter { audioRowStatus(it) == AudioRowStatus.Saved }
    val frees = saved.takeIf { it.isNotEmpty() && it.all { row -> row.bytes != null } }
        ?.let { " Frees ${DisplayFormat.bytes(saved.sumOf { row -> row.bytes ?: 0L })}." }
    return "Remove $names from this phone?${frees.orEmpty()}"
}

/** The heading above the rows when the removal step names more than one language. */
internal fun libraryAudioRemovalHeading(removing: List<LibraryAudioRow>): String {
    val count = "these ${removing.size} languages"
    if (removing.all { audioRowStatus(it) != AudioRowStatus.Saved && it.saved?.fileState == CoreAudioFileState.Missing }) {
        return "Remove $count from this video? Their files are already missing."
    }
    val saved = removing.filter { audioRowStatus(it) == AudioRowStatus.Saved }
    val frees = saved.takeIf { it.isNotEmpty() && it.all { row -> row.bytes != null } }
        ?.let { " Frees ${DisplayFormat.bytes(saved.sumOf { row -> row.bytes ?: 0L })}." }
    return "Remove $count from this phone?${frees.orEmpty()} The original audio stays."
}

/** What happens to one track the removal step names. */
internal fun removalRowDetail(fileState: CoreAudioFileState?, saved: Boolean, bytes: Long?): String = when {
    saved -> "Deleted from this phone.${bytes?.let { " Frees ${DisplayFormat.bytes(it)}." }.orEmpty()}"
    fileState == CoreAudioFileState.Missing -> "File is already missing. It is removed from this video."
    else -> "File is damaged. It is deleted from this phone."
}

private sealed interface Offer {
    data object Looking : Offer
    data class Found(val tracks: List<CoreSourceAudioTrack>) : Offer
    data class Failed(val reason: String) : Offer
}

@Composable
internal fun LibraryAudioPage(
    row: LibraryRowModel,
    details: CoreLibraryDetails?,
    sourceGateway: AppSourceAnalysisGateway?,
    downloadGateway: AppDownloadControlGateway?,
    mutationGateway: () -> AppLibraryMutationGateway?,
    libraryRootPath: String?,
    changes: AudioLanguageChanges,
    onBack: () -> Unit,
) {
    val url = details?.canonicalUrl?.takeIf(String::isNotBlank)
    var offer by remember(row.id) { mutableStateOf<Offer>(Offer.Looking) }
    LaunchedEffect(row.id, url, sourceGateway) {
        offer = when {
            sourceGateway == null || downloadGateway == null -> Offer.Failed("Adding languages is unavailable.")
            url == null -> Offer.Failed("Adding languages needs the video's source link.")
            else -> try {
                val result = withContext(Dispatchers.IO) { sourceGateway.analyze(url) }
                val analysis = result.value
                if (analysis == null) {
                    Offer.Failed(
                        "More languages could not be listed. Adding one needs a connection. " +
                            SourceMetadataPolicy.diagnostic(result.error?.message.orEmpty()),
                    )
                } else {
                    Offer.Found(analysis.audioTracks)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Offer.Failed("More languages could not be listed. Adding one needs a connection.")
            }
        }
    }
    val found = (offer as? Offer.Found)?.tracks
    val rows = libraryAudioRows(row, details, found.orEmpty())
    fun offeredNow(audio: LibraryAudioRow): Boolean? =
        found?.let { tracks -> tracks.any { !it.isOriginal && it.trackId == audio.key.trackId } }

    val allChanges by changes.log.changes.collectAsState()
    val mine = allChanges.filter { it.itemId == row.id }
    fun change(audio: LibraryAudioRow): AudioChange? = mine.firstOrNull { it.trackId == audio.key.trackId }
    val busy = mine.any { it.phase == AudioChangePhase.Starting }
    val allReplacements by changes.log.replacements.collectAsState()
    val replacements = allReplacements.filter { it.itemId == row.id }
    val inventory = row.audioInventory

    // The unconfirmed draft, kept by track id so it survives recreation.
    var unwanted by rememberSaveable(row.id) { mutableStateOf(arrayListOf<String>()) }
    var wanted by rememberSaveable(row.id) { mutableStateOf(arrayListOf<String>()) }
    // The track ids the removal step is asking about; nothing is deleted until it is confirmed.
    var confirming by rememberSaveable(row.id) { mutableStateOf(arrayListOf<String>()) }
    // The languages that replaced it when it was asked, as they were shown.
    var confirmingRequired by rememberSaveable(row.id) { mutableStateOf(arrayListOf<String>()) }
    // The control that asked, and the one to give focus back to as the removal step closes.
    var invoker by rememberSaveable(row.id) { mutableStateOf("") }
    var returnTo by remember(row.id) { mutableStateOf<String?>(null) }
    // Whether that removal was offered because other languages replace the one in question.
    var confirmingReplaced by rememberSaveable(row.id) { mutableStateOf(false) }
    val replacing = replacements.firstOrNull { confirmingReplaced && it.old.trackId in confirming }
    // A replacement lost while the viewer decides takes the confirmation away again.
    val blocked = replacing != null && !audioReplacementReady(replacing, inventory)

    fun ask(trackIds: List<String>, replaced: Boolean = false, from: String = "") {
        confirming = ArrayList(trackIds)
        confirmingReplaced = replaced
        confirmingRequired = ArrayList(
            replacements.firstOrNull { replaced && it.old.trackId in trackIds }?.required.orEmpty().map { it.trackId },
        )
        invoker = from
    }

    fun dismiss() {
        returnTo = invoker
        ask(emptyList())
    }

    @Composable
    fun focusFor(control: String): Modifier = returnFocus(returnTo == control) { returnTo = null }

    /**
     * Asked for, and the inventory does not show its download yet: not to be asked for a second
     * time.
     */
    fun requested(audio: LibraryAudioRow): Boolean {
        val asked = change(audio)?.takeIf { it.kind != AudioChangeKind.Remove } ?: return false
        return when (audioRowStatus(audio)) {
            AudioRowStatus.Offered -> asked.underway || asked.phase == AudioChangePhase.NotScheduled
            AudioRowStatus.Missing, AudioRowStatus.Damaged, AudioRowStatus.Failed, AudioRowStatus.Canceled -> asked.underway
            else -> false
        }
    }

    fun checked(audio: LibraryAudioRow): Boolean = when (audioRowStatus(audio)) {
        AudioRowStatus.Original -> true
        AudioRowStatus.Saved -> audio.key.trackId !in unwanted
        AudioRowStatus.Offered -> audio.key.trackId in wanted
        else -> false
    }

    val checkedKeys = rows.filter(::checked).map { it.key }.toSet()
    val removing = rows.filter {
        // A replaced language is only ever asked about while its requirement is still known.
        (!confirmingReplaced || replacing != null) && it.key.trackId in confirming &&
            (audioRowRemovable(it) || audioRowStatus(it) == AudioRowStatus.Saved)
    }
    val adding = rows.filter { audioRowStatus(it) == AudioRowStatus.Offered && checked(it) && !requested(it) }
    val dropping = rows.filter { audioRowStatus(it) == AudioRowStatus.Saved && !checked(it) }
    val reviewing = confirming.isNotEmpty() && (!confirmingReplaced || replacing != null)
    // Only what was asked about, and is still all there, can be confirmed.
    val changed = reviewing && (
        removing.map { it.key.trackId.orEmpty() }.toSet() != confirming.toSet() ||
            replacing != null && replacing.required.map { it.trackId } != confirmingRequired
        )
    val scope = rememberCoroutineScope()
    BackHandler(enabled = reviewing) { dismiss() }

    fun target(audio: LibraryAudioRow) = AudioTarget(audio.key.trackId.orEmpty(), audio.name)

    fun apply() {
        if (adding.isEmpty() && dropping.isEmpty()) {
            onBack()
            return
        }
        if (adding.isEmpty()) {
            ask(dropping.mapNotNull { it.key.trackId }, from = ApplyControl)
            return
        }
        // Additions only. What was unchecked is kept and offered for removal once they are saved.
        val outcome = changes.add(row.id, adding.map(::target), dropping.map(::target), downloadGateway)
        wanted = arrayListOf()
        unwanted = arrayListOf()
        scope.launch { if (outcome.await()) onBack() }
    }

    fun confirmRemoval() {
        if (changed) return
        val targets = removing.map(::target)
        val outcome = if (confirmingReplaced) {
            // Checked again here, and by the core as it deletes.
            val current = replacing?.takeIf { audioReplacementReady(it, row.audioInventory) } ?: return
            changes.removeReplaced(current, libraryRootPath, mutationGateway)
        } else {
            changes.remove(row.id, targets, libraryRootPath, mutationGateway)
        }
        unwanted = ArrayList(unwanted - targets.map { it.trackId }.toSet())
        ask(emptyList())
        scope.launch { if (outcome.await()) onBack() }
    }

    val notices = audioChangeNotices(mine, replacements, inventory)
    val ready = audioRemovalsReady(replacements, inventory)
        .filter { offered -> rows.any { it.key.trackId == offered.old.trackId } }
    // The control that asked may be gone by now; the page's own action is always there.
    val gone = returnTo?.let { control ->
        control != ApplyControl && rows.none { RowControl + it.key.trackId == control && audioRowRemovable(it) } &&
            ready.none { ReplacedControl + it.old.trackId == control }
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
            LibraryTitle("Audio languages")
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
            val question = when {
                blocked && replacing != null -> audioRemovalBlockedWarning(replacing, inventory)
                removing.size == 1 -> libraryAudioRemovalQuestion(removing) +
                    libraryAudioUnsavedNote(mine, removing.mapNotNull { it.key.trackId })
                removing.size > 1 -> libraryAudioRemovalHeading(removing)
                else -> ""
            }
            val listed = removing.takeIf { it.size > 1 }.orEmpty()
            val unsaved = if (listed.isEmpty() || blocked) {
                emptyList()
            } else {
                libraryAudioUnsaved(mine, listed.mapNotNull { it.key.trackId })
            }
            RemovalReview(
                question,
                listOf(
                    RemovalReviewSection(
                        "To be removed",
                        listed.map {
                            val saved = audioRowStatus(it) == AudioRowStatus.Saved
                            val detail = removalRowDetail(it.saved?.fileState, saved, it.bytes)
                            RemovalReviewRow(it.key.trackId.orEmpty(), it.name, detail)
                        },
                    ),
                    RemovalReviewSection(
                        "Replaced by",
                        replacing?.let { audioReplacementStates(it, inventory) }.orEmpty().map { (target, state) ->
                            RemovalReviewRow(target.trackId, target.name, state)
                        },
                    ),
                    RemovalReviewSection(
                        "Not saved yet",
                        unsaved.map { RemovalReviewRow(it.trackId, it.name, "Not on this phone yet.") },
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
                item(key = LibraryAudioResultKey) {
                    AudioResults(
                        notices,
                        removable = ready.map { it.old },
                        onRemove = { ask(listOf(it.trackId), replaced = true, from = ReplacedControl + it.trackId) },
                        removeModifier = { focusFor(ReplacedControl + it.trackId) },
                        onDismiss = { changes.log.acknowledge(row.id, inventory) }
                            .takeIf { audioResultsDismissable(mine, replacements, inventory) },
                    )
                }
            }
            items(rows, key = { it.key }) { audio ->
                val waiting = change(audio)
                val queued = audio.saved?.takeIf {
                    waiting?.phase == AudioChangePhase.NotScheduled && it.downloadState == CoreDownloadState.QUEUED
                }
                when {
                    queued != null -> StoredAudioProblemRow(
                        audio.name,
                        "Queued, but Android could not start it.",
                        fetch = "Retry",
                        removable = false,
                        enabled = !busy,
                        onFetch = {
                            queued.downloadJobId?.let {
                                changes.schedule(row.id, queued.trackId, it, downloadGateway)
                            }
                        },
                    )
                    requested(audio) -> StoredAudioProblemRow(audio.name, "Waiting to download. See Downloads.")
                    audioRowStatus(audio).checkable -> LibraryCheckRow(
                        audio.name,
                        libraryAudioDetail(audio),
                        checked = checked(audio),
                        enabled = !busy,
                        locked = audio.original,
                    ) {
                        val trackId = audio.key.trackId ?: return@LibraryCheckRow
                        if (audioRowStatus(audio) == AudioRowStatus.Saved) {
                            unwanted = ArrayList(if (trackId in unwanted) unwanted - trackId else unwanted + trackId)
                        } else {
                            wanted = ArrayList(if (trackId in wanted) wanted - trackId else wanted + trackId)
                        }
                    }
                    else -> StoredAudioProblemRow(
                        audio.name,
                        libraryAudioDetail(audio, offeredNow(audio)),
                        fetch = audioRowFetchLabel(audio, offeredNow(audio)),
                        removable = audioRowRemovable(audio),
                        enabled = !busy,
                        onFetch = {
                            changes.repair(
                                row.id,
                                target(audio),
                                libraryRootPath,
                                downloadGateway,
                                neverSaved = audio.saved?.fileState == CoreAudioFileState.NotSaved,
                            )
                        },
                        onRemove = {
                            ask(listOf(audio.key.trackId.orEmpty()), from = RowControl + audio.key.trackId)
                        },
                        removeModifier = focusFor(RowControl + audio.key.trackId),
                    )
                }
            }
            val note = if (row.audioInventory == null) {
                "Saved languages could not be checked. Try again later."
            } else when (val current = offer) {
                Offer.Looking -> "Looking for more languages…"
                is Offer.Failed -> current.reason
                is Offer.Found -> null
            }
            note?.let {
                item(key = LibraryAudioNoteKey) {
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
                    confirmEnabled = !busy && !blocked && !changed,
                )
            } else {
                val replacement = libraryAudioReplacementNote(adding.map { it.name }, dropping.map { it.name })
                AudioFooterText(
                    listOfNotNull(
                        libraryAudioTotal(rows, checkedKeys + if (replacement == null) emptySet() else dropping.map { it.key }),
                        replacement ?: libraryAudioRemovalWarning(rows, checkedKeys),
                    ).joinToString(". "),
                )
                ProgramTextButton(
                    "Use these languages",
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

@Composable
internal fun AudioFooterText(text: String) {
    Text(
        text,
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        maxLines = 4,
        overflow = TextOverflow.Ellipsis,
    )
}

/** A language with no checkbox: what is going on with it and what can be done about it. */
@Composable
internal fun StoredAudioProblemRow(
    name: String,
    detail: String,
    fetch: String? = null,
    removable: Boolean = false,
    enabled: Boolean = true,
    onFetch: () -> Unit = {},
    onRemove: () -> Unit = {},
    // What the file is, in the spoken names of the row and its buttons.
    kind: String = "audio",
    description: String? = null,
    removeModifier: Modifier = Modifier,
) {
    Column(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(
            Modifier.semantics(mergeDescendants = true) { description?.let { contentDescription = it } },
        ) {
            Text(name, style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp))
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (fetch != null || removable) {
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                fetch?.let { label ->
                    ProgramTextButton(
                        label,
                        onClick = onFetch,
                        tone = GlassButtonTone.Quiet,
                        modifier = Modifier.semantics { contentDescription = "$label $name $kind" },
                        enabled = enabled,
                    )
                }
                if (removable) {
                    ProgramTextButton(
                        "Remove",
                        onClick = onRemove,
                        tone = GlassButtonTone.Destructive,
                        modifier = removeModifier.semantics { contentDescription = "Remove $name $kind" },
                        enabled = enabled,
                    )
                }
            }
        }
    }
}

/**
 * The results of the changes to this video, announced as they arrive and kept until dismissed,
 * with the removals that were waiting for a replacement now saved.
 */
@Composable
private fun AudioResults(
    notices: List<String>,
    removable: List<AudioTarget>,
    onRemove: (AudioTarget) -> Unit,
    onDismiss: (() -> Unit)?,
    removeModifier: @Composable (AudioTarget) -> Modifier,
) {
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
        removable.forEach {
            ProgramTextButton(
                "Remove ${it.name}",
                onClick = { onRemove(it) },
                tone = GlassButtonTone.Destructive,
                modifier = removeModifier(it),
            )
        }
        onDismiss?.let { ProgramTextButton("Dismiss", onClick = it, tone = GlassButtonTone.Quiet) }
    }
}

/** The soft glow in the video's color at the top of the ground. */
internal fun Modifier.videoGlow(color: Color): Modifier = drawBehind {
    drawRect(
        Brush.radialGradient(
            colors = listOf(color, color.copy(alpha = 0f)),
            center = Offset(size.width / 2f, 0f),
            radius = size.width,
        ),
    )
}

/** A file that is kept or added with a checkbox. A [locked] one is always kept. */
@Composable
internal fun LibraryCheckRow(
    name: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean,
    locked: Boolean = false,
    description: String? = null,
    onToggle: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val surface = if (checked) Modifier.libraryPanel(shape) else Modifier
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).then(surface).clip(shape)
            .toggleable(value = checked, enabled = enabled && !locked, role = Role.Checkbox, onValueChange = { onToggle() })
            .semantics { description?.let { contentDescription = it } }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp))
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = if (locked) colors.onTertiaryContainer else colors.onSurfaceVariant,
            )
        }
        val box = RoundedCornerShape(6.dp)
        val fill = when {
            locked -> colors.tertiary
            checked -> colors.primary
            else -> Color.Transparent
        }
        Box(
            Modifier.size(24.dp).background(fill, box).then(
                if (checked) Modifier else Modifier.border(1.5.dp, colors.outline, box),
            ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(
                    painterResource(if (locked) R.drawable.ic_offline_pin else R.drawable.ic_check),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = if (locked) colors.onTertiary else colors.onPrimary,
                )
            }
        }
    }
}
