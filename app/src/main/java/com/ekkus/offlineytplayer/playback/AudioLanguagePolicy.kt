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

    /** The language's file is already loaded: select its audio track. */
    data class Select(val selectedId: AudioTrackKey) : AudioSwitch

    /**
     * Replace the media item with one built from [asset], seek to its start position, and
     * resume only if [play]. [asset] has the chosen file as its audio, so it must only be
     * handed to the player, never used to list languages again.
     */
    data class Reload(val selectedId: AudioTrackKey, val asset: LocalPlaybackAsset, val play: Boolean) : AudioSwitch
}

internal object AudioLanguagePolicy {
    /**
     * The most audio files loaded together, the original included. 2, 4 and 8 files were
     * measured (a few MB and little start-up time); more was not, so more means reloading.
     */
    const val MaxLoadedAudioFiles = 8

    /**
     * The entries to load together, or none when switching has to reload: nothing to switch,
     * too many files, or two entries naming one file.
     */
    fun loadedTogether(entries: List<AudioLanguageEntry>): List<AudioLanguageEntry> =
        entries.takeIf { list ->
            list.size in 2..MaxLoadedAudioFiles && list.mapNotNull { it.path }.distinct().size == list.size
        }.orEmpty()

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
            asset.itemId,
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
     * language that is playing reloads with the original. [loaded] names the languages whose
     * files the player already holds.
     */
    fun switchTo(
        asset: LocalPlaybackAsset,
        playingId: AudioTrackKey,
        requestedId: AudioTrackKey,
        positionMs: Long,
        playWhenReady: Boolean,
        loaded: List<AudioTrackKey> = emptyList(),
    ): AudioSwitch {
        val selected = resolveSelection(entries(asset), requestedId)
        if (selected == playingId) return AudioSwitch.Keep
        if (selected in loaded) return AudioSwitch.Select(selected)
        return AudioSwitch.Reload(
            selectedId = selected,
            asset = assetPlaying(asset, selected).copy(startPositionMs = positionMs.coerceAtLeast(0L)),
            play = playWhenReady,
        )
    }
}
