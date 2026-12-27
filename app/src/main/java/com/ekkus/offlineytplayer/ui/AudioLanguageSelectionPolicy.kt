package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.CoreAudioInventoryTrack
import com.ekkus.offlineytplayer.coregateway.CoreAudioLanguageDownload
import com.ekkus.offlineytplayer.coregateway.plausibleDownloadBytes
import com.ekkus.offlineytplayer.playback.AudioTrackNames
import com.ekkus.offlineytplayer.playback.NamedAudioTrack
import java.util.Locale

internal data class SetupAudioTrack(
    val trackId: String,
    val language: String,
    val displayName: String,
    val isOriginal: Boolean,
    val estimatedBytes: Long?,
    /** See [com.ekkus.offlineytplayer.coregateway.CoreSourceAudioTrack.containerSizes]. */
    val containerSizes: Map<String, Long?> = emptyMap(),
) : java.io.Serializable

/** What the Add screen and its Audio languages subpage show for one selection (ADR 0008). */
internal data class AudioLanguageChoice(
    /** Original first; empty when the source offers one audio track, so nothing is shown. */
    val tracks: List<SetupAudioTrack>,
    /** The extra languages that would be downloaded; never the original. */
    val selectedTrackIds: List<String>,
    /** Why extra languages cannot be chosen for this quality, or null when they can. */
    val unavailableReason: String?,
    /** The Library item the download will be: its link. Names are remembered under it. */
    val itemId: String? = null,
) {
    val visible: Boolean get() = tracks.isNotEmpty()

    fun isChecked(track: SetupAudioTrack): Boolean = track.isOriginal || track.trackId in selectedTrackIds

    /** The original cannot be unchecked. */
    fun canToggle(track: SetupAudioTrack): Boolean = !track.isOriginal && unavailableReason == null

    private val names: Map<String, String> by lazy {
        val labels = AudioTrackNames.names(
            itemId,
            tracks.map { NamedAudioTrack(it.trackId, it.language, it.displayName, it.isOriginal) },
        )
        tracks.mapIndexed { index, track -> track.trackId to labels[index] }.toMap()
    }

    /** What the track is called, by the naming rule every screen shares. */
    fun name(track: SetupAudioTrack): String = names[track.trackId] ?: track.displayName

    /** Includes the original. */
    val languageCount: Int get() = 1 + selectedTrackIds.size

    /** Download size of the extra languages; null when the source does not state one of them. */
    val extraEstimatedBytes: Long?
        get() = tracks.filter { it.trackId in selectedTrackIds }
            .fold(0L as Long?) { total, track -> addSizes(total, plausibleDownloadBytes(track.estimatedBytes)) }

    /** Download size of every checked language, original included; null when one is unstated. */
    val checkedEstimatedBytes: Long?
        get() = sumSizes(tracks.filter(::isChecked).map { plausibleDownloadBytes(it.estimatedBytes) })

    /** For example "Audio: Original (Korean), English". */
    val summaryLabel: String
        get() = "Audio: " + tracks.filter(::isChecked).joinToString(", ") { track ->
            // "Original (…)" already marks the original, so it needs no further distinction.
            if (!track.isOriginal) name(track) else "Original (${track.displayName.ifBlank { "unnamed" }})"
        }
}

internal object AudioLanguageSelectionPolicy {
    const val AudioInsideVideoReason = "This quality has its audio inside the video file, so no language can be added."

    /** The draft selection after tapping a row; the subpage keeps it until confirmed. */
    fun toggle(choice: AudioLanguageChoice, trackId: String): List<String> {
        val track = choice.tracks.firstOrNull { it.trackId == trackId }
        if (track == null || !choice.canToggle(track)) return choice.selectedTrackIds
        return if (trackId in choice.selectedTrackIds) choice.selectedTrackIds - trackId
        else choice.selectedTrackIds + trackId
    }
}

/**
 * The size of the stream fetched for a language beside an original audio file in
 * [originalContainer]. [estimatedBytes] is the size beside the source's default original,
 * and stands in only where no other figure could differ; null is "not known".
 */
internal fun sizeBesideOriginal(
    estimatedBytes: Long?,
    containerSizes: Map<String, Long?>,
    originalContainer: String?,
): Long? = when {
    containerSizes.isEmpty() -> estimatedBytes
    originalContainer != null && originalContainer in containerSizes -> containerSizes[originalContainer]
    containerSizes.values.all { it == estimatedBytes } -> estimatedBytes
    else -> null
}

/** The picked original audio format, when it is not the one the sizes are stated beside. */
private fun DownloadSetupState.alternateAudioFormatId(): String? =
    selectedAudioFormatId?.takeIf { it != defaultAudioFormatId }

/** The source's languages with the sizes of the streams this setup would fetch. */
private fun DownloadSetupState.plannedAudioTracks(): List<SetupAudioTrack> {
    val formatId = alternateAudioFormatId() ?: return audioTracks
    val container = audioContainerByFormatId[formatId]
    return audioTracks.map { track ->
        track.copy(
            estimatedBytes = if (track.isOriginal) audioEstimatedBytesByFormatId[formatId]
            else sizeBesideOriginal(track.estimatedBytes, track.containerSizes, container),
        )
    }
}

/**
 * The language choice for the selected quality. The core takes extra languages only for a
 * quality whose audio is a separate file, so any other quality selects none.
 */
internal fun DownloadSetupState.audioLanguageChoice(
    selection: List<String> = selectedExtraAudioTrackIds,
): AudioLanguageChoice {
    val tracks = plannedAudioTracks().takeIf { it.size > 1 }.orEmpty()
    val reason = AudioLanguageSelectionPolicy.AudioInsideVideoReason
        .takeIf {
            tracks.isNotEmpty() && qualitySeparateAudioByLabel[qualityLabel] != true &&
                qualityAudioOnlyByLabel[qualityLabel] != true
        }
    val wanted = selection.toSet()
    return AudioLanguageChoice(
        tracks = tracks,
        selectedTrackIds = if (reason != null) emptyList()
        else tracks.filter { !it.isOriginal && it.trackId in wanted }.map { it.trackId }.distinct(),
        unavailableReason = reason,
        // The core stores a new download under its link, which is also its job id.
        itemId = sourceUrl.takeIf(String::isNotBlank),
    )
}

/** Confirms the subpage's selection. Ignored while the quality cannot take extra languages. */
internal fun DownloadSetupState.withExtraAudioTracks(selection: List<String>): DownloadSetupState {
    val choice = audioLanguageChoice(selection)
    if (!choice.visible || choice.unavailableReason != null) return this
    return copy(selectedExtraAudioTrackIds = choice.selectedTrackIds).withEstimatedSizeLabel()
}

/**
 * Everything the download would fetch that has a size: the video, the original audio when it is
 * a separate file, and the extra languages; null when any of those is unstated.
 */
internal fun DownloadSetupState.estimatedBytesWithExtraAudio(): Long? = addSizes(
    addSizes(qualityBytes(), separateOriginalAudioBytes()),
    audioLanguageChoice().extraEstimatedBytes,
)

/** The selected quality's own file. "Audio only" is the original audio, so a picked format is it. */
private fun DownloadSetupState.qualityBytes(): Long? {
    val formatId = alternateAudioFormatId()
    return plausibleDownloadBytes(
        if (formatId != null && qualityAudioOnlyByLabel[qualityLabel] == true) audioEstimatedBytesByFormatId[formatId]
        else qualityEstimatedBytesByLabel[qualityLabel],
    )
}

/**
 * The quality's size is the video file alone when the audio is separate, so this adds the
 * original audio format that will be downloaded. The language list's size stands in only when
 * the analysis names no format; null when the size is unstated.
 */
private fun DownloadSetupState.separateOriginalAudioBytes(): Long? {
    if (qualitySeparateAudioByLabel[qualityLabel] != true) return 0L
    val formatId = selectedAudioFormatId ?: defaultAudioFormatId
    if (formatId != null) return plausibleDownloadBytes(audioEstimatedBytesByFormatId[formatId])
    return plausibleDownloadBytes(audioTracks.firstOrNull { it.isOriginal }?.estimatedBytes)
}

/** The selected subtitle file's size; null when nothing is selected or the source states none. */
internal fun DownloadSetupState.subtitleBytes(trackId: String? = selectedSubtitleTrackId): Long? =
    trackId?.let { plausibleDownloadBytes(subtitleEstimatedBytesByTrackId[it]) }

/**
 * Video, audio and the selected subtitle. A subtitle of unstated size is left out, which
 * [estimatedSizeLabelFor] says.
 */
internal fun DownloadSetupState.estimatedTotalBytes(): Long? =
    addSizes(estimatedBytesWithExtraAudio(), subtitleBytes() ?: 0L)

/** The size as every figure for a whole download words it. */
internal fun DownloadSetupState.estimatedSizeLabelFor(): String {
    val size = estimatedTotalBytes()?.let(DisplayFormat::setupBytes) ?: return "Size unavailable"
    val leftOut = selectedSubtitleTrackId != null && subtitleBytes() == null
    return if (leftOut) "$size plus subtitles" else size
}

/** Rewrites the size line; call after anything that changes what would be downloaded. */
internal fun DownloadSetupState.withEstimatedSizeLabel(): DownloadSetupState = copy(
    estimatedSizeLabel = estimatedSizeLabelFor(),
)

internal fun DownloadSetupState.withSubtitle(trackId: String?): DownloadSetupState =
    copy(selectedSubtitleTrackId = trackId).withEstimatedSizeLabel()

/** Null when either is unknown or the sum cannot be held, so no made-up figure is shown. */
private fun addSizes(first: Long?, second: Long?): Long? {
    if (first == null || second == null || first < 0L || second < 0L) return null
    return if (second > Long.MAX_VALUE - first) null else first + second
}

/** The sum of [sizes]; null as soon as one is unknown or the sum cannot be held. */
internal fun sumSizes(sizes: List<Long?>): Long? = sizes.fold(0L as Long?, ::addSizes)

/** Marks a Downloads row as one extra language of a video; its title is the video's. */
internal data class DownloadRowAudioLanguage(
    val itemId: String,
    val languageCode: String,
    val trackId: String,
    val languageName: String,
) {
    val label: String get() = "Audio: $languageName"
}

/**
 * The language rows of the queue, named by the shared rule with each video's own tracks taken
 * together. A job carries no name: [inventory] has the one stored with that video, for a saved
 * language and for a queued one.
 */
internal fun downloadRowAudioLanguages(
    downloads: List<CoreAudioLanguageDownload>,
    locale: Locale = Locale.getDefault(),
    inventory: Map<String, List<CoreAudioInventoryTrack>> = emptyMap(),
): Map<CoreAudioLanguageDownload, DownloadRowAudioLanguage> =
    downloads.distinct().groupBy { it.itemId }.flatMap { (itemId, item) ->
        val saved = inventory[itemId].orEmpty().filter { it.trackId.isNotBlank() }.distinctBy { it.trackId }
        val listed = saved.mapTo(mutableSetOf()) { it.trackId }
        val tracks = saved.map { Triple(it.trackId, it.language, it.displayName) } +
            item.filter { it.trackId !in listed }.distinctBy { it.trackId }
                .map { Triple(it.trackId, it.language, null as String?) }
        val names = tracks.map { it.first }.zip(
            AudioTrackNames.names(
                itemId,
                tracks.map { (trackId, language, displayName) ->
                    NamedAudioTrack(
                        trackId,
                        language,
                        displayName ?: AudioTrackNames.seenDisplayName(itemId, trackId, language),
                    )
                },
                locale,
            ),
        ).toMap()
        item.map {
            it to DownloadRowAudioLanguage(it.itemId, it.language, it.trackId, names.getValue(it.trackId))
        }
    }.toMap()
