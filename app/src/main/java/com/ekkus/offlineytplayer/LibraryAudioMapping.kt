package com.ekkus.offlineytplayer

import com.ekkus.offlineytplayer.coregateway.CoreLibraryPlaybackAsset
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import java.io.File

/**
 * The stored audio languages of a playable item, with each file resolved the same way as the
 * original audio. An extra whose file is missing or unsafe is dropped instead of failing the
 * Library, because the original is always there to play (ADR 0008).
 */
internal fun CoreLibraryPlaybackAsset.storedAudioLanguages(libraryRoot: File): StoredAudioLanguages {
    if (!playable) return StoredAudioLanguages()
    return StoredAudioLanguages(
        originalLanguage = audioLanguage,
        originalDisplayName = audioDisplayName,
        extraTracks = extraAudioTracks.mapNotNull { track ->
            safeLocalPlaybackPath(libraryRoot, track.relativePath)?.let { path ->
                LocalExtraAudioTrack(track.trackId, path, track.language, track.displayName)
            }
        },
        rememberedTrackId = selectedAudioTrackId,
    )
}
