package com.ekkus.offlineytplayer.ui

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.ekkus.offlineytplayer.coregateway.AppAudioSelectionGateway
import com.ekkus.offlineytplayer.playback.AudioTrackKey
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import java.util.concurrent.Executors

/**
 * Saves the audio language chosen in the Player (ADR 0008). A saved choice is also held until the
 * Library reports it, so a video reopened before the next Library reload starts in that language.
 */
internal class AudioChoiceMemory(
    private val saved: () -> Map<String, AudioTrackKey>,
    val save: (itemId: String, audio: AudioTrackKey) -> Unit,
) {
    /** The asset to open; the Player's own asset is never changed while it plays. */
    fun opening(asset: LocalPlaybackAsset): LocalPlaybackAsset = asset.withSavedAudioChoice(saved())
}

@Composable
internal fun rememberAudioChoiceMemory(
    libraryState: LibraryScreenState,
    gatewayFactory: (databasePath: String) -> AppAudioSelectionGateway,
): AudioChoiceMemory {
    val context = LocalContext.current
    var saved by rememberSaveable { mutableStateOf(HashMap<String, AudioTrackKey>()) }
    // One thread, so two quick choices are written in the order they were made.
    val executor = remember {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "offline-yt-audio-selection").apply { isDaemon = true }
        }
    }
    DisposableEffect(executor) { onDispose { executor.shutdown() } }
    LaunchedEffect(libraryState) {
        if (libraryState is LibraryScreenState.Ready) saved = HashMap(unreportedAudioChoices(saved, libraryState.rows))
    }
    return remember {
        AudioChoiceMemory({ saved }) { itemId, audio ->
            val databasePath = java.io.File(context.filesDir, "offline-yt-player.sqlite3").absolutePath
            val mainHandler = Handler(Looper.getMainLooper())
            executor.execute {
                if (saveAudioChoice(gatewayFactory, databasePath, itemId, audio)) {
                    mainHandler.post { saved = HashMap(saved + (itemId to audio)) }
                }
            }
        }
    }
}

/**
 * False when the choice was not stored. Like a failed position save it is not reported: playback
 * carries on with the chosen language.
 */
internal fun saveAudioChoice(
    gatewayFactory: (databasePath: String) -> AppAudioSelectionGateway,
    databasePath: String,
    itemId: String,
    audio: AudioTrackKey,
): Boolean = runCatching {
    gatewayFactory(databasePath).use { it.saveSelectedAudioTrack(itemId, audio.trackId) }.value == true
}.getOrDefault(false)

internal fun LocalPlaybackAsset.withSavedAudioChoice(saved: Map<String, AudioTrackKey>): LocalPlaybackAsset {
    val audio = itemId?.let(saved::get) ?: return this
    return copy(storedAudio = storedAudio.copy(rememberedTrackId = audio.trackId))
}

/** The saved choices the Library rows do not show yet. */
internal fun unreportedAudioChoices(
    saved: Map<String, AudioTrackKey>,
    rows: List<LibraryRowModel>,
): Map<String, AudioTrackKey> =
    saved.filter { (itemId, audio) ->
        val row = rows.firstOrNull { it.id == itemId }
        row == null || row.storedAudio.rememberedTrackId != audio.trackId
    }
