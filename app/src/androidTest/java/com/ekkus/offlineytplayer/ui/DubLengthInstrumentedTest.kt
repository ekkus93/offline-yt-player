package com.ekkus.offlineytplayer.ui

import android.content.ComponentName
import android.os.SystemClock
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.coregateway.AppPlaybackPositionGateway
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.PlaybackSessionService
import com.ekkus.offlineytplayer.playback.playingAudioPath
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import com.ekkus.offlineytplayer.playback.stopPlaybackServiceIfRunning
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * A separate audio file shorter than, equal to or longer than the 20 s video (ADR 0008, FIX-54):
 * a longer one plays on over the last picture, a shorter one goes silent, and the Player never
 * shows a position past the video's length. The video's last frame is at 19.9 s.
 *
 * "Original" means the file under test is the video's original audio; "switched" means it is an
 * extra language chosen with the Audio control.
 */
@RunWith(AndroidJUnit4::class)
class DubLengthInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = mutableListOf<File>()
    private val saved = CopyOnWriteArrayList<Pair<Long, Long?>>()
    private var observer: MediaController? = null

    @Volatile private var servicePlayer: ExoPlayer? = null

    @Volatile private var lastFrameMs = -1L

    @get:Rule(order = 0)
    val freshPlaybackService = object : ExternalResource() {
        override fun before() {
            stopPlaybackServiceIfRunning()
            PlaybackSessionService.playerCreationObserver = { servicePlayer = it }
        }

        override fun after() {
            observer?.let { instrumentation.runOnMainSync { it.release() } }
            PlaybackSessionService.playerCreationObserver = null
            stopPlaybackServiceIfRunning()
            fixtures.forEach(File::delete)
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Test
    fun shorterOriginalAudioLetsTheVideoRunToItsOwnEnd() = endsWithTheVideo(Short16s, switched = false)

    @Test
    fun shorterSwitchedAudioLetsTheVideoRunToItsOwnEnd() = endsWithTheVideo(Short16s, switched = true)

    @Test
    fun equalOriginalAudioEndsWithTheVideo() = endsWithTheVideo(Equal20sOriginal, switched = false)

    @Test
    fun equalSwitchedAudioEndsWithTheVideo() = endsWithTheVideo(Equal20s, switched = true)

    @Test
    fun longerOriginalAudioHoldsTheLastFrameUntilTheAudioEnds() = holdsTheLastFrame(switched = false)

    @Test
    fun longerSwitchedAudioHoldsTheLastFrameUntilTheAudioEnds() = holdsTheLastFrame(switched = true)

    /** Audio past the video's end plays on; changing to a 20 s track there ends playback. */
    @Test
    fun switchingWhileALongerDubPlaysPastTheVideoEndEndsPlayback() {
        open(Long24s, switched = true)
        seek(19_000)
        setPlaying(true)
        // The service player reports the real position; the screen's controller stops at 20 s.
        await("past the video's end") { currentPosition > 21_000 && playbackState == Player.STATE_READY }
        compose.tapAudioControl("French")
        compose.onNodeWithContentDescription("Audio: English").assertIsDisplayed()
        await("ended on the original") { playbackState == Player.STATE_ENDED }
        assertNull(player { playerError })
        // The player stops where it was, past the video's end; the screen still says 0:20.
        assertTrue(player { currentPosition } in 20_000..24_100)
        awaitShownPosition("0:20")
        assertShownDuration()
    }

    /** Changing to a dub at a time it has no sound for leaves the picture playing silently. */
    @Test
    fun switchingPastAShorterDubsEndPlaysTheRestOfTheVideo() {
        open(Short16s, switched = true)
        compose.tapAudioControl("French")
        awaitRate(OriginalRate)
        setPlaying(false)
        seek(18_000)
        await("at 18 s") { playbackState == Player.STATE_READY && currentPosition == 18_000L }
        compose.tapAudioControl("English")
        compose.onNodeWithContentDescription("Audio: French").assertIsDisplayed()
        await("short dub ready at 18 s") {
            playingAudioPath()?.endsWith(Short16s.file) == true && playbackState == Player.STATE_READY &&
                currentPosition == 18_000L
        }
        setPlaying(true)
        await("ended") { playbackState == Player.STATE_ENDED }
        assertNull(player { playerError })
        assertNear(20_000, player { currentPosition })
    }

    private fun endsWithTheVideo(audio: Audio, switched: Boolean) {
        open(audio, switched)
        assertShownDuration()

        seek(18_000)
        setPlaying(true)
        await("ended") { playbackState == Player.STATE_ENDED }
        assertNear(20_000, player { currentPosition })
        assertEquals(19_900, lastFrameMs)
        assertFinishedIsSaved()
        awaitShownPosition("0:20")

        // Within the last two seconds and at the very end, paused: it stays put and is not "ended".
        setPlaying(false)
        listOf(18_500L to 18_500L, 20_000L to 19_999L).forEach { (target, reached) -> assertPausedSeek(target, reached) }
        // The same while playing: both end at the video's end.
        listOf(18_500L, 20_000L).forEach { target ->
            setPlaying(false)
            seek(5_000)
            await("away from the end") { playbackState == Player.STATE_READY && currentPosition == 5_000L }
            setPlaying(true)
            seek(target)
            await("ended after seeking to $target") { playbackState == Player.STATE_ENDED }
            assertNear(20_000, player { currentPosition })
        }
        assertNull(player { playerError })
    }

    private fun holdsTheLastFrame(switched: Boolean) {
        open(Long24s, switched)
        assertShownDuration()

        seek(18_000)
        setPlaying(true)
        await("audio playing past the video's end") { currentPosition > 21_000 }
        assertEquals(Player.STATE_READY, player { playbackState })
        assertTrue(player { isPlaying })
        assertEquals(19_900, lastFrameMs)
        assertEquals("the video still sets the duration", 20_000L, player { duration })
        // While it plays on, the screen stays at 0:20 of 0:20 and the item already counts as finished.
        awaitShownPosition("0:20")

        await("ended with the audio") { playbackState == Player.STATE_ENDED }
        assertNear(24_100, player { currentPosition })
        assertEquals(19_900, lastFrameMs)
        // Ended with the audio, the readout still stops at the video's length.
        awaitShownPosition("0:20")
        SystemClock.sleep(700)
        compose.onNodeWithContentDescription("Position 0:20").assertExists()
        compose.onNodeWithContentDescription("Position 0:24").assertDoesNotExist()
        assertEquals(
            "0:20 of 0:20",
            "20 seconds of 20 seconds",
            compose.onNodeWithContentDescription("Seek").fetchSemanticsNode().config[SemanticsProperties.StateDescription],
        )
        assertShownDuration()
        assertFinishedIsSaved()

        setPlaying(false)
        // Seeking cannot go past 20 s, so the extra audio is reachable only by playing into it.
        listOf(18_500L to 18_500L, 20_000L to 19_999L, 22_000L to 19_999L).forEach { (target, reached) ->
            assertPausedSeek(target, reached)
        }
        setPlaying(true)
        await("the audio plays on from a seek to the end") { currentPosition > 21_500 && playbackState == Player.STATE_READY }
        assertEquals(19_900, lastFrameMs)
        await("ended again") { playbackState == Player.STATE_ENDED }
        assertNear(24_100, player { currentPosition })
        assertNull(player { playerError })
    }

    private fun assertPausedSeek(target: Long, reached: Long) {
        seek(5_000)
        await("away from the end") { playbackState == Player.STATE_READY && currentPosition == 5_000L }
        seek(target)
        await("paused at $reached after seeking to $target") {
            playbackState == Player.STATE_READY && currentPosition == reached
        }
        SystemClock.sleep(700)
        assertEquals(reached, player { currentPosition })
        assertEquals(Player.STATE_READY, player { playbackState })
        assertEquals(20_000L, player { duration })
    }

    /**
     * The length label; at the end the position reads the same, so that node is left out. The
     * screen reads the length from the player every 250 ms, so it can follow a ready player.
     */
    private fun assertShownDuration() {
        val positions = androidx.compose.ui.test.hasContentDescription("Position ", substring = true)
        val length = androidx.compose.ui.test.hasText("0:20") and !positions
        compose.waitUntil(5_000) { compose.onAllNodes(length).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(length).assertIsDisplayed()
    }

    private fun awaitShownPosition(clock: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Position $clock"))
            .fetchSemanticsNodes().isNotEmpty()
    }

    /** The screen saves the end, against the video's 20 s; the core stores that as the start. */
    private fun assertFinishedIsSaved() {
        compose.waitUntil(10_000) { saved.lastOrNull()?.let { it.first in 19_600L..20_000L } == true }
        assertTrue("saved $saved", saved.all { it.second == 20_000L && it.first in 0L..20_000L })
    }

    private data class Audio(val file: String, val rate: Int)

    private fun copy(name: String, target: String = name): String {
        val file = File(context.cacheDir, target)
        instrumentation.context.assets.open("playback/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
        fixtures += file
        return file.absolutePath
    }

    private fun open(audio: Audio, switched: Boolean) {
        val original = if (switched) copy("lang_original_44k_20s.m4a", "dub-original.m4a") else copy(audio.file)
        val extra = if (switched) copy(audio.file) else copy("lang_opus_20s.webm")
        val asset = LocalPlaybackAsset(
            videoPath = copy("lang_video_20s.mp4"),
            audioPath = original,
            title = "Dub length fixture",
            itemId = "item-1",
            storedAudio = StoredAudioLanguages("en", "English", listOf(LocalExtraAudioTrack("x", extra, "fr", "French"))),
        )
        val token = SessionToken(context, ComponentName(context, PlaybackSessionService::class.java))
        observer = MediaController.Builder(context, token).buildAsync().get(10, TimeUnit.SECONDS)
        compose.setContent {
            PortraitPlayerScreen(
                asset = asset,
                settings = AppSettingsSnapshot(),
                onUpdateSettings = {},
                positionGatewayFactory = { RecordingGateway },
                onBack = {},
            )
        }
        awaitRate(if (switched) OriginalRate else audio.rate)
        onMain {
            requireNotNull(servicePlayer).setVideoFrameMetadataListener(
                VideoFrameMetadataListener { presentationTimeUs, _, _, _ -> lastFrameMs = presentationTimeUs / 1_000 },
            )
        }
        if (switched) {
            compose.tapAudioControl("English")
            compose.onNodeWithContentDescription("Audio: French").assertIsDisplayed()
            awaitRate(audio.rate)
        }
    }

    private fun awaitRate(rate: Int) =
        await("audio at $rate Hz") { playbackState == Player.STATE_READY && audioFormat?.sampleRate == rate }

    private fun seek(positionMs: Long) = onMain { requireNotNull(servicePlayer).seekTo(positionMs) }

    private fun setPlaying(play: Boolean) = onMain { requireNotNull(servicePlayer).playWhenReady = play }

    private fun assertNear(expected: Long, actual: Long) =
        assertTrue("expected about $expected, was $actual", actual in expected - 400..expected + 400)

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync { block() }

    private fun <T> player(read: ExoPlayer.() -> T): T {
        var value: T? = null
        onMain { value = requireNotNull(servicePlayer).read() }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    private fun await(what: String, predicate: ExoPlayer.() -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (servicePlayer != null && player(predicate)) return
            compose.waitForIdle()
            SystemClock.sleep(20)
        }
        fail(
            "Timed out waiting for $what: " + player {
                "state=$playbackState playing=$isPlaying position=$currentPosition frame=$lastFrameMs error=$playerError"
            },
        )
    }

    private val RecordingGateway = object : AppPlaybackPositionGateway {
        override fun savePlaybackPosition(itemId: String, positionMs: Long, durationMs: Long?): CoreGatewayResult<Boolean> {
            saved += positionMs to durationMs
            return CoreGatewayResult(value = true, error = null)
        }

        override fun close() = Unit
    }

    private companion object {
        const val OriginalRate = 44_100
        val Short16s = Audio("lang_short_24k_16s.m4a", 24_000)
        val Equal20s = Audio("lang_aac_32k_20s.m4a", 32_000)
        val Equal20sOriginal = Audio("lang_original_44k_20s.m4a", 44_100)
        val Long24s = Audio("lang_long_12k_24s.m4a", 12_000)
    }
}
