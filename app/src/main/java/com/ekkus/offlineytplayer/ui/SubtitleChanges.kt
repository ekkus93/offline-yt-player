package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreSubtitleInventoryTrack
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

// What became of the subtitle changes the viewer asked for. Downloads and the stored files are
// recorded by the core and outlive the process; this only holds what they cannot show, such as a
// request that was refused, so it is kept in memory.

internal enum class SubtitleChangeKind { Add, Repair, Remove }

internal enum class SubtitleChangePhase {
    /** The core is being asked. */
    Starting,
    Queued,

    /** Queued, but Android refused to schedule it. */
    NotScheduled,
    Failed,
    Done,
}

internal data class SubtitleChange(
    val itemId: String,
    val trackId: String,
    val name: String,
    val kind: SubtitleChangeKind,
    val phase: SubtitleChangePhase,
    val reason: String? = null,
    /** Its download has been seen, so one that disappears afterwards is noticed. */
    val jobSeen: Boolean = false,
) {
    val underway: Boolean get() = phase == SubtitleChangePhase.Starting || phase == SubtitleChangePhase.Queued
}

/** One change brought up to date with what is stored and being downloaded; null drops it. */
internal fun reconciledSubtitleChange(change: SubtitleChange, track: CoreSubtitleInventoryTrack?): SubtitleChange? {
    if (change.kind == SubtitleChangeKind.Remove) {
        return if (change.phase == SubtitleChangePhase.Failed && track == null) {
            change.copy(phase = SubtitleChangePhase.Done, reason = null)
        } else {
            change
        }
    }
    val present = track?.fileState == CoreAudioFileState.Present
    return when {
        // Removed or lost since: the old good news no longer holds.
        change.phase == SubtitleChangePhase.Done ->
            change.takeIf { present || track?.fileState == CoreAudioFileState.Inaccessible }
        change.phase == SubtitleChangePhase.Starting -> change
        present -> change.copy(phase = SubtitleChangePhase.Done, reason = null)
        else -> when (track?.downloadState) {
            // Canceled and cleared away: there is nothing left to say.
            null, CoreDownloadState.COMPLETED -> change.takeUnless { it.jobSeen }
            CoreDownloadState.FAILED -> change.copy(
                phase = SubtitleChangePhase.Failed,
                reason = audioFailureReason(track.downloadError),
                jobSeen = true,
            )
            CoreDownloadState.CANCELED -> change.copy(
                phase = SubtitleChangePhase.Failed,
                reason = "the download was canceled",
                jobSeen = true,
            )
            CoreDownloadState.QUEUED -> change.copy(
                phase = if (change.phase == SubtitleChangePhase.NotScheduled) change.phase else SubtitleChangePhase.Queued,
                reason = null,
                jobSeen = true,
            )
            else -> change.copy(phase = SubtitleChangePhase.Queued, reason = null, jobSeen = true)
        }
    }
}

/**
 * Carries out subtitle changes in a scope of its own, so leaving the page neither cancels them
 * nor loses their outcome. Each call returns whether every track of it succeeded or was queued.
 */
internal class SubtitleChanges(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val state = MutableStateFlow(emptyList<SubtitleChange>())
    val changes: StateFlow<List<SubtitleChange>> = state

    fun find(itemId: String, trackId: String): SubtitleChange? =
        state.value.firstOrNull { it.itemId == itemId && it.trackId == trackId }

    private fun put(change: SubtitleChange) = state.update { all ->
        all.filterNot { it.itemId == change.itemId && it.trackId == change.trackId } + change
    }

    fun forget(itemId: String) = state.update { all -> all.filterNot { it.itemId == itemId } }

    /** The viewer has read the results; what is still under way stays. */
    fun acknowledge(itemId: String) = state.update { all -> all.filter { it.itemId != itemId || it.underway } }

    fun reconcile(itemId: String, inventory: List<CoreSubtitleInventoryTrack>) = state.update { all ->
        all.mapNotNull { change ->
            if (change.itemId != itemId) {
                change
            } else {
                reconciledSubtitleChange(change, inventory.firstOrNull { it.trackId == change.trackId })
            }
        }
    }

    /** Downloads [additions]. A track already under way is not asked for again. */
    fun add(itemId: String, additions: List<AudioTarget>, downloads: AppDownloadControlGateway?): Deferred<Boolean> {
        val fresh = additions.filterNot { find(itemId, it.trackId)?.underway == true }
        return fetch(itemId, fresh, SubtitleChangeKind.Add) { trackId -> downloads?.addSubtitle(itemId, trackId) }
    }

    /**
     * Repairs stored subtitles, or retries a download that failed. Subtitles that were
     * [neverSaved] are still being added, and their results say so.
     */
    fun repair(
        itemId: String,
        target: AudioTarget,
        libraryRoot: String?,
        downloads: AppDownloadControlGateway?,
        neverSaved: Boolean = false,
    ): Deferred<Boolean> {
        val kind = if (neverSaved) SubtitleChangeKind.Add else SubtitleChangeKind.Repair
        val fresh = listOf(target).filterNot { find(itemId, it.trackId)?.phase == SubtitleChangePhase.Starting }
        return fetch(itemId, fresh, kind) { trackId ->
            libraryRoot?.let { downloads?.repairSubtitle(it, itemId, trackId) }
        }
    }

    /** Asks Android again to start a download that is queued and was refused. */
    fun schedule(itemId: String, trackId: String, jobId: String, downloads: AppDownloadControlGateway?) {
        val change = find(itemId, trackId) ?: return
        scope.async {
            val result = attempt { downloads?.schedule(jobId) }
            if (result?.error == null && result?.value == true) put(change.copy(phase = SubtitleChangePhase.Queued))
        }
    }

    /** Only ever called for a removal the viewer has confirmed. */
    fun remove(
        itemId: String,
        targets: List<AudioTarget>,
        libraryRoot: String?,
        mutations: () -> AppLibraryMutationGateway?,
    ): Deferred<Boolean> {
        targets.forEach { put(starting(itemId, it, SubtitleChangeKind.Remove)) }
        return scope.async {
            targets.map { target ->
                val result = attempt {
                    val gateway = mutations()
                    if (gateway == null || libraryRoot == null) {
                        null
                    } else {
                        gateway.removeSubtitle(libraryRoot, itemId, target.trackId, confirmed = true)
                    }
                }
                val removed = result != null && result.error == null && result.value == true
                put(
                    starting(itemId, target, SubtitleChangeKind.Remove).copy(
                        phase = if (removed) SubtitleChangePhase.Done else SubtitleChangePhase.Failed,
                        reason = if (removed) null else result?.error?.let { audioFailureReason(it.message) },
                    ),
                )
                removed
            }.all { it }
        }
    }

    private fun fetch(
        itemId: String,
        targets: List<AudioTarget>,
        kind: SubtitleChangeKind,
        call: (trackId: String) -> CoreGatewayResult<String>?,
    ): Deferred<Boolean> {
        targets.forEach { put(starting(itemId, it, kind)) }
        return scope.async {
            targets.map { target ->
                val result = attempt { call(target.trackId) }
                val error = result?.error
                val phase = when {
                    error?.kind == "scheduler_rejected" -> SubtitleChangePhase.NotScheduled
                    result == null || error != null || result.value == null -> SubtitleChangePhase.Failed
                    else -> SubtitleChangePhase.Queued
                }
                put(
                    starting(itemId, target, kind).copy(
                        phase = phase,
                        reason = if (phase == SubtitleChangePhase.Failed) {
                            error?.let { audioFailureReason(it.message) }
                        } else {
                            null
                        },
                    ),
                )
                phase == SubtitleChangePhase.Queued
            }.all { it }
        }
    }

    private suspend fun <T> attempt(call: () -> T?): T? = try {
        withContext(io) { call() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun starting(itemId: String, target: AudioTarget, kind: SubtitleChangeKind) =
        SubtitleChange(itemId, target.trackId, target.name, kind, SubtitleChangePhase.Starting)

    companion object {
        private var instance: SubtitleChanges? = null

        /** One per process, so a change started before an activity was recreated still reports. */
        @Synchronized
        fun of(): SubtitleChanges = instance ?: SubtitleChanges().also { instance = it }

        @Synchronized
        fun forgetProcessForTests() {
            instance = null
        }
    }
}

/** What the page and the video's details say about the changes, one sentence each. */
internal fun subtitleChangeNotices(changes: List<SubtitleChange>): List<String> {
    fun named(phase: SubtitleChangePhase, vararg kinds: SubtitleChangeKind) =
        changes.filter { it.phase == phase && it.kind in kinds }.map { it.name }.takeIf { it.isNotEmpty() }
            ?.joinToString(", ")
    fun sentence(text: String) = if (text.endsWith('.')) text else "$text."

    val failures = changes.filter { it.phase == SubtitleChangePhase.Failed }.map { change ->
        val verb = when (change.kind) {
            SubtitleChangeKind.Add -> "add"
            SubtitleChangeKind.Repair -> "repair"
            SubtitleChangeKind.Remove -> "remove"
        }
        sentence("Could not $verb ${change.name} subtitles${change.reason?.let { ": $it" }.orEmpty()}")
    }
    val add = SubtitleChangeKind.Add
    val repair = SubtitleChangeKind.Repair
    val remove = SubtitleChangeKind.Remove
    val progress = listOfNotNull(
        named(SubtitleChangePhase.NotScheduled, add, repair)
            ?.let { "$it subtitles were queued but Android could not start them." },
        named(SubtitleChangePhase.Starting, add, repair)?.let { "Starting $it subtitles…" },
        named(SubtitleChangePhase.Starting, remove)?.let { "Removing $it subtitles…" },
        named(SubtitleChangePhase.Queued, add)?.let { "Downloading $it subtitles. See Downloads." },
        named(SubtitleChangePhase.Queued, repair)?.let { "Downloading $it subtitles again. See Downloads." },
        named(SubtitleChangePhase.Done, add)?.let { "$it subtitles are saved." },
        named(SubtitleChangePhase.Done, repair)?.let { "$it subtitles are repaired." },
        named(SubtitleChangePhase.Done, remove)?.let { "$it subtitles were removed." },
    )
    return (failures + progress).map(SourceMetadataPolicy::diagnostic)
}
