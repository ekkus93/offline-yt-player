package com.ekkus.offlineytplayer.playback

import android.net.Uri
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MediaItem.SubtitleConfiguration
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.MediaSource
import java.io.File

internal data class LocalSubtitleTrack(
    val path: String,
    val language: String,
    val label: String? = null,
    val mimeType: String,
)

internal data class LocalAudioTrack(
    val path: String,
    val language: String? = null,
    val label: String? = null,
)

/** An extra audio language in its own local file, to be played in place of the original audio. */
internal data class LocalExtraAudioTrack(
    val trackId: String,
    val path: String,
    val language: String,
    val displayName: String? = null,
)

/**
 * The audio languages stored for one item (ADR 0008). Kept apart from
 * [LocalPlaybackAsset.audioTracks], which describes tracks inside the media being played.
 */
internal data class StoredAudioLanguages(
    val originalLanguage: String? = null,
    val originalDisplayName: String? = null,
    val extraTracks: List<LocalExtraAudioTrack> = emptyList(),
    /** Track id of the extra language chosen for this video; null for the original. */
    val rememberedTrackId: String? = null,
)

/** An audio track found inside the playing media (from Media3's track list), before labelling. */
internal data class DetectedAudioInfo(
    val language: String? = null,
    val label: String? = null,
)

internal data class LocalPlaybackAsset(
    val videoPath: String,
    val audioPath: String? = null,
    val title: String,
    val startPositionMs: Long = 0,
    val subtitleTracks: List<LocalSubtitleTrack> = emptyList(),
    val audioTracks: List<LocalAudioTrack> = emptyList(),
    val itemId: String? = null,
    val storedAudio: StoredAudioLanguages = StoredAudioLanguages(),
    /** There is no video: [videoPath], the primary media file, is the original audio. */
    val audioOnly: Boolean = false,
)

internal data class LocalPlaybackSourcePlan(
    val videoPath: String,
    val audioPath: String? = null,
    val startPositionMs: Long = 0,
    val subtitleTracks: List<LocalSubtitleTrack> = emptyList(),
    val audioTracks: List<LocalAudioTrack> = emptyList(),
) {
    val usesSeparateAudioVideoAssets: Boolean
        get() = audioPath != null
}

internal data class LocalPlaybackRequest(
    val videoPath: String,
    val audioPath: String? = null,
    val startPositionMs: Long = 0,
    val subtitleTracks: List<LocalSubtitleTrack> = emptyList(),
    val audioTracks: List<LocalAudioTrack> = emptyList(),
)

internal data class PlaybackPositionSnapshot(
    val positionMs: Long,
    val durationMs: Long,
)

internal object LocalPlaybackPolicy {
    const val SkipIntervalMs = 10_000L
    const val NearEndCompletedThresholdMs = 30_000L
    const val PositionPersistCadenceMs = 5_000L

    fun validate(asset: LocalPlaybackAsset): LocalPlaybackAsset {
        require(asset.videoPath.isNotBlank()) { "video path is required" }
        require(!looksRemote(asset.videoPath)) { "remote playback URIs are forbidden" }
        asset.audioPath?.let {
            require(it.isNotBlank()) { "audio path must be non-blank when present" }
            require(!looksRemote(it)) { "remote playback URIs are forbidden" }
            require(it != asset.videoPath) { "separate audio and video assets must use distinct paths" }
        }
        asset.subtitleTracks.forEach(::validateSubtitleTrack)
        asset.audioTracks.forEach(::validateAudioTrack)
        asset.storedAudio.extraTracks.forEach { validateAudioPath(it.path) }
        require(asset.startPositionMs >= 0) { "start position must be non-negative" }
        return asset
    }

    fun mediaSourcePlanFor(asset: LocalPlaybackAsset): LocalPlaybackSourcePlan {
        val validated = validate(asset)
        return LocalPlaybackSourcePlan(
            videoPath = validated.videoPath,
            audioPath = validated.audioPath,
            startPositionMs = validated.startPositionMs,
            subtitleTracks = validated.subtitleTracks,
            audioTracks = validated.audioTracks,
        )
    }

    fun playbackRequestFor(asset: LocalPlaybackAsset): LocalPlaybackRequest {
        val validated = validate(asset)
        return LocalPlaybackRequest(
            videoPath = validated.videoPath,
            audioPath = validated.audioPath,
            startPositionMs = restoredStartPosition(validated.startPositionMs),
            subtitleTracks = validated.subtitleTracks,
            audioTracks = validated.audioTracks,
        )
    }

    /**
     * MediaSession controllers transport MediaItem.mediaId, but do not preserve the
     * arbitrary LocalConfiguration.tag through their IPC serialization. Encode the
     * separate app-local audio path in the transported media ID so the service-owned
     * MediaSource.Factory can reconstruct the actual merged audio source.
     */
    private const val SplitAudioMediaIdPrefix = "offline-yt-player/split-audio/"

    /** Strip credential-bearing provider metadata before playback UI or MediaSession exposes it. */
    private fun displayTrackLabel(label: String): String =
        SourceMetadataPolicy.qualityLabel(SourceMetadataPolicy.diagnostic(label))

    internal fun displayTitle(title: String): String =
        SourceMetadataPolicy.title(SourceMetadataPolicy.diagnostic(title))

    fun mediaItemFor(asset: LocalPlaybackAsset): MediaItem {
        val request = playbackRequestFor(asset)
        val subtitleConfigurations = request.subtitleTracks.map(::subtitleConfigurationFor)
        val builder = mediaItemBuilderFor(request.videoPath)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(displayTitle(asset.title)).build())
            .setSubtitleConfigurations(subtitleConfigurations)
            .setTag(request.audioPath)
        request.audioPath?.let { path ->
            builder.setMediaId(SplitAudioMediaIdPrefix + Uri.encode(path))
        }
        return builder.build()
    }

    fun mediaItemFor(path: String): MediaItem {
        require(path.isNotBlank()) { "local path is required" }
        require(!looksRemote(path)) { "remote playback URIs are forbidden" }
        return mediaItemBuilderFor(path).build()
    }

    fun splitAudioPathFrom(item: MediaItem): String? {
        if (item.mediaId.startsWith(SplitAudioMediaIdPrefix)) {
            val path = Uri.decode(item.mediaId.removePrefix(SplitAudioMediaIdPrefix))
            require(path.isNotBlank() && !looksRemote(path)) {
                "invalid separate local audio path in MediaSession item"
            }
            return path
        }
        return item.localConfiguration?.tag as? String
    }

    fun availableSubtitleLabels(asset: LocalPlaybackAsset): List<String> = validate(asset).subtitleTracks.map { track ->
        displayTrackLabel(track.label?.takeIf(String::isNotBlank) ?: track.language)
    }

    fun availableAudioLabels(asset: LocalPlaybackAsset): List<String> = validate(asset).audioTracks.mapIndexed { index, track ->
        displayTrackLabel(
            track.label?.takeIf(String::isNotBlank)
                ?: track.language?.takeIf(String::isNotBlank)
                ?: "Track ${index + 1}",
        )
    }

    /**
     * Labels for the audio tracks that are actually inside the playing media, in track order.
     * Production downloads carry one audio stream, so the player learns about alternatives from
     * the media itself (a direct link to a dual-audio file) rather than from persisted metadata.
     * A readable language name wins ("English"), then the container's own label, then "Track N".
     * Repeated labels get a number so every track stays distinguishable.
     */
    fun detectedAudioLabels(tracks: List<DetectedAudioInfo>, locale: java.util.Locale): List<String> {
        val base = tracks.mapIndexed { index, track ->
            val languageName = track.language
                ?.takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) }
                ?.let { tag -> java.util.Locale.forLanguageTag(tag).getDisplayLanguage(locale) }
                ?.takeIf { it.isNotBlank() && !it.equals(track.language, ignoreCase = true) }
            displayTrackLabel(languageName ?: track.label?.takeIf(String::isNotBlank) ?: "Track ${index + 1}")
        }
        return base.mapIndexed { index, label ->
            if (base.count { it == label } > 1) "$label ${base.take(index + 1).count { it == label }}" else label
        }
    }

    /** Subtitle control cycles every persisted track, then Off (-1), then the first track again. */
    fun nextSubtitleSelection(current: Int, trackCount: Int): Int = when {
        trackCount <= 0 -> -1
        current < 0 -> 0
        current + 1 < trackCount -> current + 1
        else -> -1
    }

    /** Audio control cycles persisted tracks and wraps; it never selects "off". */
    fun nextAudioSelection(current: Int, trackCount: Int): Int = when {
        trackCount <= 0 -> -1
        current < 0 -> 0
        current + 1 < trackCount -> current + 1
        else -> 0
    }

    fun shouldEnableAudioSelection(asset: LocalPlaybackAsset): Boolean = availableAudioLabels(asset).size > 1

    fun restoredStartPosition(positionMs: Long): Long = positionMs.coerceAtLeast(0)

    fun persistableItemId(asset: LocalPlaybackAsset): String? =
        asset.itemId?.takeIf { it.isNotBlank() }

    fun shouldPersistPosition(
        lastPersistedPositionMs: Long,
        currentPositionMs: Long,
        durationMs: Long,
    ): Boolean {
        val snapshot = normalizedPositionSnapshot(currentPositionMs, durationMs)
        if (completedByPosition(snapshot.positionMs, snapshot.durationMs)) return true
        val last = restoredStartPosition(lastPersistedPositionMs)
        return kotlin.math.abs(snapshot.positionMs - last) >= PositionPersistCadenceMs
    }

    fun persistedPositionForStop(positionMs: Long, durationMs: Long): Long {
        val snapshot = normalizedPositionSnapshot(positionMs, durationMs)
        return if (completedByPosition(snapshot.positionMs, snapshot.durationMs)) 0L else snapshot.positionMs
    }

    @OptIn(UnstableApi::class)
    fun mediaSourceFor(
        asset: LocalPlaybackAsset,
        mediaSourceFactory: DefaultMediaSourceFactory,
    ): MediaSource {
        val plan = mediaSourcePlanFor(asset)
        val videoSource = mediaSourceFactory.createMediaSource(mediaItemFor(asset))
        val audioPath = plan.audioPath ?: return videoSource
        val audioSource = mediaSourceFactory.createMediaSource(mediaItemFor(audioPath))
        return MergingMediaSource(videoSource, audioSource)
    }

    fun completedByPosition(positionMs: Long, durationMs: Long): Boolean {
        if (durationMs <= 0L) return false
        // A fixed 30-second completion window would classify the *start* of
        // every short clip as completed and erase its resumable position.
        // Cap the window to the last quarter of short recordings, while
        // retaining the established 30-second window on longer media.
        val completionWindowMs = minOf(NearEndCompletedThresholdMs, durationMs / 4L)
        val boundedPosition = positionMs.coerceIn(0L, durationMs)
        return boundedPosition > 0L && durationMs - boundedPosition <= completionWindowMs
    }

    private fun normalizedPositionSnapshot(positionMs: Long, durationMs: Long): PlaybackPositionSnapshot {
        val normalizedDuration = durationMs.coerceAtLeast(0)
        val normalizedPosition = if (normalizedDuration == 0L) {
            positionMs.coerceAtLeast(0)
        } else {
            positionMs.coerceIn(0L, normalizedDuration)
        }
        return PlaybackPositionSnapshot(normalizedPosition, normalizedDuration)
    }

    private fun validateSubtitleTrack(track: LocalSubtitleTrack) {
        require(track.path.isNotBlank()) { "subtitle path is required" }
        require(!looksRemote(track.path)) { "remote playback URIs are forbidden" }
        require(track.language.isNotBlank()) { "subtitle language is required" }
        require(track.mimeType in supportedSubtitleMimeTypes) { "unsupported subtitle mime type" }
    }

    private fun validateAudioTrack(track: LocalAudioTrack) = validateAudioPath(track.path)

    private fun validateAudioPath(path: String) {
        require(path.isNotBlank()) { "audio track path is required" }
        require(!looksRemote(path)) { "remote playback URIs are forbidden" }
    }

    private fun subtitleConfigurationFor(track: LocalSubtitleTrack): SubtitleConfiguration =
        SubtitleConfiguration.Builder(Uri.fromFile(File(track.path)))
            .setMimeType(track.mimeType)
            .setLanguage(track.language)
            .setLabel(track.label?.let(::displayTrackLabel))
            .build()

    private fun mediaItemBuilderFor(path: String): MediaItem.Builder {
        require(path.isNotBlank()) { "local path is required" }
        require(!looksRemote(path)) { "remote playback URIs are forbidden" }
        return MediaItem.Builder().setUri(Uri.fromFile(File(path)))
    }

    private fun looksRemote(value: String): Boolean {
        val normalized = value.trim().lowercase()
        return normalized.startsWith("http://") || normalized.startsWith("https://")
    }

    private val supportedSubtitleMimeTypes = setOf(
        MimeTypes.TEXT_VTT,
        MimeTypes.APPLICATION_SUBRIP,
        MimeTypes.APPLICATION_TTML,
    )
}
