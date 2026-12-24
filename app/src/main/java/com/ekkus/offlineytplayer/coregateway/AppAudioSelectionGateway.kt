package com.ekkus.offlineytplayer.coregateway

import com.ekkus.offlineytplayer.core.FfiSelectedAudioTrackResult
import com.ekkus.offlineytplayer.core.ffiSaveSelectedAudioTrack
import com.ekkus.offlineytplayer.playback.AudioLanguagePolicy
import java.io.Closeable

interface AppAudioSelectionGateway : Closeable {
    /** [trackId] is the id of an audio language entry; null or the original's id means the original. */
    fun saveSelectedAudioTrack(itemId: String, trackId: String?): CoreGatewayResult<Boolean>
}

/** Production boundary for the generated UniFFI audio-selection function (ADR 0008). */
class GeneratedUniffiAudioSelectionGateway internal constructor(
    private val databasePath: String,
    private val save: (String, String, String?) -> FfiSelectedAudioTrackResult = ::ffiSaveSelectedAudioTrack,
) : AppAudioSelectionGateway {
    override fun saveSelectedAudioTrack(itemId: String, trackId: String?): CoreGatewayResult<Boolean> {
        checkNotMainThread()
        // The core stores the original as "no choice" and refuses it as a track id.
        val result = save(databasePath, itemId, trackId?.takeUnless { it == AudioLanguagePolicy.OriginalId })
        return CoreGatewayResult(
            value = result.saved,
            error = result.error?.let { error ->
                CoreGatewayError(
                    kind = error.kind.toString(),
                    message = error.message,
                    retryable = error.retryable,
                )
            },
        )
    }

    override fun close() = Unit

    companion object {
        fun open(databasePath: String): GeneratedUniffiAudioSelectionGateway =
            GeneratedUniffiAudioSelectionGateway(databasePath)
    }
}
