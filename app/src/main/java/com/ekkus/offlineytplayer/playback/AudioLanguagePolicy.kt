package com.ekkus.offlineytplayer.playback

import java.util.Locale

/** One choice in the Audio control or the Audio languages page. */
internal data class AudioLanguageEntry(
    val id: AudioTrackKey,
    val label: String,
    /** The separate audio file to play; null when the original is inside the video file. */
    val path: String?,
) {
    val isOriginal: Boolean get() = id == AudioTrackKey.Original
}

/** What the Player has to do when the viewer picks an audio language while watching. */
internal sealed interface AudioSwitch {
    data object Keep : AudioSwitch

    /**
     * Replace the media item with one built from [asset], seek to its start position, and
     * resume only if [play]. [asset] has the chosen file as its audio, so it must only be
     * handed to the player, never used to list languages again.
     */
    data class Reload(val selectedId: AudioTrackKey, val asset: LocalPlaybackAsset, val play: Boolean) : AudioSwitch
}

internal object AudioLanguagePolicy {
    /**
     * The original first, then the extra languages in stored order. Extras are offered only
     * when the original is a separate file: otherwise the video file carries its own audio,
     * and merging a second file would not replace it.
     */
    fun entries(asset: LocalPlaybackAsset, locale: Locale = Locale.getDefault()): List<AudioLanguageEntry> {
        val stored = asset.storedAudio
        // With no video, the original is the primary file itself.
        val originalPath = if (asset.audioOnly) asset.videoPath else asset.audioPath
        val extras = if (originalPath == null) {
            emptyList()
        } else {
            stored.extraTracks.filter { it.trackId.isNotBlank() }.distinctBy { it.trackId }
        }
        val names = AudioTrackNames.names(
            listOf(NamedAudioTrack(null, stored.originalLanguage, stored.originalDisplayName)) +
                extras.map { NamedAudioTrack(it.trackId, it.language, it.displayName) },
            locale,
        )
        return listOf(AudioLanguageEntry(AudioTrackKey.Original, names.first(), originalPath)) +
            extras.mapIndexed { index, track ->
                AudioLanguageEntry(AudioTrackKey.Extra(track.trackId), names[index + 1], track.path)
            }
    }

    fun canSwitch(entries: List<AudioLanguageEntry>): Boolean = entries.size > 1

    /** The original by default, and whenever the remembered language is no longer stored. */
    fun resolveSelection(entries: List<AudioLanguageEntry>, rememberedId: AudioTrackKey?): AudioTrackKey =
        rememberedId?.takeIf { id -> entries.any { it.id == id } } ?: AudioTrackKey.Original

    /** The entry to play when the video opens: the remembered language if it is still stored. */
    fun openingEntry(asset: LocalPlaybackAsset, locale: Locale = Locale.getDefault()): AudioLanguageEntry {
        val entries = entries(asset, locale)
        val id = resolveSelection(entries, AudioTrackKey.of(asset.storedAudio.rememberedTrackId))
        return entries.first { it.id == id }
    }

    /** The Audio control cycles every language and wraps; audio is never off. */
    fun nextSelection(entries: List<AudioLanguageEntry>, currentId: AudioTrackKey?): AudioTrackKey {
        if (entries.isEmpty()) return AudioTrackKey.Original
        val current = resolveSelection(entries, currentId)
        val index = entries.indexOfFirst { it.id == current }
        return entries[(index + 1) % entries.size].id
    }

    /** [asset] as the player should prepare it with the selected language. */
    fun assetPlaying(asset: LocalPlaybackAsset, selectedId: AudioTrackKey?): LocalPlaybackAsset {
        val entries = entries(asset)
        val id = resolveSelection(entries, selectedId)
        val path = entries.first { it.id == id }.path
        return if (asset.audioOnly) asset.copy(videoPath = checkNotNull(path)) else asset.copy(audioPath = path)
    }

    /**
     * [playingId] is what the player was last given. It is compared as it is, so removing the
     * language that is playing reloads with the original.
     */
    fun switchTo(
        asset: LocalPlaybackAsset,
        playingId: AudioTrackKey,
        requestedId: AudioTrackKey,
        positionMs: Long,
        playWhenReady: Boolean,
    ): AudioSwitch {
        val selected = resolveSelection(entries(asset), requestedId)
        if (selected == playingId) return AudioSwitch.Keep
        return AudioSwitch.Reload(
            selectedId = selected,
            asset = assetPlaying(asset, selected).copy(startPositionMs = positionMs.coerceAtLeast(0L)),
            play = playWhenReady,
        )
    }
}
