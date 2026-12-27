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
}

/** The outcome of one change to one track of one video. */
internal data class AudioChange(
    val itemId: String,
    val trackId: String,
    val name: String,
    val kind: AudioChangeKind,
    val phase: AudioChangePhase,
    val reason: String? = null,
    /** Its download has been seen, so one that disappears afterwards is noticed. */
    val jobSeen: Boolean = false,
) {
    val underway: Boolean get() = phase == AudioChangePhase.Starting || phase == AudioChangePhase.Queued
}

/**
 * A stored language the viewer asked to replace. It is not a message: dismissing the results
 * keeps it. Its removal is offered only while every [required] language is playable.
 */
internal data class AudioReplacement(
    val itemId: String,
    val old: AudioTarget,
    /** Empty when what was to replace [old] is not known: the viewer has to choose again. */
    val required: List<AudioTarget>,
    /** Whether the removal was ready when its message was dismissed; null while it shows. */
    val dismissedReady: Boolean? = null,
)

internal interface AudioChangeStorage {
    fun read(): String?

    fun write(value: String)
}

internal class AudioChangeLog(private val storage: AudioChangeStorage) {
    private val state: MutableStateFlow<List<AudioChange>>
    private val kept: MutableStateFlow<List<AudioReplacement>>

    init {
        val (changes, replacements) = decode(storage.read())
        state = MutableStateFlow(changes.map(::recovered))
        kept = MutableStateFlow(replacements)
    }

    val changes: StateFlow<List<AudioChange>> get() = state
    val replacements: StateFlow<List<AudioReplacement>> get() = kept

    fun of(itemId: String): List<AudioChange> = state.value.filter { it.itemId == itemId }

    fun find(itemId: String, trackId: String): AudioChange? =
        state.value.firstOrNull { it.itemId == itemId && it.trackId == trackId }

    fun replacementsOf(itemId: String): List<AudioReplacement> = kept.value.filter { it.itemId == itemId }

    fun replacement(itemId: String, oldTrackId: String): AudioReplacement? =
        kept.value.firstOrNull { it.itemId == itemId && it.old.trackId == oldTrackId }

    /** A newer change of the same track supersedes the older one. */
    @Synchronized
    fun put(change: AudioChange) =
        set(state.value.filterNot { it.itemId == change.itemId && it.trackId == change.trackId } + change)

    /** A newer request to replace a language supersedes the older one and what was said of it. */
    @Synchronized
    fun replace(replacement: AudioReplacement) {
        val itemId = replacement.itemId
        val trackId = replacement.old.trackId
        set(
            state.value.filterNot { it.itemId == itemId && it.trackId == trackId },
            kept.value.filterNot { it.itemId == itemId && it.old.trackId == trackId } + replacement,
        )
    }

    @Synchronized
    fun dropReplacement(itemId: String, oldTrackId: String) =
        set(replacements = kept.value.filterNot { it.itemId == itemId && it.old.trackId == oldTrackId })

    @Synchronized
    fun forget(itemId: String) =
        set(state.value.filterNot { it.itemId == itemId }, kept.value.filterNot { it.itemId == itemId })

    /** The viewer has read the results. What is still under way stays, and every replacement. */
    @Synchronized
    fun acknowledge(itemId: String, inventory: List<CoreAudioInventoryTrack>? = null) {
        val mine = of(itemId)
        val underway = audioResultsKept(mine)
        set(
            state.value.filter { it.itemId != itemId || it in underway },
            kept.value.map {
                if (it.itemId != itemId || audioReplacementComing(it, mine, inventory)) {
                    it
                } else {
                    it.copy(dismissedReady = audioReplacementReady(it, inventory))
                }
            },
        )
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
            kept.value.mapNotNull { replacement ->
                when {
                    replacement.itemId != itemId -> replacement
                    // The old language is gone: there is nothing left to replace.
                    inventory.none { it.trackId == replacement.old.trackId } -> null
                    // What was dismissed has changed, so it is worth saying again.
                    replacement.dismissedReady != audioReplacementReady(replacement, inventory) ->
                        replacement.copy(dismissedReady = null)
                    else -> replacement
                }
            },
        )
    }

    private fun reconciled(change: AudioChange, track: CoreAudioInventoryTrack?): AudioChange? {
        if (change.kind == AudioChangeKind.Remove) {
            return if (change.phase == AudioChangePhase.Failed && track == null) {
                change.copy(phase = AudioChangePhase.Done, reason = null)
            } else {
                change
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

    private fun set(next: List<AudioChange> = state.value, replacements: List<AudioReplacement> = kept.value) {
        if (next == state.value && replacements == kept.value) return
        state.value = next
        kept.value = replacements
        storage.write(encode(next, replacements))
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
        // Raw in a line's first field, where an encoded item id can never contain "!".
        const val ReplacementMark = "!replacement"

        // How a removal waiting for a replacement was stored before it had a line of its own.
        const val LegacyOffered = "Offered"

        fun encode(changes: List<AudioChange>, replacements: List<AudioReplacement>): String =
            (changes.map(::encodeChange) + replacements.map(::encodeReplacement)).joinToString("\n")

        fun encodeChange(change: AudioChange): String = fields(
            change.itemId,
            change.trackId,
            change.name,
            change.kind.name,
            change.phase.name,
            change.reason.orEmpty(),
            "",
            change.jobSeen.toString(),
        )

        fun encodeReplacement(replacement: AudioReplacement): String = ReplacementMark + "\t" + fields(
            replacement.itemId,
            replacement.old.trackId,
            replacement.old.name,
            joined(replacement.required.map { it.trackId }),
            joined(replacement.required.map { it.name }),
            replacement.dismissedReady?.toString().orEmpty(),
        )

        fun fields(vararg values: String): String = values.joinToString("\t") { URLEncoder.encode(it, "UTF-8") }

        fun joined(values: List<String>): String = values.joinToString(",") { URLEncoder.encode(it, "UTF-8") }

        // A name may be empty, so empty parts count.
        fun split(value: String): List<String> =
            if (value.isEmpty()) emptyList() else value.split(',').map { URLDecoder.decode(it, "UTF-8") }

        /** An unreadable line is dropped: nothing is then offered for removal on its account. */
        fun decode(stored: String?): Pair<List<AudioChange>, List<AudioReplacement>> {
            val changes = mutableListOf<AudioChange>()
            val replacements = mutableListOf<AudioReplacement>()
            val legacy = mutableListOf<List<String>>()
            stored.orEmpty().lines().forEach { line ->
                runCatching {
                    val raw = line.split('\t')
                    val marked = raw.first() == ReplacementMark
                    val fields = raw.drop(if (marked) 1 else 0).map { URLDecoder.decode(it, "UTF-8") }
                    when {
                        marked -> replacements += decodeReplacement(fields)
                        fields[4] == LegacyOffered -> legacy += fields
                        else -> changes += AudioChange(
                            itemId = fields[0],
                            trackId = fields[1],
                            name = fields[2],
                            kind = AudioChangeKind.valueOf(fields[3]),
                            phase = AudioChangePhase.valueOf(fields[4]),
                            reason = fields[5].takeIf { it.isNotEmpty() },
                            jobSeen = fields[7].toBoolean(),
                        )
                    }
                }
            }
            // The old entry named its replacements by id only; with none, it is incomplete.
            legacy.forEach { fields ->
                runCatching {
                    val required = fields[6].split(',').filter { it.isNotEmpty() }
                        .map { URLDecoder.decode(it, "UTF-8") }
                        .map { id ->
                            val name = changes.firstOrNull { it.itemId == fields[0] && it.trackId == id }?.name
                            AudioTarget(id, name.orEmpty())
                        }
                    replacements += AudioReplacement(fields[0], AudioTarget(fields[1], fields[2]), required)
                }
            }
            return changes to replacements
        }

        fun decodeReplacement(fields: List<String>): AudioReplacement {
            val ids = split(fields[3])
            val names = split(fields[4])
            // Lists that do not match cannot be trusted to be whole.
            val required = if (ids.size != names.size || ids.any(String::isEmpty)) {
                emptyList()
            } else {
                ids.zip(names, ::AudioTarget)
            }
            return AudioReplacement(
                fields[0],
                AudioTarget(fields[1], fields[2]),
                required,
                fields[5].toBooleanStrictOrNull(),
            )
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
     * once every addition is playable. A track already under way is not asked for again.
     */
    fun add(
        itemId: String,
        additions: List<AudioTarget>,
        replaced: List<AudioTarget>,
        downloads: AppDownloadControlGateway?,
    ): Deferred<Boolean> {
        val fresh = additions.filterNot { log.find(itemId, it.trackId)?.underway == true }
        fresh.forEach { log.put(starting(itemId, it, AudioChangeKind.Add)) }
        replaced.forEach { old ->
            // What an earlier request is still fetching for this language is waited for too.
            val earlier = log.replacement(itemId, old.trackId)?.required.orEmpty().filter {
                val change = log.find(itemId, it.trackId)
                change?.underway == true || change?.phase == AudioChangePhase.NotScheduled
            }
            log.replace(AudioReplacement(itemId, old, (additions + earlier).distinctBy { it.trackId }))
        }
        return fetch(itemId, fresh, AudioChangeKind.Add) { trackId -> downloads?.addAudioLanguage(itemId, trackId) }
    }

    /**
     * Repairs a stored language, or retries one whose download failed. One that was
     * [neverSaved] is still being added, and its results say so.
     */
    fun repair(
        itemId: String,
        target: AudioTarget,
        libraryRoot: String?,
        downloads: AppDownloadControlGateway?,
        neverSaved: Boolean = false,
    ): Deferred<Boolean> {
        val kind = if (neverSaved) AudioChangeKind.Add else AudioChangeKind.Repair
        val fresh = listOf(target).filterNot { log.find(itemId, it.trackId)?.phase == AudioChangePhase.Starting }
        fresh.forEach { log.put(starting(itemId, it, kind)) }
        return fetch(itemId, fresh, kind) { trackId ->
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

    /** Only ever called for a removal the viewer has confirmed, which depends on nothing else. */
    fun remove(
        itemId: String,
        targets: List<AudioTarget>,
        libraryRoot: String?,
        mutations: () -> AppLibraryMutationGateway?,
    ): Deferred<Boolean> = delete(itemId, targets, libraryRoot, mutations) { gateway, root, target ->
        val result = gateway.removeAudioLanguage(root, itemId, target.trackId, confirmed = true)
        Removal(result.error == null && result.value == true, result.error?.let(::reasonOf))
    }

    /**
     * The confirmed removal of a replaced language. The core checks the whole of
     * [replacement]'s requirement again as it deletes, and deletes nothing unless it holds.
     */
    fun removeReplaced(
        replacement: AudioReplacement,
        libraryRoot: String?,
        mutations: () -> AppLibraryMutationGateway?,
    ): Deferred<Boolean> =
        delete(replacement.itemId, listOf(replacement.old), libraryRoot, mutations) { gateway, root, target ->
            val result = gateway.removeReplacedAudioLanguage(
                root,
                replacement.itemId,
                target.trackId,
                replacement.required.map { it.trackId },
                confirmed = true,
            )
            val unready = result.value?.unreadyTrackIds.orEmpty()
            val reason = if (unready.isEmpty()) {
                result.error?.let(::reasonOf)
            } else {
                val names = replacement.required.filter { it.trackId in unready }
                    .joinToString(", ") { it.name.ifBlank { UnnamedReplacement } }
                "$names ${if (unready.size == 1) "needs" else "need"} attention"
            }
            Removal(result.error == null && result.value?.removed == true, reason)
        }

    private class Removal(val removed: Boolean, val reason: String?)

    private fun delete(
        itemId: String,
        targets: List<AudioTarget>,
        libraryRoot: String?,
        mutations: () -> AppLibraryMutationGateway?,
        call: (AppLibraryMutationGateway, String, AudioTarget) -> Removal,
    ): Deferred<Boolean> {
        targets.forEach { log.put(starting(itemId, it, AudioChangeKind.Remove)) }
        return scope.async {
            targets.map { target ->
                val result = attempt {
                    val gateway = mutations()
                    if (gateway == null || libraryRoot == null) null else call(gateway, libraryRoot, target)
                }
                val removed = result?.removed == true
                if (removed) log.dropReplacement(itemId, target.trackId)
                log.put(
                    starting(itemId, target, AudioChangeKind.Remove).copy(
                        phase = if (removed) AudioChangePhase.Done else AudioChangePhase.Failed,
                        reason = if (removed) null else result?.reason,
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

private const val UnnamedReplacement = "the new language"

/** What the page and the video's details say about the changes, one sentence each. */
internal fun audioChangeNotices(
    changes: List<AudioChange>,
    replacements: List<AudioReplacement> = emptyList(),
    inventory: List<CoreAudioInventoryTrack>? = null,
): List<String> {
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
    val kept = replacements.filter { audioReplacementShown(it, inventory) }.flatMap { replacement ->
        val old = replacement.old.name
        val blockers = audioReplacementBlockers(replacement, inventory)
        when {
            replacement.required.isEmpty() ->
                listOf("$old was kept. Choose your languages again to replace it.")
            audioReplacementReady(replacement, inventory) -> listOf("$old is still on this phone.")
            audioReplacementComing(replacement, changes, inventory) -> {
                val names = blockers.joinToString(", ") { replacementName(it, inventory) }
                listOf("$old is kept until $names is saved.")
            }
            else -> listOf("$old was kept.") + blockers.mapNotNull { audioAttention(it, changes, inventory) }
        }
    }
    return (results + progress + kept).map(SourceMetadataPolicy::diagnostic)
}

private fun replacementName(target: AudioTarget, inventory: List<CoreAudioInventoryTrack>?): String =
    target.name.ifBlank {
        inventory?.firstOrNull { it.trackId == target.trackId }?.displayName ?: UnnamedReplacement
    }

/** What is wrong with a replacement, unless it is on its way or a failure above already says. */
private fun audioAttention(
    target: AudioTarget,
    changes: List<AudioChange>,
    inventory: List<CoreAudioInventoryTrack>?,
): String? {
    if (inventory == null) return null
    val change = changes.firstOrNull { it.trackId == target.trackId }
    if (change?.underway == true || change?.phase == AudioChangePhase.Failed) return null
    val track = inventory.firstOrNull { it.trackId == target.trackId }
    if (track?.downloadState?.unfinished == true) return null
    return "${replacementName(target, inventory)} needs attention: ${audioProblem(track)}."
}

private fun audioProblem(track: CoreAudioInventoryTrack?): String =
    when {
        track == null -> "it is not saved"
        track.fileState == CoreAudioFileState.Inaccessible -> "its file can't be checked right now"
        track.fileState == CoreAudioFileState.UnsafePath -> "its file can't be used"
        track.downloadState == CoreDownloadState.FAILED -> "its download failed"
        track.downloadState == CoreDownloadState.CANCELED -> "its download was canceled"
        track.fileState == CoreAudioFileState.Missing -> "its file is missing"
        track.fileState == CoreAudioFileState.Damaged -> "its file is damaged"
        else -> "it is not saved"
    }

/** Each language a replacement waits for, named, with whether it is on this phone. */
internal fun audioReplacementStates(
    replacement: AudioReplacement,
    inventory: List<CoreAudioInventoryTrack>?,
): List<Pair<AudioTarget, String>> {
    val blockers = audioReplacementBlockers(replacement, inventory)
    return replacement.required.map { target ->
        val track = inventory?.firstOrNull { it.trackId == target.trackId }
        val state = when {
            target !in blockers -> "Saved on this phone. It stays."
            inventory == null || track?.downloadState?.unfinished == true -> "Not saved yet."
            else -> "Needs attention: ${audioProblem(track)}."
        }
        AudioTarget(target.trackId, replacementName(target, inventory)) to state
    }
}

private val CoreDownloadState.unfinished: Boolean
    get() = this != CoreDownloadState.COMPLETED && this != CoreDownloadState.FAILED &&
        this != CoreDownloadState.CANCELED

/**
 * The replacements that do not count as saved: everything [replacement] requires that the
 * video's inventory does not list with a sound file and no unfinished download. A finished
 * download or a forgotten message says nothing. With no inventory, none counts.
 */
internal fun audioReplacementBlockers(
    replacement: AudioReplacement,
    inventory: List<CoreAudioInventoryTrack>?,
): List<AudioTarget> = replacement.required.filterNot { required ->
    inventory.orEmpty().any {
        it.trackId == required.trackId && it.fileState == CoreAudioFileState.Present &&
            it.downloadState?.unfinished != true
    }
}

/** Whether the replaced language may be removed now. */
internal fun audioReplacementReady(
    replacement: AudioReplacement,
    inventory: List<CoreAudioInventoryTrack>?,
): Boolean = replacement.required.isNotEmpty() &&
    inventory.orEmpty().any { it.trackId == replacement.old.trackId } &&
    audioReplacementBlockers(replacement, inventory).isEmpty()

/** Every language still missing for [replacement] is on its way. */
private fun audioReplacementComing(
    replacement: AudioReplacement,
    changes: List<AudioChange>,
    inventory: List<CoreAudioInventoryTrack>?,
): Boolean {
    val blockers = audioReplacementBlockers(replacement, inventory)
    return blockers.isNotEmpty() && blockers.all { blocker ->
        changes.firstOrNull { it.trackId == blocker.trackId }?.underway
            ?: (inventory?.firstOrNull { it.trackId == blocker.trackId }?.downloadState?.unfinished == true)
    }
}

private fun audioReplacementShown(
    replacement: AudioReplacement,
    inventory: List<CoreAudioInventoryTrack>?,
): Boolean = replacement.dismissedReady != audioReplacementReady(replacement, inventory)

/** What stays of one video's changes once the viewer dismisses the results. */
private fun audioResultsKept(changes: List<AudioChange>): List<AudioChange> = changes.filter { it.underway }

internal fun audioResultsDismissable(
    changes: List<AudioChange>,
    replacements: List<AudioReplacement> = emptyList(),
    inventory: List<CoreAudioInventoryTrack>? = null,
): Boolean = audioResultsKept(changes).size < changes.size ||
    replacements.any {
        audioReplacementShown(it, inventory) && !audioReplacementComing(it, changes, inventory)
    }

/** The removals that may be offered now: every replacement of each is playable. */
internal fun audioRemovalsReady(
    replacements: List<AudioReplacement>,
    inventory: List<CoreAudioInventoryTrack>?,
): List<AudioReplacement> = replacements.filter {
    audioReplacementShown(it, inventory) && audioReplacementReady(it, inventory)
}

/** Shown in place of the question when a replacement is lost while the viewer is deciding. */
internal fun audioRemovalBlockedWarning(
    replacement: AudioReplacement,
    inventory: List<CoreAudioInventoryTrack>?,
): String {
    val why = audioReplacementBlockers(replacement, inventory).mapNotNull {
        audioAttention(it, emptyList(), inventory)
            ?: "${replacementName(it, inventory)} is not saved yet."
    }
    return (listOf("${replacement.old.name} can't be removed now.") + why)
        .joinToString(" ", transform = SourceMetadataPolicy::diagnostic)
}
