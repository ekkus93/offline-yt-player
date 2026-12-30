package com.ekkus.offlineytplayer.export

import android.content.Context
import android.net.Uri
import android.os.Build
import com.ekkus.offlineytplayer.core.FfiMp3Encoder
import com.ekkus.offlineytplayer.core.ffiMp3DefaultBitrateKbps
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.LocalPlaybackPolicy
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.OutputStream
import kotlin.coroutines.coroutineContext

/** How far an export has got; a null fraction means "working, total unknown". */
internal data class AudioExportProgress(val fraction: Float?)

internal class AudioExportException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/** The audio export formats v1 offers (ADR 0009). */
internal enum class AudioExportFormat { Mp3, Original }

/**
 * Exports one saved video's audio to a file the viewer picked (ADR 0009).
 *
 * MP3 export decodes with the platform decoder on this (Android) side and
 * encodes in the core through the pinned rusty_mp3 wrapper; the original-format
 * export copies the stored file with no re-encoding. Both run on the caller's
 * thread and report progress through [onProgress]; cancellation comes from the
 * coroutine context.
 */
internal object AudioExporter {

    /**
     * Decodes [sourcePath]'s audio and encodes it as a CBR MP3 in memory — the
     * owner's 192 kbps default, or the largest legal rate below 32 kHz (ADR
     * 0009). No destination I/O; [AudioExporter.exportMp3] writes the bytes.
     */
    suspend fun encodeAudioAsMp3(
        sourcePath: String,
        onProgress: (AudioExportProgress) -> Unit,
    ): ByteArray {
        var encoder: FfiMp3Encoder? = null
        decodeAudioToPcm(
            sourcePath,
            object : PcmDecodeObserver {
                override fun onFormat(format: PcmOutputFormat) {
                    // The encoder's format is fixed at construction, so the
                    // bitrate default is resolved from the decoder's real rate.
                    encoder = FfiMp3Encoder(
                        format.sampleRateHz.toUInt(),
                        format.channels.toUShort(),
                        ffiMp3DefaultBitrateKbps(format.sampleRateHz.toUInt()),
                    )
                }

                override fun onChunk(
                    pcmS16Le: ByteArray,
                    decodedSamples: Long,
                    totalSamples: Long,
                ) {
                    val active = encoder
                        ?: throw PcmAudioDecodeException("The decoder reported audio before its format")
                    active.pushPcmS16le(pcmS16Le)
                    onProgress(
                        AudioExportProgress(
                            if (totalSamples > 0) {
                                (decodedSamples.toFloat() / totalSamples).coerceIn(0f, 0.99f)
                            } else {
                                null
                            },
                        ),
                    )
                }
            },
        )
        return encoder?.finish()
            ?: throw AudioExportException("The decoder never reported its format")
    }

    /**
     * Exports the offer's audio as a CBR MP3 and writes it to the picked
     * [destination].
     */
    suspend fun exportMp3(
        context: Context,
        asset: LocalPlaybackAsset,
        offer: AudioExportOffer,
        destination: Uri,
        onProgress: (AudioExportProgress) -> Unit,
    ) {
        val target = when (offer) {
            is AudioExportOffer.Mp3AndOriginal -> offer.target
            is AudioExportOffer.Mp3Only -> offer.target
            is AudioExportOffer.Unavailable -> throw AudioExportException(offer.reason)
        }
        LocalPlaybackPolicy.validate(asset)
        val mp3 = encodeAudioAsMp3(target.sourcePath, onProgress)
        coroutineContext.ensureActive()
        openDestination(context, destination).use { it.write(mp3) }
        onProgress(AudioExportProgress(1f))
    }

    /** Copies the stored audio file to [destination] with no re-encoding (ADR 0009). */
    suspend fun exportOriginal(
        context: Context,
        sourcePath: String,
        destination: Uri,
        onProgress: (AudioExportProgress) -> Unit,
    ) {
        val source = File(sourcePath)
        if (!source.isFile) throw AudioExportException("The stored audio file is missing.")
        val total = source.length()
        openDestination(context, destination).use { output ->
            source.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                var copied = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    copied += read
                    if (total > 0) {
                        onProgress(AudioExportProgress((copied.toFloat() / total).coerceIn(0f, 0.99f)))
                    }
                }
            }
        }
        onProgress(AudioExportProgress(1f))
    }

    /**
     * Opens the picked document for writing, truncating it. The two-argument
     * [android.content.ContentResolver.openOutputStream] needs API 29; the
     * one-argument overload is the long-standing write pattern below it.
     */
    private fun openDestination(context: Context, destination: Uri): OutputStream =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.contentResolver.openOutputStream(destination, "wt")
        } else {
            context.contentResolver.openOutputStream(destination)
        } ?: throw AudioExportException("The chosen file could not be opened for writing.")
}