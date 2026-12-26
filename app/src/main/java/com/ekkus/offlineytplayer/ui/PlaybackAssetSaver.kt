package com.ekkus.offlineytplayer.ui

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import com.ekkus.offlineytplayer.playback.LocalAudioTrack
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.LocalSubtitleTrack
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages

/**
 * Keeps the open video across Activity recreation (a dark-mode, font-size or language change).
 * Without it the player closed and the app fell back to the Library (emulator, 2026-12-15).
 * Every field is a String or Long, so the state fits in the saved-instance Bundle.
 */
internal val LocalPlaybackAssetSaver: Saver<LocalPlaybackAsset?, Any> = listSaver<LocalPlaybackAsset?, Any?>(
    save = { asset ->
        if (asset == null) {
            emptyList()
        } else {
            listOf(
                asset.videoPath,
                asset.audioPath,
                asset.title,
                asset.startPositionMs,
                asset.itemId,
                ArrayList(asset.subtitleTracks.flatMap { listOf(it.path, it.language, it.label, it.mimeType) }),
                ArrayList(asset.audioTracks.flatMap { listOf(it.path, it.language, it.label) }),
                asset.storedAudio.originalLanguage,
                asset.storedAudio.originalDisplayName,
                ArrayList(asset.storedAudio.extraTracks.flatMap { listOf(it.trackId, it.path, it.language, it.displayName) }),
                asset.storedAudio.rememberedTrackId,
                if (asset.audioOnly) 1L else 0L,
            )
        }
    },
    restore = { saved ->
        if (saved.isEmpty()) {
            null
        } else {
            @Suppress("UNCHECKED_CAST")
            val subtitles = saved[5] as List<String?>
            @Suppress("UNCHECKED_CAST")
            val audio = saved[6] as List<String?>
            // State saved before stored languages existed ends at index 6.
            @Suppress("UNCHECKED_CAST")
            val extras = saved.getOrNull(9) as List<String?>? ?: emptyList()
            LocalPlaybackAsset(
                videoPath = saved[0] as String,
                audioPath = saved[1] as String?,
                title = saved[2] as String,
                startPositionMs = saved[3] as Long,
                itemId = saved[4] as String?,
                subtitleTracks = subtitles.chunked(4).map { (path, language, label, mimeType) ->
                    LocalSubtitleTrack(path!!, language!!, label, mimeType!!)
                },
                audioTracks = audio.chunked(3).map { (path, language, label) -> LocalAudioTrack(path!!, language, label) },
                storedAudio = StoredAudioLanguages(
                    originalLanguage = saved.getOrNull(7) as String?,
                    originalDisplayName = saved.getOrNull(8) as String?,
                    extraTracks = extras.chunked(4).map { (trackId, path, language, displayName) ->
                        LocalExtraAudioTrack(trackId!!, path!!, language!!, displayName)
                    },
                    rememberedTrackId = saved.getOrNull(10) as String?,
                ),
                audioOnly = saved.getOrNull(11) == 1L,
            )
        }
    },
)
