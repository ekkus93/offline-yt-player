package com.ekkus.offlineytplayer

import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreAudioInventoryTrack
import com.ekkus.offlineytplayer.coregateway.CoreLibraryPlaybackAsset
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import java.io.File

/**
 * The audio languages of a playable item that are safe to play, with each file resolved the
 * same way as the original audio. An extra is playable only when [inventory] says its file is
 * present: a missing, damaged or unchecked one is dropped instead of failing the Library,
 * because the original is always there to play (ADR 0008). The stored language itself stays in
 * the inventory, where it can be repaired or removed.
 */
internal fun CoreLibraryPlaybackAsset.storedAudioLanguages(
    libraryRoot: File,
    inventory: List<CoreAudioInventoryTrack>,
): StoredAudioLanguages {
    if (!playable) return StoredAudioLanguages()
    val present = inventory.filter { it.fileState == CoreAudioFileState.Present }.mapTo(mutableSetOf()) { it.trackId }
    return StoredAudioLanguages(
        originalLanguage = audioLanguage,
        originalDisplayName = audioDisplayName,
        extraTracks = extraAudioTracks.mapNotNull { track ->
            safeLocalPlaybackPath(libraryRoot, track.relativePath)?.takeIf { track.trackId in present }?.let { path ->
                LocalExtraAudioTrack(track.trackId, path, track.language, track.displayName)
            }
        },
        rememberedTrackId = selectedAudioTrackId,
    )
}
