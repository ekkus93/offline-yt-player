package com.ekkus.offlineytplayer.ui

import android.content.Context
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreAudioInventoryTrack
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import java.net.URLDecoder
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

// What became of the audio language changes the viewer asked for. It outlives the page, the
// activity and the process; the inventory and Downloads stay the truth it is checked against.

internal enum class AudioChangeKind { Add, Repair, Remove }

internal enum class AudioChangePhase {
    /** The core is being asked. */
    Starting,
    Queued,

    /** Queued, but Android refused to schedule it. */
    NotScheduled,
    Failed,
    Done,

    /** A removal that was asked for beside an addition; it waits for its own confirmation. */
    Offered,
}

/** The outcome of one change to one track of one video. */
internal data class AudioChange(
    val itemId: String,
    val trackId: String,
    val name: String,
    val kind: AudioChangeKind,
    val phase: AudioChangePhase,
    val reason: String? = null,
    /** For an offered removal: the tracks that were to replace this one. */
    val waitsFor: List<String> = emptyList(),
    /** Its download has been seen, so one that disappears afterwards is noticed. */
    val jobSeen: Boolean = false,
) {
    val underway: Boolean get() = phase == AudioChangePhase.Starting || phase == AudioChangePhase.Queued
}

internal interface AudioChangeStorage {
    fun read(): String?

    fun write(value: String)
}

internal class AudioChangeLog(private val storage: AudioChangeStorage) {
    private val state = MutableStateFlow(decode(storage.read()).map(::recovered))
    val changes: StateFlow<List<AudioChange>> = state

    fun of(itemId: String): List<AudioChange> = state.value.filter { it.itemId == itemId }

    fun find(itemId: String, trackId: String): AudioChange? =
        state.value.firstOrNull { it.itemId == itemId && it.trackId == trackId }

    /** A newer change of the same track supersedes the older one. */
    @Synchronized
    fun put(change: AudioChange) =
        set(state.value.filterNot { it.itemId == change.itemId && it.trackId == change.trackId } + change)

    @Synchronized
    fun forget(itemId: String) = set(state.value.filterNot { it.itemId == itemId })

    /** The viewer has read the results. What is still under way stays, and so does its removal. */
    @Synchronized
    fun acknowledge(itemId: String) {
        val kept = audioResultsKept(of(itemId))
        set(state.value.filter { it.itemId != itemId || it in kept })
    }

    /** Brings the outcomes of one video up to date with what is stored and being downloaded. */
    @Synchronized
    fun reconcile(itemId: String, inventory: List<CoreAudioInventoryTrack>) {
        set(
            state.value.mapNotNull { change ->
                if (change.itemId != itemId) {
                    change
                } else {
                    reconciled(change, inventory.firstOrNull { it.trackId == change.trackId })
                }
            },
        )
    }

    private fun reconciled(change: AudioChange, track: CoreAudioInventoryTrack?): AudioChange? {
        if (change.kind == AudioChangeKind.Remove) {
            return when {
                change.phase == AudioChangePhase.Offered -> change.takeIf { track != null }
                change.phase == AudioChangePhase.Failed && track == null ->
                    change.copy(phase = AudioChangePhase.Done, reason = null)
                else -> change
            }
        }
        val present = track?.fileState == CoreAudioFileState.Present
        if (change.phase == AudioChangePhase.Done) {
            // Removed or lost since: the old good news no longer holds.
            return change.takeIf { present || track?.fileState == CoreAudioFileState.Inaccessible }
        }
        if (change.phase == AudioChangePhase.Starting) return change
        if (present) return change.copy(phase = AudioChangePhase.Done, reason = null)
        return when (track?.downloadState) {
            null, CoreDownloadState.COMPLETED ->
                if (change.phase == AudioChangePhase.Queued && change.jobSeen) {
                    change.copy(phase = AudioChangePhase.Failed, reason = "it is no longer in Downloads")
                } else {
                    change
                }
            CoreDownloadState.FAILED -> change.copy(
                phase = AudioChangePhase.Failed,
                reason = audioFailureReason(track.downloadError),
                jobSeen = true,
            )
            CoreDownloadState.CANCELED ->
                change.copy(phase = AudioChangePhase.Failed, reason = "the download was canceled", jobSeen = true)
            CoreDownloadState.QUEUED -> change.copy(
                phase = if (change.phase == AudioChangePhase.NotScheduled) change.phase else AudioChangePhase.Queued,
                reason = null,
                jobSeen = true,
            )
            else -> change.copy(phase = AudioChangePhase.Queued, reason = null, jobSeen = true)
        }
    }

    private fun set(next: List<AudioChange>) {
        if (next == state.value) return
        state.value = next
        storage.write(encode(next))
    }

    /**
     * A call the last process never finished is not under way any more. A download it queued is
     * recorded by the core, so from now on its absence means it is gone.
     */
    private fun recovered(change: AudioChange): AudioChange = when (change.phase) {
        AudioChangePhase.Starting ->
            change.copy(phase = AudioChangePhase.Failed, reason = "the app closed before it was done")
        AudioChangePhase.Queued -> change.copy(jobSeen = true)
        else -> change
    }

    private companion object {
        fun encode(changes: List<AudioChange>): String = changes.joinToString("\n") { change ->
            listOf(
                change.itemId,
                change.trackId,
                change.name,
                change.kind.name,
                change.phase.name,
                change.reason.orEmpty(),
                change.waitsFor.joinToString(",") { URLEncoder.encode(it, "UTF-8") },
                change.jobSeen.toString(),
            ).joinToString("\t") { URLEncoder.encode(it, "UTF-8") }
        }

        /** An unreadable line is dropped: the inventory and Downloads still show the truth. */
        fun decode(stored: String?): List<AudioChange> = stored.orEmpty().lines().mapNotNull { line ->
            runCatching {
                val fields = line.split('\t').map { URLDecoder.decode(it, "UTF-8") }
                AudioChange(
                    itemId = fields[0],
                    trackId = fields[1],
                    name = fields[2],
                    kind = AudioChangeKind.valueOf(fields[3]),
                    phase = AudioChangePhase.valueOf(fields[4]),
                    reason = fields[5].takeIf { it.isNotEmpty() },
                    waitsFor = fields[6].split(',').filter { it.isNotEmpty() }.map { URLDecoder.decode(it, "UTF-8") },
                    jobSeen = fields[7].toBoolean(),
                )
            }.getOrNull()
        }
    }
}

/** A track to change, with the name the viewer was shown. */
internal data class AudioTarget(val trackId: String, val name: String)

/**
 * Carries out the changes in a scope of its own, so leaving the page or recreating the
 * activity neither cancels them nor loses their outcome. Each call returns whether every
 * track of it succeeded or was queued.
 */
internal class AudioLanguageChanges(
    val log: AudioChangeLog,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * Downloads [additions]. [replaced] stay on this phone: they are only offered for removal,
     * once the additions are saved. A track already under way is not asked for again.
     */
    fun add(
        itemId: String,
        additions: List<AudioTarget>,
        replaced: List<AudioTarget>,
        downloads: AppDownloadControlGateway?,
    ): Deferred<Boolean> {
        val fresh = additions.filterNot { log.find(itemId, it.trackId)?.underway == true }
        fresh.forEach { log.put(starting(itemId, it, AudioChangeKind.Add)) }
        replaced.forEach {
            log.put(
                AudioChange(
                    itemId, it.trackId, it.name, AudioChangeKind.Remove, AudioChangePhase.Offered,
                    waitsFor = additions.map(AudioTarget::trackId),
                ),
            )
        }
        return fetch(itemId, fresh, AudioChangeKind.Add) { trackId -> downloads?.addAudioLanguage(itemId, trackId) }
    }

    /** Repairs a stored language, or retries one whose download failed. */
    fun repair(
        itemId: String,
        target: AudioTarget,
        libraryRoot: String?,
        downloads: AppDownloadControlGateway?,
    ): Deferred<Boolean> {
        val fresh = listOf(target).filterNot { log.find(itemId, it.trackId)?.phase == AudioChangePhase.Starting }
        fresh.forEach { log.put(starting(itemId, it, AudioChangeKind.Repair)) }
        return fetch(itemId, fresh, AudioChangeKind.Repair) { trackId ->
            libraryRoot?.let { downloads?.repairAudioLanguage(it, itemId, trackId) }
        }
    }

    /** Asks Android again to start a download that is queued and was refused. */
    fun schedule(itemId: String, trackId: String, jobId: String, downloads: AppDownloadControlGateway?) {
        val change = log.find(itemId, trackId) ?: return
        scope.async {
            val result = attempt { downloads?.schedule(jobId) }
            if (result?.error == null && result?.value == true) log.put(change.copy(phase = AudioChangePhase.Queued))
        }
    }

    /** Only ever called for a removal the viewer has confirmed. */
    fun remove(
        itemId: String,
        targets: List<AudioTarget>,
        libraryRoot: String?,
        mutations: () -> AppLibraryMutationGateway?,
    ): Deferred<Boolean> {
        targets.forEach { log.put(starting(itemId, it, AudioChangeKind.Remove)) }
        return scope.async {
            targets.map { target ->
                val result = attempt {
                    val gateway = mutations()
                    if (gateway == null || libraryRoot == null) {
                        null
                    } else {
                        gateway.removeAudioLanguage(libraryRoot, itemId, target.trackId, confirmed = true)
                    }
                }
                val removed = result != null && result.error == null && result.value == true
                log.put(
                    starting(itemId, target, AudioChangeKind.Remove).copy(
                        phase = if (removed) AudioChangePhase.Done else AudioChangePhase.Failed,
                        reason = if (removed) null else result?.error?.let(::reasonOf),
                    ),
                )
                removed
            }.all { it }
        }
    }

    private fun fetch(
        itemId: String,
        targets: List<AudioTarget>,
        kind: AudioChangeKind,
        call: (trackId: String) -> CoreGatewayResult<String>?,
    ): Deferred<Boolean> = scope.async {
        targets.map { target ->
            val result = attempt { call(target.trackId) }
            val error = result?.error
            val phase = when {
                error?.kind == "scheduler_rejected" -> AudioChangePhase.NotScheduled
                result == null || error != null || result.value == null -> AudioChangePhase.Failed
                else -> AudioChangePhase.Queued
            }
            log.put(
                starting(itemId, target, kind).copy(
                    phase = phase,
                    reason = if (phase == AudioChangePhase.Failed) error?.let(::reasonOf) else null,
                ),
            )
            phase == AudioChangePhase.Queued
        }.all { it }
    }

    private suspend fun <T> attempt(call: () -> T?): T? = try {
        withContext(io) { call() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun reasonOf(error: CoreGatewayError): String = audioFailureReason(error.message)

    private fun starting(itemId: String, target: AudioTarget, kind: AudioChangeKind) =
        AudioChange(itemId, target.trackId, target.name, kind, AudioChangePhase.Starting)

    companion object {
        private const val Preferences = "audio-language-changes"
        private var instance: AudioLanguageChanges? = null

        /** One per process, so a change started before an activity was recreated still reports. */
        @Synchronized
        fun of(context: Context): AudioLanguageChanges = instance ?: run {
            val preferences = context.applicationContext.getSharedPreferences(Preferences, Context.MODE_PRIVATE)
            AudioLanguageChanges(
                AudioChangeLog(
                    object : AudioChangeStorage {
                        override fun read(): String? = preferences.getString("changes", null)

                        override fun write(value: String) {
                            preferences.edit().putString("changes", value).apply()
                        }
                    },
                ),
            ).also { instance = it }
        }

        /** For instrumentation: the next [of] reads storage again, as a new process would. */
        @Synchronized
        fun forgetProcessForTests(context: Context, clearStorage: Boolean = false) {
            instance = null
            if (clearStorage) {
                context.applicationContext.getSharedPreferences(Preferences, Context.MODE_PRIVATE).edit().clear().commit()
            }
        }
    }
}

/** What the page and the video's details say about the changes, one sentence each. */
internal fun audioChangeNotices(changes: List<AudioChange>): List<String> {
    fun named(phase: AudioChangePhase, kind: AudioChangeKind) =
        changes.filter { it.phase == phase && it.kind == kind }.map { it.name }.takeIf { it.isNotEmpty() }
            ?.joinToString(", ")
    fun sentence(text: String) = if (text.endsWith('.')) text else "$text."

    val results = changes.filter { it.phase == AudioChangePhase.Failed }.map { change ->
        val verb = when (change.kind) {
            AudioChangeKind.Add -> "add"
            AudioChangeKind.Repair -> "repair"
            AudioChangeKind.Remove -> "remove"
        }
        sentence("Could not $verb ${change.name}${change.reason?.let { ": $it" }.orEmpty()}")
    }
    val progress = listOfNotNull(
        named(AudioChangePhase.NotScheduled, AudioChangeKind.Add)?.let { "$it audio was queued but Android could not start it." },
        named(AudioChangePhase.NotScheduled, AudioChangeKind.Repair)?.let { "$it audio was queued but Android could not start it." },
        named(AudioChangePhase.Starting, AudioChangeKind.Add)?.let { "Starting $it audio…" },
        named(AudioChangePhase.Starting, AudioChangeKind.Repair)?.let { "Starting $it audio…" },
        named(AudioChangePhase.Starting, AudioChangeKind.Remove)?.let { "Removing $it…" },
        named(AudioChangePhase.Queued, AudioChangeKind.Add)?.let { "Downloading $it audio. See Downloads." },
        named(AudioChangePhase.Queued, AudioChangeKind.Repair)?.let { "Downloading $it audio again. See Downloads." },
        named(AudioChangePhase.Done, AudioChangeKind.Add)?.let { "$it audio is saved." },
        named(AudioChangePhase.Done, AudioChangeKind.Repair)?.let { "$it audio is repaired." },
        named(AudioChangePhase.Done, AudioChangeKind.Remove)?.let { "$it was removed." },
    )
    val kept = changes.filter { it.phase == AudioChangePhase.Offered }.map { offered ->
        val replacements = changes.filter { it.trackId in offered.waitsFor && it.phase != AudioChangePhase.Done }
        when {
            replacements.isEmpty() -> "${offered.name} is still on this phone."
            replacements.all { it.underway } ->
                "${offered.name} is kept until ${replacements.joinToString(", ") { it.name }} is saved."
            else -> "${offered.name} was kept."
        }
    }
    return (results + progress + kept).map(SourceMetadataPolicy::diagnostic)
}

/** What stays of one video's changes once the viewer dismisses the results. */
private fun audioResultsKept(changes: List<AudioChange>): List<AudioChange> {
    val underway = changes.filter { it.underway }.mapTo(mutableSetOf()) { it.trackId }
    return changes.filter { it.underway || it.phase == AudioChangePhase.Offered && it.waitsFor.any(underway::contains) }
}

internal fun audioResultsDismissable(changes: List<AudioChange>): Boolean =
    audioResultsKept(changes).size < changes.size

/** The removals that may be offered now: their replacements are all saved. */
internal fun audioRemovalsReady(changes: List<AudioChange>): List<AudioChange> = changes.filter { offered ->
    offered.phase == AudioChangePhase.Offered &&
        changes.none { it.trackId in offered.waitsFor && it.phase != AudioChangePhase.Done }
}
