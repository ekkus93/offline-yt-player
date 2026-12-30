package com.ekkus.offlineytplayer.export

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.ensureActive
import java.io.IOException
import kotlin.coroutines.coroutineContext

/** The decoder's actual PCM output format, reported once per decode before any chunk. */
internal data class PcmOutputFormat(
    val sampleRateHz: Int,
    val channels: Int,
)

/** Receives one decoded audio file as interleaved little-endian 16-bit PCM. */
internal interface PcmDecodeObserver {
    /** Called once, before the first chunk, with the decoder's real output format. */
    fun onFormat(format: PcmOutputFormat)

    /**
     * Called per decoded chunk. [decodedSamples] counts samples per channel so
     * far; [totalSamples] is the whole track's sample count, or -1 when the
     * container carries no duration.
     */
    fun onChunk(pcmS16Le: ByteArray, decodedSamples: Long, totalSamples: Long)
}

internal class PcmAudioDecodeException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/** Keeps the dequeue loops responsive to cancellation without busy-waiting. */
private const val CodecTimeoutUs = 10_000L

/**
 * Decodes the first audio track of [path] to interleaved little-endian 16-bit
 * PCM with the platform decoder (MediaCodec), which handles both stored
 * formats — AAC in m4a and Opus in webm (ADR 0009). Runs synchronously on the
 * caller's thread; cancellation comes from the coroutine context.
 *
 * The decoder's real output format is read from `INFO_OUTPUT_FORMAT_CHANGED`
 * and may differ from the track's (the 16-bit request can be ignored), so the
 * caller must build its encoder from [PcmDecodeObserver.onFormat], not from
 * the container.
 */
internal suspend fun decodeAudioToPcm(
    path: String,
    observer: PcmDecodeObserver,
) {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(path)
        val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
            extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                ?.startsWith("audio/") == true
        } ?: throw PcmAudioDecodeException("No audio track in $path")
        extractor.selectTrack(trackIndex)
        val trackFormat = extractor.getTrackFormat(trackIndex)
        val durationUs =
            if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) trackFormat.getLong(MediaFormat.KEY_DURATION) else -1L
        val mime = trackFormat.getString(MediaFormat.KEY_MIME)
            ?: throw PcmAudioDecodeException("The audio track in $path has no MIME type")
        // Ask for 16-bit PCM out; the real format still comes from the decoder.
        trackFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        codec = MediaCodec.createDecoderByType(mime)
        codec.configure(trackFormat, null, null, 0)
        codec.start()
        decodeLoop(extractor, codec, durationUs, observer)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: PcmAudioDecodeException) {
        throw error
    } catch (error: IOException) {
        throw PcmAudioDecodeException("Could not read $path: ${error.message}", error)
    } catch (error: IllegalArgumentException) {
        throw PcmAudioDecodeException("Unsupported audio in $path: ${error.message}", error)
    } finally {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        runCatching { extractor.release() }
    }
}

private suspend fun decodeLoop(
    extractor: MediaExtractor,
    codec: MediaCodec,
    durationUs: Long,
    observer: PcmDecodeObserver,
) {
    val bufferInfo = MediaCodec.BufferInfo()
    var formatReported = false
    var channels = 0
    var floatOutput = false
    var decodedSamples = 0L
    var totalSamples = -1L
    var inputDone = false
    while (true) {
        coroutineContext.ensureActive()
        if (!inputDone) {
            val inputIndex = codec.dequeueInputBuffer(CodecTimeoutUs)
            if (inputIndex >= 0) {
                val input = codec.getInputBuffer(inputIndex)
                if (input == null) {
                    throw PcmAudioDecodeException("The decoder gave no input buffer")
                }
                val size = extractor.readSampleData(input, 0)
                if (size < 0) {
                    codec.queueInputBuffer(
                        inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                    )
                    inputDone = true
                } else {
                    codec.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
            }
        }
        val outputIndex = codec.dequeueOutputBuffer(bufferInfo, CodecTimeoutUs)
        when {
            outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                val outputFormat = codec.outputFormat
                val sampleRate =
                    if (outputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    } else {
                        -1
                    }
                channels =
                    if (outputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    } else {
                        -1
                    }
                if (sampleRate <= 0 || channels < 1) {
                    throw PcmAudioDecodeException(
                        "The decoder reported an unusable output format " +
                            "($sampleRate Hz, $channels channels)",
                    )
                }
                if (channels > 2) {
                    throw PcmAudioDecodeException(
                        "The decoder produced $channels channels; only mono and stereo " +
                            "can be exported (ADR 0009)",
                    )
                }
                val encoding =
                    if (outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    } else {
                        AudioFormat.ENCODING_PCM_16BIT
                    }
                if (encoding != AudioFormat.ENCODING_PCM_16BIT && encoding != AudioFormat.ENCODING_PCM_FLOAT) {
                    throw PcmAudioDecodeException("The decoder produced unsupported PCM encoding $encoding")
                }
                floatOutput = encoding == AudioFormat.ENCODING_PCM_FLOAT
                if (durationUs > 0) totalSamples = durationUs * sampleRate / 1_000_000
                observer.onFormat(PcmOutputFormat(sampleRate, channels))
                formatReported = true
            }
            outputIndex >= 0 -> {
                val output = codec.getOutputBuffer(outputIndex)
                    ?: throw PcmAudioDecodeException("The decoder gave no output buffer")
                val bytes = ByteArray(bufferInfo.size)
                output.get(bytes)
                codec.releaseOutputBuffer(outputIndex, false)
                if (bytes.isNotEmpty()) {
                    if (!formatReported) {
                        throw PcmAudioDecodeException("The decoder produced audio before its format")
                    }
                    // Decoders interleave s16 and float output; planar output is
                    // not produced for these two codecs on Android.
                    val chunk = if (floatOutput) floatToS16Le(bytes) else bytes
                    decodedSamples += chunk.size / 2 / channels
                    observer.onChunk(chunk, decodedSamples, totalSamples)
                }
                if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            // INFO_TRY_AGAIN_LATER: keep looping; cancellation is checked at the top.
        }
    }
}

/** Converts interleaved little-endian float32 PCM to interleaved little-endian s16. */
private fun floatToS16Le(littleEndianFloats: ByteArray): ByteArray {
    val samples = littleEndianFloats.size / 4
    val out = ByteArray(samples * 2)
    for (index in 0 until samples) {
        val offset = index * 4
        val bits = (littleEndianFloats[offset].toInt() and 0xFF) or
            ((littleEndianFloats[offset + 1].toInt() and 0xFF) shl 8) or
            ((littleEndianFloats[offset + 2].toInt() and 0xFF) shl 16) or
            ((littleEndianFloats[offset + 3].toInt() and 0xFF) shl 24)
        val clipped = Float.fromBits(bits).coerceIn(-1f, 1f)
        val sample = (clipped * 32767f).toInt().toShort()
        out[index * 2] = (sample.toInt() and 0xFF).toByte()
        out[index * 2 + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
    }
    return out
}