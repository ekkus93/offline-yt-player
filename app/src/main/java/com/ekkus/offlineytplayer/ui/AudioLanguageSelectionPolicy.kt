package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.CoreAudioLanguageDownload
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.playback.storedAudioLanguageName
import java.util.Locale

internal data class SetupAudioTrack(
    val trackId: String,
    val language: String,
    val displayName: String,
    val isOriginal: Boolean,
    val estimatedBytes: Long?,
) : java.io.Serializable

/** What the Add screen and its Audio languages subpage show for one selection (ADR 0008). */
internal data class AudioLanguageChoice(
    /** Original first; empty when the source offers one audio track, so nothing is shown. */
    val tracks: List<SetupAudioTrack>,
    /** The extra languages that would be downloaded; never the original. */
    val selectedTrackIds: List<String>,
    /** Why extra languages cannot be chosen for this quality, or null when they can. */
    val unavailableReason: String?,
) {
    val visible: Boolean get() = tracks.isNotEmpty()

    fun isChecked(track: SetupAudioTrack): Boolean = track.isOriginal || track.trackId in selectedTrackIds

    /** The original cannot be unchecked. */
    fun canToggle(track: SetupAudioTrack): Boolean = !track.isOriginal && unavailableReason == null

    /** Includes the original. */
    val languageCount: Int get() = 1 + selectedTrackIds.size

    /** Download size of the extra languages; null when the source does not state one of them. */
    val extraEstimatedBytes: Long?
        get() = tracks.filter { it.trackId in selectedTrackIds }
            .fold(0L as Long?) { total, track -> addSizes(total, track.estimatedBytes) }

    /** For example "Audio: Original (Korean), English". */
    val summaryLabel: String
        get() = "Audio: " + tracks.filter(::isChecked).joinToString(", ") { track ->
            if (track.isOriginal) "Original (${track.displayName})" else track.displayName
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
 * The language choice for the selected quality. The core takes extra languages only for a
 * quality whose audio is a separate file, so any other quality selects none.
 */
internal fun DownloadSetupState.audioLanguageChoice(
    selection: List<String> = selectedExtraAudioTrackIds,
): AudioLanguageChoice {
    val tracks = audioTracks.takeIf { it.size > 1 }.orEmpty()
    val reason = AudioLanguageSelectionPolicy.AudioInsideVideoReason
        .takeIf { tracks.isNotEmpty() && qualitySeparateAudioByLabel[qualityLabel] != true }
    val wanted = selection.toSet()
    return AudioLanguageChoice(
        tracks = tracks,
        selectedTrackIds = if (reason != null) emptyList()
        else tracks.filter { !it.isOriginal && it.trackId in wanted }.map { it.trackId }.distinct(),
        unavailableReason = reason,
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
    addSizes(qualityEstimatedBytesByLabel[qualityLabel], separateOriginalAudioBytes()),
    audioLanguageChoice().extraEstimatedBytes,
)

/**
 * The quality's size is the video file alone when the audio is separate, so this adds the
 * original audio format that will be downloaded. The language list's size stands in only when
 * the analysis names no format; null when the size is unstated.
 */
private fun DownloadSetupState.separateOriginalAudioBytes(): Long? {
    if (qualitySeparateAudioByLabel[qualityLabel] != true) return 0L
    val formatId = selectedAudioFormatId ?: defaultAudioFormatId
    if (formatId != null) return audioEstimatedBytesByFormatId[formatId]
    return audioTracks.firstOrNull { it.isOriginal }?.estimatedBytes
}

/** Picks a format of the original audio; null returns to the automatic one. */
internal fun DownloadSetupState.withAudioFormat(formatId: String?): DownloadSetupState =
    copy(selectedAudioFormatId = formatId).withEstimatedSizeLabel()

/** Rewrites the size line; call after anything that changes what would be downloaded. */
internal fun DownloadSetupState.withEstimatedSizeLabel(): DownloadSetupState = copy(
    estimatedSizeLabel = estimatedBytesWithExtraAudio()?.let(DisplayFormat::setupBytes) ?: "Size unavailable",
)

private fun addSizes(first: Long?, second: Long?): Long? {
    if (first == null || second == null || first < 0L || second < 0L) return null
    return if (second > Long.MAX_VALUE - first) Long.MAX_VALUE else first + second
}

/** The source's name for a language, else its name in the device's language, else the code. */
internal fun audioLanguageName(
    code: String,
    displayName: String? = null,
    locale: Locale = Locale.getDefault(),
): String = storedAudioLanguageName(code, displayName, locale) ?: SourceMetadataPolicy.qualityLabel(code)

/** Marks a Downloads row as one extra language of a video; its title is the video's. */
internal data class DownloadRowAudioLanguage(
    val itemId: String,
    val languageCode: String,
    val trackId: String,
    val languageName: String,
) {
    val label: String get() = "Audio: $languageName"
}

internal fun downloadRowAudioLanguage(
    download: CoreAudioLanguageDownload,
    locale: Locale = Locale.getDefault(),
): DownloadRowAudioLanguage =
    DownloadRowAudioLanguage(
        itemId = download.itemId,
        languageCode = download.language,
        trackId = download.trackId,
        languageName = audioLanguageName(download.language, locale = locale),
    )
