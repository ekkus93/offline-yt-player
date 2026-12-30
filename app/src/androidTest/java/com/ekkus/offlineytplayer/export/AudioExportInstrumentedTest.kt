package com.ekkus.offlineytplayer.export

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * MP3 export over the real fixture media (ADR 0009): the platform decoders for
 * both stored formats — AAC in m4a and Opus in webm — plus the audio track of
 * a combined video, feeding the pinned rusty_mp3 encoder through the core FFI.
 * Emulator-only; the fixtures are the playback tests' own files.
 */
@RunWith(AndroidJUnit4::class)
class AudioExportInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    /** The playback fixtures ship in the androidTest APK, so they come from its assets. */
    private fun fixture(name: String): File {
        val file = File(context.cacheDir, name)
        if (!file.isFile || file.length() == 0L) {
            instrumentation.context.assets.open("playback/$name").use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return file
    }

    private fun containsAscii(haystack: ByteArray, needle: String, limit: Int): Boolean {
        val bytes = needle.toByteArray()
        if (haystack.size < bytes.size) return false
        search@ for (start in 0..minOf(haystack.size - bytes.size, limit)) {
            for (offset in bytes.indices) {
                if (haystack[start + offset] != bytes[offset]) continue@search
            }
            return true
        }
        return false
    }

    /** The structural checks every export must pass: sync, Info tag, plausible size. */
    private fun assertIsMp3(mp3: ByteArray, minBytes: Int, maxBytes: Int) {
        assertTrue("MP3 too small: ${mp3.size} bytes", mp3.size in minBytes..maxBytes)
        assertEquals("missing MPEG frame sync", 0xFF.toByte(), mp3[0])
        assertEquals(
            "missing MPEG frame sync",
            0xE0.toByte(),
            (mp3[1].toInt() and 0xE0).toByte(),
        )
        assertTrue(
            "no LAME Info tag near the start",
            containsAscii(mp3, "Info", limit = 4_096),
        )
    }

    @Test
    fun aacM4aExportsAsValidMp3() = runBlocking {
        System.loadLibrary("offline_yt_core")
        val mp3 = withTimeout(120_000) {
            AudioExporter.encodeAudioAsMp3(fixture("lang_original_44k_20s.m4a").absolutePath) { }
        }
        // 20 s at 192 kbps is ~480 kB; framing and priming put it near that.
        assertIsMp3(mp3, minBytes = 360_000, maxBytes = 640_000)
    }

    @Test
    fun opusWebmExportsAsValidMp3() = runBlocking {
        System.loadLibrary("offline_yt_core")
        val mp3 = withTimeout(120_000) {
            AudioExporter.encodeAudioAsMp3(fixture("lang_opus_20s.webm").absolutePath) { }
        }
        assertIsMp3(mp3, minBytes = 360_000, maxBytes = 640_000)
    }

    @Test
    fun combinedVideoExportsItsAudioTrackAsMp3() = runBlocking {
        System.loadLibrary("offline_yt_core")
        // Two AAC tracks in one MP4: the decoder takes the first audio track.
        val mp3 = withTimeout(120_000) {
            AudioExporter.encodeAudioAsMp3(fixture("multi_audio_2s.mp4").absolutePath) { }
        }
        // 2 s at 192 kbps is ~48 kB.
        assertIsMp3(mp3, minBytes = 30_000, maxBytes = 90_000)
    }

    @Test
    fun decoderReportsTheFixtureFormats() = runBlocking {
        System.loadLibrary("offline_yt_core")
        var aacFormat: PcmOutputFormat? = null
        withTimeout(120_000) {
            decodeAudioToPcm(
                fixture("lang_original_44k_20s.m4a").absolutePath,
                object : PcmDecodeObserver {
                    override fun onFormat(format: PcmOutputFormat) {
                        aacFormat = format
                    }

                    override fun onChunk(pcmS16Le: ByteArray, decodedSamples: Long, totalSamples: Long) {}
                },
            )
        }
        // The fixture is a mono 44.1 kHz AAC track; the encoder takes it as it is.
        assertEquals(PcmOutputFormat(44_100, 1), aacFormat)

        var opusFormat: PcmOutputFormat? = null
        withTimeout(120_000) {
            decodeAudioToPcm(
                fixture("lang_opus_20s.webm").absolutePath,
                object : PcmDecodeObserver {
                    override fun onFormat(format: PcmOutputFormat) {
                        opusFormat = format
                    }

                    override fun onChunk(pcmS16Le: ByteArray, decodedSamples: Long, totalSamples: Long) {}
                },
            )
        }
        // Opus decodes at 48 kHz whatever the container advertises.
        assertEquals(48_000, opusFormat?.sampleRateHz)
        assertTrue("channels: ${opusFormat?.channels}", opusFormat?.channels in 1..2)
    }

    @Test
    fun progressReachesTheEndForAWholeTrack() = runBlocking {
        System.loadLibrary("offline_yt_core")
        val fractions = mutableListOf<Float?>()
        withTimeout(120_000) {
            AudioExporter.encodeAudioAsMp3(fixture("lang_original_44k_20s.m4a").absolutePath) { progress ->
                fractions += progress.fraction
            }
        }
        assertTrue("no progress reported", fractions.size > 2)
        val last = fractions.last()
        assertTrue("progress never advanced: $last", last != null && last > 0.5f)
        assertTrue("progress exceeded the cap: $last", last != null && last <= 0.99f)
    }
}