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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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
        listOf(NamedAudioTrack(null, stored.originalLanguage, stored.originalDisplayName)) +
            extras.map { it.first } +
            more.map { NamedAudioTrack(it.trackId, it.language, it.displayName) },
        locale,
    )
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
            LibraryAudioRow(AudioTrackKey.Extra(it.trackId), names[1 + extras.size + index], it.estimatedBytes, stored = false)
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

/** "2 languages, 78 MB of audio" for the checked rows; the size only when every one states it. */
internal fun libraryAudioTotal(rows: List<LibraryAudioRow>, checked: Set<AudioTrackKey>): String {
    val chosen = rows.filter { it.original || it.key in checked }
    val count = if (chosen.size == 1) "1 language" else "${chosen.size} languages"
    if (chosen.any { it.bytes == null }) return count
    return "$count, ${DisplayFormat.bytes(chosen.sumOf { it.bytes ?: 0L })} of audio"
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
    onBack: () -> Unit,
    onDone: (String?) -> Unit,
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
    val storedIds = rows.filter { audioRowStatus(it) == AudioRowStatus.Saved }.map { it.key }.toSet()
    var checked by remember(row.id, storedIds) { mutableStateOf(storedIds) }
    var busy by remember(row.id) { mutableStateOf(false) }
    var failure by remember(row.id) { mutableStateOf<String?>(null) }
    // The track ids the removal step is asking about; nothing is deleted until it is confirmed.
    var confirming by rememberSaveable(row.id) { mutableStateOf(arrayListOf<String>()) }
    val removing = rows.filter { it.key.trackId in confirming && (audioRowRemovable(it) || audioRowStatus(it) == AudioRowStatus.Saved) }
    val scope = rememberCoroutineScope()
    BackHandler(enabled = removing.isNotEmpty()) { confirming = arrayListOf() }

    /** Null when the track was removed, else what to tell the viewer. Call off the main thread. */
    fun remove(audio: LibraryAudioRow): String? {
        // Only extra tracks are removed; the original has no track id to send.
        val trackId = audio.key.trackId ?: return null
        val gateway = mutationGateway()
        val root = libraryRootPath
        val result = if (gateway == null || root == null) {
            null
        } else {
            gateway.removeAudioLanguage(root, row.id, trackId, confirmed = true)
        }
        if (result != null && result.error == null && result.value == true) return null
        val why = result?.error?.message?.let(SourceMetadataPolicy::diagnostic)
        return "Could not remove ${audio.name}${why?.let { ": $it" } ?: "."}"
    }

    fun confirmRemoval() {
        val chosen = removing
        confirming = arrayListOf()
        busy = true
        failure = null
        scope.launch {
            val problems = try {
                withContext(Dispatchers.IO) { chosen.mapNotNull(::remove) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                listOf("The audio languages could not be changed.")
            }
            busy = false
            if (problems.isEmpty()) onDone(null) else failure = problems.joinToString(" ")
        }
    }

    fun fetchAgain(audio: LibraryAudioRow) {
        val trackId = audio.key.trackId ?: return
        busy = true
        failure = null
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    libraryRootPath?.let { downloadGateway?.repairAudioLanguage(it, row.id, trackId) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            busy = false
            if (result == null || result.error != null || result.value == null) {
                val why = result?.error?.message?.let(::audioFailureReason)
                failure = "Could not repair ${audio.name}${why?.let { ": $it" } ?: "."}"
            }
        }
    }

    fun apply() {
        val remove = storedIds - checked
        val add = rows.filter { !it.stored && it.key in checked }
        if (remove.isEmpty() && add.isEmpty()) {
            onBack()
            return
        }
        busy = true
        failure = null
        scope.launch {
            val problems = mutableListOf<String>()
            val queued = mutableListOf<String>()
            try {
                withContext(Dispatchers.IO) {
                    remove.forEach { key -> remove(rows.first { it.key == key })?.let(problems::add) }
                    add.forEach { track ->
                        val trackId = track.key.trackId ?: return@forEach
                        val result = downloadGateway?.addAudioLanguage(row.id, trackId)
                        if (result == null || result.error != null || result.value == null) {
                            val why = result?.error?.message?.let(SourceMetadataPolicy::diagnostic)
                            problems += "Could not add ${track.name}${why?.let { ": $it" } ?: "."}"
                        } else {
                            queued += track.name
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                problems += "The audio languages could not be changed."
            }
            busy = false
            if (problems.isEmpty()) {
                onDone(queued.takeIf { it.isNotEmpty() }?.let { "Downloading ${it.joinToString(", ")} audio. See Downloads." })
            } else {
                failure = (problems + queued.map { "Downloading $it audio." }).joinToString(" ")
            }
        }
    }

    val artwork = rememberLibraryArtwork(row.thumbnailPath)
    val glow = (artwork?.color ?: libraryTint(row.id)).copy(alpha = if (isLightGround()) 0.14f else 0.28f)
    Column(Modifier.fillMaxSize().videoGlow(glow)) {
        LibraryPageBar("Back to video details") { if (removing.isEmpty()) onBack() else confirming = arrayListOf() }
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
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            items(rows, key = { it.key }) { audio ->
                if (audioRowStatus(audio).checkable) {
                    AudioRow(audio, checked = audio.original || audio.key in checked, enabled = !busy) {
                        checked = if (audio.key in checked) checked - audio.key else checked + audio.key
                    }
                } else {
                    StoredAudioProblemRow(
                        audio,
                        offeredNow = offeredNow(audio),
                        enabled = !busy,
                        onFetch = { fetchAgain(audio) },
                        onRemove = { confirming = arrayListOf(audio.key.trackId.orEmpty()) },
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
            if (removing.isNotEmpty()) {
                AudioFooterText(libraryAudioRemovalQuestion(removing))
                LibraryButtonPair(
                    stacked = isLargeText(),
                    cancelLabel = "Cancel removal",
                    onCancel = { confirming = arrayListOf() },
                    confirmLabel = "Confirm removal",
                    onConfirm = { confirmRemoval() },
                    confirmTone = GlassButtonTone.Destructive,
                    confirmEnabled = !busy,
                )
            } else {
                AudioFooterText(
                    failure ?: listOfNotNull(libraryAudioTotal(rows, checked), libraryAudioRemovalWarning(rows, checked)).joinToString(". "),
                )
                ProgramTextButton(
                    "Use these languages",
                    onClick = { apply() },
                    tone = GlassButtonTone.Primary,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    minHeight = 54.dp,
                )
            }
        }
    }
}

@Composable
private fun AudioFooterText(text: String) {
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

/** A stored language that cannot be played now: what is wrong and what can be done about it. */
@Composable
private fun StoredAudioProblemRow(
    audio: LibraryAudioRow,
    offeredNow: Boolean?,
    enabled: Boolean,
    onFetch: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Text(audio.name, style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp))
            Text(
                libraryAudioDetail(audio, offeredNow),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val fetch = audioRowFetchLabel(audio, offeredNow)
        val removable = audioRowRemovable(audio)
        if (fetch != null || removable) {
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                fetch?.let { label ->
                    ProgramTextButton(
                        label,
                        onClick = onFetch,
                        tone = GlassButtonTone.Quiet,
                        modifier = Modifier.semantics { contentDescription = "$label ${audio.name} audio" },
                        enabled = enabled,
                    )
                }
                if (removable) {
                    ProgramTextButton(
                        "Remove",
                        onClick = onRemove,
                        tone = GlassButtonTone.Destructive,
                        modifier = Modifier.semantics { contentDescription = "Remove ${audio.name} audio" },
                        enabled = enabled,
                    )
                }
            }
        }
    }
}

/** The soft glow in the video's color at the top of the ground. */
private fun Modifier.videoGlow(color: Color): Modifier = drawBehind {
    drawRect(
        Brush.radialGradient(
            colors = listOf(color, color.copy(alpha = 0f)),
            center = Offset(size.width / 2f, 0f),
            radius = size.width,
        ),
    )
}

@Composable
private fun AudioRow(audio: LibraryAudioRow, checked: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val surface = if (checked) Modifier.libraryPanel(shape) else Modifier
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).then(surface).clip(shape)
            .toggleable(value = checked, enabled = enabled && !audio.original, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(audio.name, style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp))
            Text(
                libraryAudioDetail(audio),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = if (audio.original) colors.onTertiaryContainer else colors.onSurfaceVariant,
            )
        }
        val box = RoundedCornerShape(6.dp)
        val fill = when {
            audio.original -> colors.tertiary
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
                    painterResource(if (audio.original) R.drawable.ic_offline_pin else R.drawable.ic_check),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = if (audio.original) colors.onTertiary else colors.onPrimary,
                )
            }
        }
    }
}
