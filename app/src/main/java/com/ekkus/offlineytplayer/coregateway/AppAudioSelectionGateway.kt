package com.ekkus.offlineytplayer.coregateway

import com.ekkus.offlineytplayer.core.FfiSelectedAudioTrackResult
import com.ekkus.offlineytplayer.core.ffiSaveSelectedAudioTrack
import java.io.Closeable

interface AppAudioSelectionGateway : Closeable {
    /** [trackId] is a stored extra language's id, passed on unchanged; null means the original. */
    fun saveSelectedAudioTrack(itemId: String, trackId: String?): CoreGatewayResult<Boolean>
}

/** Production boundary for the generated UniFFI audio-selection function (ADR 0008). */
class GeneratedUniffiAudioSelectionGateway internal constructor(
    private val databasePath: String,
    private val save: (String, String, String?) -> FfiSelectedAudioTrackResult = ::ffiSaveSelectedAudioTrack,
) : AppAudioSelectionGateway {
    override fun saveSelectedAudioTrack(itemId: String, trackId: String?): CoreGatewayResult<Boolean> {
        checkNotMainThread()
        val result = save(databasePath, itemId, trackId)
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
