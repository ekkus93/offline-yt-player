package com.ekkus.offlineytplayer.ui

import android.content.ComponentName
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.coregateway.AppPlaybackPositionGateway
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.LocalSubtitleTrack
import com.ekkus.offlineytplayer.playback.PlaybackSessionService
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import com.ekkus.offlineytplayer.playback.playingAudioPath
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
 * How long changing the audio language takes in the Player, with every file loaded (ADR 0008).
 * 40 s of 640x360 30 fps H.264 with a keyframe every 5 s and silent audio. The two AAC files have
 * the same format, as a source's dubs do, so they are told apart by the selected track.
 * The thresholds are the emulator's; they are not evidence about a phone. Figures are logged
 * under [Tag].
 */
@RunWith(AndroidJUnit4::class)
class AudioSwitchTimingInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = mutableListOf<File>()
    private var observer: MediaController? = null

    @Volatile private var servicePlayer: ExoPlayer? = null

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

    /** What the service player reported since the last [reset]. */
    private class Events : AnalyticsListener, Player.Listener, VideoFrameMetadataListener {
        @Volatile var audioStartedAt = 0L
        @Volatile var reloads = 0
        @Volatile var firstFrames = 0
        val frames = CopyOnWriteArrayList<Long>()

        /** How long each audio decoder took to start, and what it decodes. */
        val decoderStarts = CopyOnWriteArrayList<String>()

        /** When the Audio control's handler had told the player to switch. */
        @Volatile var toldAt = 0L

        fun reset() { toldAt = 0; audioStartedAt = 0; reloads = 0; firstFrames = 0; frames.clear() }

        override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
            decoderStarts += "$decoderName:$initializationDurationMs"
        }

        override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
            if (audioStartedAt == 0L) audioStartedAt = SystemClock.elapsedRealtime()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { reloads++ }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) reloads++
        }

        override fun onRenderedFirstFrame() { firstFrames++ }

        override fun onVideoFrameAboutToBeRendered(presentationTimeUs: Long, releaseTimeNs: Long, format: Format, mediaFormat: android.media.MediaFormat?) {
            frames += releaseTimeNs / 1_000_000
        }

        /** The longest gap between two frames sent to the screen, counting the last one before. */
        fun longestHoldMs(): Long = frames.sorted().zipWithNext { a, b -> b - a }.maxOrNull() ?: Long.MAX_VALUE
    }

    private val events = Events()

    @Test
    fun switchingBetweenSameCodecFilesSelectsATrackInTime() = measure(Aac, MimeTypes.AUDIO_AAC)

    /**
     * Changing codec starts a new audio decoder each time. On the emulator the new audio then
     * takes about 0.4 to 0.8 s and the 95% threshold is usually missed, so
     * while playing only the medians are held to it. Loading the video again was slower still.
     */
    @Test
    fun switchingBetweenAacAndOpusSelectsATrack() = measure(Opus48, MimeTypes.AUDIO_OPUS, newDecoderEachTime = true)

    private fun measure(extraFile: String, extraMime: String, newDecoderEachTime: Boolean = false) {
        val asset = asset(extraFile)
        open(asset)
        var french = false
        fun switchOnce() {
            val shown = if (french) "French" else "English"
            french = !french
            compose.onNodeWithContentDescription("Audio: $shown").performClick()
        }
        fun wanted() = if (french) asset.storedAudio.extraTracks[0].path else asset.audioPath
        // One warm-up switch each way, so the first decoder start is not in the figures.
        repeat(2) {
            switchOnce()
            await("warm-up") { playingAudioPath() == wanted() && isPlaying }
        }
        val pssBefore = pssKb()
        var pssAfter20 = 0
        val audio = mutableListOf<Long>()
        val hold = mutableListOf<Long>()
        // The same from before the test's tap, which includes the test tool waiting to tap.
        val fromTap = mutableListOf<Long>()
        repeat(Switches) { index ->
            if (player { currentPosition } > 28_000) seekAndSettle(2_000)
            events.reset()
            SystemClock.sleep(400)
            val before = player { currentPosition }
            val clickedAt = SystemClock.elapsedRealtime()
            switchOnce()
            await("switch $index") {
                playingAudioPath() == wanted() && playbackState == Player.STATE_READY && events.audioStartedAt > 0
            }
            val after = player { currentPosition }
            val elapsed = SystemClock.elapsedRealtime() - clickedAt
            SystemClock.sleep(600)
            audio += events.audioStartedAt - events.toldAt
            fromTap += events.audioStartedAt - clickedAt
            hold += events.longestHoldMs()
            assertTrue("switch $index went back from $before to $after", after >= before)
            assertTrue("switch $index jumped from $before to $after in $elapsed ms", after - before <= (elapsed * Speed).toLong() + 100)
            assertKept(index, playing = true)
            if (index == 19) pssAfter20 = pssKb()
        }
        report("PLAYING audio start", audio)
        report("PLAYING audio start, from the test's tap", fromTap)
        report("PLAYING picture hold", hold)
        Log.i(Tag, "DECODER starts while playing: ${events.decoderStarts}")
        Log.i(Tag, "MEMORY PSS KB before=$pssBefore after20=$pssAfter20 after40=${pssKb()}")

        compose.onNodeWithContentDescription("Play/Pause").performClick()
        await("paused") { !playWhenReady }
        val ready = mutableListOf<Long>()
        fun mimeOf(extra: Boolean) = if (extra) extraMime else MimeTypes.AUDIO_AAC
        repeat(Switches) { index ->
            val from = 2_000L + index * 733L % 30_000L
            seekAndSettle(from)
            events.reset()
            switchOnce()
            await("paused switch $index") { playingAudioPath() == wanted() && audioFormat?.sampleMimeType == mimeOf(french) && playbackState == Player.STATE_READY }
            ready += SystemClock.elapsedRealtime() - events.toldAt
            SystemClock.sleep(200)
            assertEquals("paused switch $index moved", from, player { currentPosition })
            assertKept(index, playing = false)
        }
        report("PAUSED ready", ready)

        if (newDecoderEachTime) {
            assertTrue("median audio start ${median(audio)} ms", median(audio) <= AudioThresholdMs)
            assertTrue("median picture hold ${median(hold)} ms", median(hold) <= HoldThresholdMs)
        } else {
            assertWithin("audio start", audio, AudioThresholdMs)
            assertWithin("picture hold", hold, HoldThresholdMs)
        }
        assertWithin("paused ready", ready, AudioThresholdMs)
        assertTrue("PSS grew from $pssBefore to $pssAfter20 KB", pssAfter20 - pssBefore <= 15 * 1024)
        assertNull(player { playerError })
    }

    /**
     * Opening with two files loaded against opening with one. The two alternate so that a busy
     * host weighs on both.
     */
    @Test
    fun openingWithEveryFileLoadedIsNotNoticeablySlower() {
        val merged = asset(Aac)
        val single = merged.copy(storedAudio = StoredAudioLanguages("en", "English"))
        var shown by mutableStateOf<LocalPlaybackAsset?>(null)
        connectObserver()
        compose.setContent { shown?.let { Screen(it) } }
        val times = mapOf(single to mutableListOf<Long>(), merged to mutableListOf())
        repeat(Opens + 1) { round ->
            listOf(single, merged).forEach { asset ->
                events.reset()
                val from = SystemClock.elapsedRealtime()
                instrumentation.runOnMainSync { shown = asset }
                await("playing") { events.firstFrames > 0 && isPlaying }
                // The first round also pays for starting the service and the decoders.
                if (round > 0) times.getValue(asset) += SystemClock.elapsedRealtime() - from
                instrumentation.runOnMainSync { shown = null }
                compose.waitForIdle()
                instrumentation.runOnMainSync {
                    requireNotNull(servicePlayer).stop()
                    requireNotNull(servicePlayer).clearMediaItems()
                }
                await("stopped") { playbackState == Player.STATE_IDLE }
            }
        }
        val one = times.getValue(single)
        val both = times.getValue(merged)
        report("OPEN one file", one)
        report("OPEN two files", both)
        assertTrue("opening: one=${median(one)} two=${median(both)}", median(both) - median(one) <= 300 && median(both) <= median(one) * 1.3)
    }

    private fun assertKept(index: Int, playing: Boolean) {
        assertEquals("switch $index reloaded", 0, events.reloads)
        assertEquals("switch $index drew a new first frame", 0, events.firstFrames)
        assertEquals(playing, player { playWhenReady })
        assertEquals(Speed, player { playbackParameters.speed }, 0.001f)
        assertEquals("fr", player { currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected }?.getTrackFormat(0)?.language })
    }

    private fun assertWithin(what: String, values: List<Long>, limit: Long) =
        assertTrue("$what: ${values.count { it > limit }} of ${values.size} over $limit ms: $values", values.count { it <= limit } >= values.size * 95 / 100)

    private fun median(values: List<Long>) = values.sorted()[values.size / 2]

    private fun report(what: String, values: List<Long>) =
        Log.i(Tag, "$what ms: median=${median(values)} worst=${values.max()} n=${values.size} all=$values")

    private fun pssKb(): Int {
        Runtime.getRuntime().gc()
        SystemClock.sleep(500)
        return Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss
    }

    private fun copy(name: String, target: String = name): String {
        val file = File(context.cacheDir, target)
        instrumentation.context.assets.open("playback/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
        fixtures += file
        return file.absolutePath
    }

    private fun asset(extraFile: String): LocalPlaybackAsset {
        val subtitles = File(context.cacheDir, "timing-fr.vtt").apply {
            writeText("WEBVTT\n\n00:00:00.000 --> 00:00:40.000\ntiming\n")
            fixtures += this
        }
        return LocalPlaybackAsset(
            videoPath = copy("lang_video_360p_40s.mp4"),
            audioPath = copy("lang_aac_44k_40s.m4a"),
            title = "Timing fixture",
            itemId = "item-1",
            subtitleTracks = listOf(LocalSubtitleTrack(subtitles.absolutePath, "fr", "French", MimeTypes.TEXT_VTT)),
            storedAudio = StoredAudioLanguages("en", "English", listOf(LocalExtraAudioTrack("fr", copy(extraFile, "timing-dub-" + extraFile), "fr", "French"))),
        )
    }

    @androidx.compose.runtime.Composable
    private fun Screen(asset: LocalPlaybackAsset) {
        PortraitPlayerScreen(
            asset = asset,
            settings = AppSettingsSnapshot(playbackSpeed = Speed),
            onUpdateSettings = {},
            positionGatewayFactory = { NoSaving },
            onAudioLanguageSelected = { _, _ -> events.toldAt = SystemClock.elapsedRealtime() },
            onBack = {},
        )
    }

    private fun connectObserver() {
        val token = SessionToken(context, ComponentName(context, PlaybackSessionService::class.java))
        observer = MediaController.Builder(context, token).buildAsync().get(10, TimeUnit.SECONDS)
        instrumentation.runOnMainSync {
            val player = requireNotNull(servicePlayer)
            player.addListener(events)
            player.addAnalyticsListener(events)
            player.setVideoFrameMetadataListener(events)
        }
    }

    private fun open(asset: LocalPlaybackAsset) {
        connectObserver()
        compose.setContent { Screen(asset) }
        await("playing the original") {
            isPlaying && audioFormat?.sampleRate == 44_100 && playingAudioPath() == asset.audioPath
        }
    }

    private fun seekAndSettle(positionMs: Long) {
        instrumentation.runOnMainSync { requireNotNull(servicePlayer).seekTo(positionMs) }
        await("at $positionMs") {
            playbackState == Player.STATE_READY && (if (playWhenReady) currentPosition >= positionMs + 200 else currentPosition == positionMs)
        }
        SystemClock.sleep(200)
    }

    private fun <T> player(read: ExoPlayer.() -> T): T {
        var value: T? = null
        instrumentation.runOnMainSync { value = requireNotNull(servicePlayer).read() }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    private fun await(what: String, predicate: ExoPlayer.() -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (servicePlayer != null && player(predicate)) return
            compose.waitForIdle()
            SystemClock.sleep(10)
        }
        // Waiting for idle can take longer than the whole timeout on a busy host.
        if (servicePlayer != null && player(predicate)) return
        fail(
            "Timed out waiting for $what: " + player {
                "state=$playbackState playing=$isPlaying position=$currentPosition rate=${audioFormat?.sampleRate} " +
                    "audio=${playingAudioPath()} error=$playerError"
            },
        )
    }

    private object NoSaving : AppPlaybackPositionGateway {
        override fun savePlaybackPosition(itemId: String, positionMs: Long, durationMs: Long?) =
            CoreGatewayResult(value = true, error = null)

        override fun close() = Unit
    }

    private companion object {
        const val Tag = "AudioSwitchTiming"
        const val Aac = "lang_aac_44k_40s.m4a"
        const val Opus48 = "lang_opus_40s.webm"
        const val Speed = 1.25f
        const val Switches = 40
        const val Opens = 8
        const val AudioThresholdMs = 500L
        const val HoldThresholdMs = 500L
    }
}
