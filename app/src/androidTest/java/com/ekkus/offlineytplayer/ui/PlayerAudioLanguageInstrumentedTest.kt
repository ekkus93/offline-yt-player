package com.ekkus.offlineytplayer.ui

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.common.C
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.media3.common.Timeline
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.core.FfiSelectedAudioTrackResult
import com.ekkus.offlineytplayer.coregateway.AppAudioSelectionGateway
import com.ekkus.offlineytplayer.coregateway.AppPlaybackPositionGateway
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiAudioSelectionGateway
import com.ekkus.offlineytplayer.playback.AudioLanguagePolicy
import com.ekkus.offlineytplayer.playback.AudioTrackKey
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.LocalPlaybackPolicy
import com.ekkus.offlineytplayer.playback.LocalSubtitleTrack
import com.ekkus.offlineytplayer.playback.PlaybackSessionService
import com.ekkus.offlineytplayer.playback.playingAudioPath
import com.ekkus.offlineytplayer.playback.stopPlaybackServiceIfRunning
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * Switching between stored audio-language files in the Player (ADR 0008): every good file is
 * loaded together and a switch selects a track; reloading is the fallback. The fixtures are silent
 * files told apart by sample rate, so the decoder's input format proves which file is playing. The
 * video's only keyframes are at 0 and 10 s, so a seek that snapped to one would be seconds out.
 * Measurements are logged under [Tag].
 */
@RunWith(AndroidJUnit4::class)
class PlayerAudioLanguageInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = mutableListOf<File>()

    @Volatile
    private var servicePlayer: ExoPlayer? = null
    private var observer: MediaController? = null
    private val hooked = CopyOnWriteArrayList<Pair<String, AudioTrackKey>>()

    // Outer rule: the service and its player are process-wide, so each test starts a fresh one.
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

    private lateinit var hostView: View

    @Test
    fun controlListsEveryLanguageAndChoosingOnePlaysThatFile() {
        val asset = asset()
        show(asset)
        awaitLanguage(Original)
        val french = asset.storedAudio.extraTracks[0]
        val german = asset.storedAudio.extraTracks[1]

        compose.onNodeWithContentDescription("Audio: English").assertIsEnabled().performClick()
        compose.onNodeWithContentDescription("Audio: French").assertIsDisplayed()
        awaitLanguage(Track(french.path, 32_000, MimeTypes.AUDIO_AAC))

        compose.onNodeWithContentDescription("Audio: French").performClick()
        compose.onNodeWithContentDescription("Audio: German").assertIsDisplayed()
        // AAC original, Opus in WebM for this one: different containers and codecs still merge.
        awaitLanguage(Track(german.path, 48_000, MimeTypes.AUDIO_OPUS))
        val before = player { currentPosition }
        await("Opus extra advances") { currentPosition > before + 500 }

        compose.onNodeWithContentDescription("Audio: German").performClick()
        compose.onNodeWithContentDescription("Audio: English").assertIsDisplayed()
        awaitLanguage(Original)
        assertEquals(
            listOf(
                "item-1" to AudioTrackKey.Extra("fr"),
                "item-1" to AudioTrackKey.Extra("de"),
                "item-1" to AudioTrackKey.Original,
            ),
            hooked.toList(),
        )
    }

    @Test
    fun switchingWhilePlayingKeepsPositionSpeedSubtitlesAndTheSession() {
        val asset = asset(subtitles = true)
        show(asset, AppSettingsSnapshot(playbackSpeed = 1.5f))
        awaitLanguage(Original)
        compose.onNodeWithContentDescription("Subtitles: English").performClick()
        compose.onNodeWithContentDescription("Subtitles: French").assertIsDisplayed()
        await("French subtitles") { selectedTextLanguage() == "fr" }
        val sessionPlayer = servicePlayer
        val recorder = Recorder()
        onMain { requireNotNull(servicePlayer).addListener(recorder) }
        val shutter = ShutterWatcher(shutterView())

        listOf(3_000L to "French", 7_500L to "German", 13_700L to "English").forEach { (from, to) ->
            onMain { requireNotNull(servicePlayer).seekTo(from) }
            await("seek to $from") { playbackState == Player.STATE_READY && isPlaying && currentPosition >= from }
            SystemClock.sleep(700)
            recorder.reset()
            shutter.reset()
            val current = listOf("English", "French", "German")
            val shown = current[(current.indexOf(to) + current.size - 1) % current.size]
            var before = 0L
            onMain { before = requireNotNull(servicePlayer).currentPosition }
            val clickedAt = SystemClock.elapsedRealtime()
            compose.onNodeWithContentDescription("Audio: $shown").performClick()
            compose.onNodeWithContentDescription("Audio: $to").assertIsDisplayed()
            await("playing $to") { playingAudioPath() == pathOf(asset, to) && playbackState == Player.STATE_READY && isPlaying }
            val now = player { currentPosition }
            val elapsed = SystemClock.elapsedRealtime() - clickedAt
            assertTrue("position went from $before to $now in $elapsed ms", now >= before && now - before <= elapsed * 3 / 2 + 100)
            assertEquals("the item was loaded again", 0, recorder.reloads)
            assertEquals("the video started over", 0, recorder.firstFrames)
            val after = player { currentPosition }
            await("advancing after $to") { currentPosition > after + 300 }
            assertEquals(1.5f, player { playbackParameters.speed }, 0.001f)
            await("subtitles after $to") { selectedTextLanguage() == "fr" }
            compose.onNodeWithContentDescription("Subtitles: French").assertIsDisplayed()
            compose.onNodeWithContentDescription("Speed 1.5×").assertIsDisplayed()
            assertEquals("the video flashed to the shutter", 0, shutter.visibleFrames)
        }
        shutter.stop()
        assertTrue("the service rebuilt its player", sessionPlayer === servicePlayer)
        assertNull(player { playerError })
        val notifications = context.getSystemService(NotificationManager::class.java)
        await("media notification") {
            notifications.activeNotifications.any { it.notification.extras.getCharSequence("android.title")?.toString() == "Language fixture" }
        }
    }

    @Test
    fun switchingWhilePausedStaysPausedAtTheSamePosition() {
        val asset = asset(subtitles = true)
        show(asset)
        awaitLanguage(Original)
        compose.onNodeWithContentDescription("Play/Pause").performClick()
        await("paused") { !playWhenReady }
        // Subtitles off must also survive the switches.
        compose.onNodeWithContentDescription("Subtitles: English").performClick()
        compose.onNodeWithContentDescription("Subtitles: French").performClick()
        compose.onNodeWithContentDescription("Subtitles: Off").assertIsDisplayed()
        val frames = FrameRecorder()
        onMain { requireNotNull(servicePlayer).setVideoFrameMetadataListener(frames) }
        val recorder = Recorder()
        onMain { requireNotNull(servicePlayer).addListener(recorder) }

        var shown = "English"
        listOf(2_345L to "French", 9_876L to "German", 10_050L to "English", 15_555L to "French", 19_200L to "German").forEach { (from, to) ->
            onMain { requireNotNull(servicePlayer).seekTo(from) }
            await("seek to $from") { playbackState == Player.STATE_READY && currentPosition == from }
            SystemClock.sleep(500)
            recorder.reset()
            frames.reset()
            val clickedAt = SystemClock.elapsedRealtime()
            compose.onNodeWithContentDescription("Audio: $shown").performClick()
            shown = to
            compose.onNodeWithContentDescription("Audio: $to").assertIsDisplayed()
            await("ready in $to") { playingAudioPath() == pathOf(asset, to) && playbackState == Player.STATE_READY }
            SystemClock.sleep(500)
            val position = player { currentPosition }
            assertEquals(from, position)
            assertTrue("switching must not start playback", !player { playWhenReady } && !player { isPlaying })
            assertTrue(player { C.TRACK_TYPE_TEXT in trackSelectionParameters.disabledTrackTypes })
            compose.onNodeWithContentDescription("Subtitles: Off").assertIsDisplayed()
            assertEquals("the item was loaded again", 0, recorder.reloads)
            assertEquals("the video started over", 0, recorder.firstFrames)
        }
    }

    @Test
    fun theChosenLanguageAndPositionSurviveRecreation() {
        val asset = asset()
        val restoration = StateRestorationTester(compose)
        connectObserver()
        restoration.setContent { Screen(asset, AppSettingsSnapshot()) }
        awaitLanguage(Original)
        compose.onNodeWithContentDescription("Audio: English").performClick()
        awaitLanguage(Track(asset.storedAudio.extraTracks[0].path, 32_000, MimeTypes.AUDIO_AAC))
        compose.onNodeWithContentDescription("Play/Pause").performClick()
        await("paused") { !playWhenReady }
        onMain { requireNotNull(servicePlayer).seekTo(6_000L) }
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasContentDescription("Position 0:06")).fetchSemanticsNodes().isNotEmpty()
        }
        // Put the original audio back behind the screen's back, so a retained session cannot pass
        // for a restored choice. The position stays, because the screen may read it before saving.
        onMain { requireNotNull(servicePlayer).setMediaItem(LocalPlaybackPolicy.mediaItemFor(asset), 6_000L) }

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithContentDescription("Audio: French").assertIsDisplayed()
        awaitLanguage(Track(asset.storedAudio.extraTracks[0].path, 32_000, MimeTypes.AUDIO_AAC))
        assertEquals(6_000L, player { currentPosition })
        assertTrue(!player { playWhenReady })
    }

    /** A source may use the ids the screens once reserved for their own rows (ADR 0008). */
    @Test
    fun extrasCalledOriginalAndNoteSwitchSurviveRecreationAndAreSavedAsThemselves() {
        val asset = asset(
            extras = listOf(
                extra("original", "lang_aac_32k_20s.m4a", "fr", "French"),
                extra("library-audio-note", "lang_opus_20s.webm", "de", "German"),
            ),
        )
        val french = Track(asset.storedAudio.extraTracks[0].path, 32_000, MimeTypes.AUDIO_AAC)
        val german = Track(asset.storedAudio.extraTracks[1].path, 48_000, MimeTypes.AUDIO_OPUS)
        val restoration = StateRestorationTester(compose)
        connectObserver()
        restoration.setContent { Screen(asset, AppSettingsSnapshot()) }
        awaitLanguage(Original)

        compose.onNodeWithContentDescription("Audio: English").performClick()
        awaitLanguage(french)
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("Audio: French").assertIsDisplayed()
        // The restored screen's controls wait for its player, which first checks the language files.
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasContentDescription("Audio: French") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Audio: French").performClick()
        awaitLanguage(german)
        compose.onNodeWithContentDescription("Audio: German").performClick()
        awaitLanguage(Original)

        assertEquals(
            listOf(
                "item-1" to AudioTrackKey.Extra("original"),
                "item-1" to AudioTrackKey.Extra("library-audio-note"),
                "item-1" to AudioTrackKey.Original,
            ),
            hooked.toList(),
        )
    }

    @Test
    fun theRememberedLanguageIsUsedWhenThePlayerOpens() {
        val asset = asset()
        show(asset, remembered = "de")
        compose.onNodeWithContentDescription("Audio: German").assertIsDisplayed()
        awaitLanguage(Track(asset.storedAudio.extraTracks[1].path, 48_000, MimeTypes.AUDIO_OPUS))
    }

    @Test
    fun aDubShorterThanTheVideoLetsTheVideoPlayToItsEnd() {
        val asset = asset(extras = listOf(extra("short", "lang_short_22k_8s.m4a", "es", "Spanish")))
        show(asset)
        awaitLanguage(Original)
        val short = Track(asset.storedAudio.extraTracks[0].path, 22_050, MimeTypes.AUDIO_AAC)
        onMain { requireNotNull(servicePlayer).seekTo(5_000L) }
        compose.onNodeWithContentDescription("Audio: English").performClick()
        awaitLanguage(short)
        // Run past the 8 s end of the dub: the video must carry on without it.
        await("past the dub's end", 15_000) { currentPosition > 10_000 }
        assertNull(player { playerError })

        // Switching into the dub's missing part, both ways.
        compose.onNodeWithContentDescription("Audio: Spanish").performClick()
        awaitLanguage(Original)
        onMain { requireNotNull(servicePlayer).seekTo(15_000L) }
        await("at 15 s") { playbackState == Player.STATE_READY && currentPosition >= 15_000 }
        compose.onNodeWithContentDescription("Audio: English").performClick()
        await("reloaded past the dub's end") {
            playingAudioPath() == short.path && playbackState == Player.STATE_READY && currentPosition >= 15_000
        }
        val started = SystemClock.elapsedRealtime()
        val from = player { currentPosition }
        await("video ends", 15_000) { playbackState == Player.STATE_ENDED }
        Log.i(Tag, "SHORT dub: switched at 15 s, ended at position=${player { currentPosition }} duration=${player { duration }} after ${SystemClock.elapsedRealtime() - started}ms from $from")
        assertNull(player { playerError })
        assertTrue(abs(player { currentPosition } - 20_000L) < 500)
    }

    @Test
    fun aDubLongerThanTheVideoSwitchesNearTheEndAndEnds() {
        val asset = asset(extras = listOf(extra("long", "lang_long_16k_30s.m4a", "it", "Italian")))
        show(asset)
        awaitLanguage(Original)
        onMain { requireNotNull(servicePlayer).seekTo(17_000L) }
        await("at 17 s") { playbackState == Player.STATE_READY && currentPosition >= 17_000 }
        compose.onNodeWithContentDescription("Audio: English").performClick()
        await("long dub") {
            playingAudioPath() == asset.storedAudio.extraTracks[0].path && playbackState == Player.STATE_READY && audioFormat?.sampleRate == 16_000
        }
        val duration = player { duration }
        val started = SystemClock.elapsedRealtime()
        await("ends", 20_000) { playbackState == Player.STATE_ENDED }
        Log.i(Tag, "LONG dub: duration=$duration endedPosition=${player { currentPosition }} durationAtEnd=${player { duration }} took=${SystemClock.elapsedRealtime() - started}ms")
        assertNull(player { playerError })
        assertEquals("the video sets the duration", 20_000L, duration)
    }

    @Test
    fun aMissingLanguageFileIsLeftOutAndTheVideoStillOpens() = assertLeftOut(
        LocalExtraAudioTrack("gone", File(context.cacheDir, "lang-gone.m4a").absolutePath, "es", "Spanish"),
    )

    @Test
    fun anEmptyLanguageFileIsLeftOutAndTheVideoStillOpens() {
        val empty = File(context.cacheDir, "lang-empty.m4a").apply { writeText(""); fixtures += this }
        assertLeftOut(LocalExtraAudioTrack("empty", empty.absolutePath, "es", "Spanish"))
    }

    @Test
    fun aLanguageFileThatIsNotAudioIsLeftOutAndTheVideoStillOpens() {
        val corrupt = File(context.cacheDir, "lang-corrupt.m4a").apply { writeText("not audio"); fixtures += this }
        assertLeftOut(LocalExtraAudioTrack("bad", corrupt.absolutePath, "es", "Spanish"))
    }

    /** The bad language is the remembered one, so the video has to open in the original. */
    private fun assertLeftOut(broken: LocalExtraAudioTrack) {
        val good = extra("fr", "lang_aac_32k_20s.m4a", "fr", "French")
        val asset = asset(extras = listOf(broken, good))
        show(asset, remembered = broken.trackId)
        awaitLanguage(Original)
        assertEquals(listOf(asset.audioPath, good.path), player { mergedPaths() })
        await("playing") { isPlaying }

        compose.onNodeWithContentDescription("Audio: English").performClick()
        compose.onNodeWithContentDescription("Audio: French").assertIsDisplayed()
        awaitLanguage(Track(good.path, 32_000, MimeTypes.AUDIO_AAC))
        compose.onNodeWithContentDescription("Audio: French").performClick()
        awaitLanguage(Original)
        assertNull(player { playerError })
        assertEquals(listOf("item-1" to AudioTrackKey.Extra("fr"), "item-1" to AudioTrackKey.Original), hooked.toList())
    }

    @Test
    fun aVideoWhoseOnlyExtraFileIsBadPlaysWithTheControlDisabled() {
        show(asset(extras = listOf(LocalExtraAudioTrack("gone", File(context.cacheDir, "lang-gone.m4a").absolutePath, "es", "Spanish"))))
        awaitLanguage(Original)
        await("playing") { isPlaying }
        assertFalse(player { isMerged() })
        compose.onNodeWithContentDescription("Audio: English").assertIsNotEnabled()
    }

    /** Its header reads as audio, so it is loaded; reading it fails only once it is selected. */
    @Test
    fun aLanguageFileCutShortFallsBackToTheOriginalWhenSelected() {
        val whole = File(copy("lang_aac_44k_40s.m4a"))
        val cut = File(context.cacheDir, "lang-cut.m4a").apply {
            writeBytes(whole.readBytes().copyOf((whole.length() * 2 / 5).toInt()))
            fixtures += this
        }
        val asset = asset(extras = listOf(LocalExtraAudioTrack("cut", cut.absolutePath, "es", "Spanish"), extra("de", "lang_opus_20s.webm", "de", "German")))
        show(asset)
        awaitLanguage(Original)
        compose.onNodeWithContentDescription("Play/Pause").performClick()
        await("paused") { !playWhenReady }
        onMain { requireNotNull(servicePlayer).seekTo(18_000L) }
        await("at 18 s") { playbackState == Player.STATE_READY && currentPosition == 18_000L }

        compose.onNodeWithContentDescription("Audio: English").performClick()

        compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription("Audio: English")).fetchSemanticsNodes().isNotEmpty() }
        awaitLanguage(Original)
        assertEquals(18_000L, player { currentPosition })
        assertTrue(!player { playWhenReady })
        assertNull(player { playerError })
        assertFalse(player { isMerged() })
        // The failed language is gone for this viewing, and the others reload.
        compose.onNodeWithContentDescription("Audio: English").performClick()
        compose.onNodeWithContentDescription("Audio: German").assertIsDisplayed()
        awaitLanguage(Track(asset.storedAudio.extraTracks[1].path, 48_000, MimeTypes.AUDIO_OPUS))
        assertEquals(18_000L, player { currentPosition })
    }

    @Test
    fun aFileRemovedWhileTheVideoIsOpenIsSkippedAtTheNextSwitch() {
        val asset = asset()
        show(asset)
        awaitLanguage(Original)
        assertTrue(File(asset.storedAudio.extraTracks[0].path).delete())

        compose.onNodeWithContentDescription("Audio: English").performClick()

        compose.onNodeWithContentDescription("Audio: German").assertIsDisplayed()
        awaitLanguage(Track(asset.storedAudio.extraTracks[1].path, 48_000, MimeTypes.AUDIO_OPUS))
        compose.onNodeWithContentDescription("Audio: German").performClick()
        awaitLanguage(Original)
        assertNull(player { playerError })
    }

    @Test
    fun moreThanEightAudioFilesSwitchByReloading() {
        val french = File(copy("lang_aac_32k_20s.m4a"))
        val extras = (1..8).map { number ->
            val file = File(context.cacheDir, "lang-many-$number.m4a").also { french.copyTo(it, overwrite = true); fixtures += it }
            LocalExtraAudioTrack("x$number", file.absolutePath, "fr", "French $number")
        }
        val asset = asset(extras = extras)
        connectObserver()
        compose.setContent { Screen(asset, AppSettingsSnapshot()) }
        awaitLanguage(Original)
        assertFalse(player { isMerged() })
        val recorder = Recorder()
        onMain { requireNotNull(servicePlayer).addListener(recorder) }
        val shutter = ShutterWatcher(shutterView())

        compose.onNodeWithContentDescription("Audio: English").performClick()

        awaitLanguage(Track(extras[0].path, 32_000, MimeTypes.AUDIO_AAC))
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Switching audio…")).fetchSemanticsNodes().isEmpty() }
        assertTrue(recorder.reloads > 0)
        assertEquals("the video flashed to the shutter", 0, shutter.visibleFrames)
        shutter.stop()
    }

    /** A file with two audio tracks cannot be mapped to one language. */
    @Test
    fun tracksThatDoNotMatchTheFilesFallBackToOneFile() {
        val asset = asset(extras = listOf(extra("two", "multi_audio_2s.mp4", "es", "Spanish")))
        show(asset)
        await("the original alone") {
            !isMerged() && playingAudioPath() == asset.audioPath && audioFormat?.sampleRate == 44_100 && isPlaying
        }
        assertNull(player { playerError })
    }

    @Test
    fun theTrackGroupsNameTheirFilesInTheServiceAndInAController() {
        show(asset())
        awaitLanguage(Original)
        fun Player.order() = LocalPlaybackPolicy.mergedGroupOrder(
            requireNotNull(currentMediaItem),
            currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.map { it.mediaTrackGroup.id },
        )
        assertEquals(listOf(0, 1, 2), player { order() })
        var seen: List<Int>? = null
        compose.waitUntil(5_000) {
            onMain { seen = requireNotNull(observer).order() }
            seen != null
        }
        assertEquals(listOf(0, 1, 2), seen)
    }

    @Test
    fun anAudioOnlyItemSwitchesLanguageByTrackToo() {
        val asset = LocalPlaybackAsset(
            videoPath = copy("lang_original_44k_20s.m4a"),
            title = "Audio fixture",
            itemId = "item-1",
            audioOnly = true,
            storedAudio = StoredAudioLanguages("en", "English", listOf(extra("fr", "lang_aac_32k_20s.m4a", "fr", "French"))),
        )
        show(asset)
        await("original") { playingAudioPath() == asset.videoPath && audioFormat?.sampleRate == 44_100 && isPlaying }
        assertEquals(20_000L, player { duration })
        val recorder = Recorder()
        onMain { requireNotNull(servicePlayer).addListener(recorder) }

        compose.onNodeWithContentDescription("Audio: English").performClick()
        await("French") { playingAudioPath() == asset.storedAudio.extraTracks[0].path && audioFormat?.sampleRate == 32_000 && isPlaying }
        compose.onNodeWithContentDescription("Audio: French").performClick()
        await("original again") { playingAudioPath() == asset.videoPath && audioFormat?.sampleRate == 44_100 && isPlaying }
        assertEquals(0, recorder.reloads)
        assertNull(player { playerError })
    }

    @Test
    fun theNextVideoDoesNotInheritTheTrackChosenForTheLast() {
        val first = asset()
        val second = first.copy(itemId = "item-2", title = "Second")
        var shown by mutableStateOf(first)
        connectObserver()
        compose.setContent { androidx.compose.runtime.key(shown.itemId) { Screen(shown, AppSettingsSnapshot()) } }
        awaitLanguage(Original)
        compose.onNodeWithContentDescription("Audio: English").performClick()
        awaitLanguage(Track(first.storedAudio.extraTracks[0].path, 32_000, MimeTypes.AUDIO_AAC))

        onMain { shown = second }

        await("the second video in its original") {
            currentMediaItem?.mediaMetadata?.title?.toString() == "Second" && playingAudioPath() == second.audioPath &&
                audioFormat?.sampleRate == 44_100 && isPlaying
        }
    }

    @Test
    fun subtitlesChangingWhileTheVideoIsOpenKeepTheLanguageAndPosition() {
        val asset = asset(subtitles = true)
        var subtitles by mutableStateOf(asset.subtitleTracks)
        connectObserver()
        compose.setContent { Screen(asset, AppSettingsSnapshot(), librarySubtitles = subtitles) }
        awaitLanguage(Original)
        compose.onNodeWithContentDescription("Audio: English").performClick()
        val french = Track(asset.storedAudio.extraTracks[0].path, 32_000, MimeTypes.AUDIO_AAC)
        awaitLanguage(french)
        compose.onNodeWithContentDescription("Play/Pause").performClick()
        await("paused") { !playWhenReady }
        onMain { requireNotNull(servicePlayer).seekTo(6_000L) }
        compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription("Position 0:06")).fetchSemanticsNodes().isNotEmpty() }

        onMain { subtitles = asset.subtitleTracks.take(1) }

        await("French again") {
            playingAudioPath() == french.path && playbackState == Player.STATE_READY && currentPosition == 6_000L &&
                currentTracks.groups.count { it.type == C.TRACK_TYPE_TEXT } == 1
        }
        assertTrue(!player { playWhenReady })
        assertNull(player { playerError })
    }

    /** A reload is named only once it has taken noticeably long. */
    @Test
    fun theSwitchingHintWaitsForASlowSwitch() {
        var switching by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            androidx.compose.material3.Text(if (rememberLastingLongerThan(switching, SwitchingHintDelayMs)) "slow" else "quick")
        }
        fun after(milliseconds: Long, shown: String) {
            compose.mainClock.advanceTimeBy(milliseconds)
            compose.onNodeWithText(shown).assertExists()
        }
        after(0, "quick")
        onMain { switching = true }
        after(250, "quick")
        after(150, "slow")
        onMain { switching = false }
        after(32, "quick")
    }

    @Test
    fun aVideoWithoutExtraLanguagesKeepsTheSingleDisabledControl() {
        show(asset(extras = emptyList()))
        awaitLanguage(Original)
        compose.onNode(hasContentDescription("Audio", substring = true)).assertIsNotEnabled()
        assertTrue(hooked.isEmpty())
    }

    @Test
    fun theSizeOnDeviceCountsTheOriginalWhicheverLanguageIsPlaying() {
        val asset = asset()
        val expected = requireNotNull(playerDetailLine(null, PlayerSeekPolicy.mediaBytesOnDevice(asset)))
        // The player is handed this asset while German plays; a label taken from it would differ.
        val reloaded = AudioLanguagePolicy.assetPlaying(asset, AudioTrackKey.Extra("de"))
        assertNotEquals(expected, playerDetailLine(null, PlayerSeekPolicy.mediaBytesOnDevice(reloaded)))
        show(asset)
        awaitLanguage(Original)

        listOf("English", "French", "German", "English").zipWithNext().forEach { (shown, next) ->
            compose.onNodeWithText(expected, substring = true).assertIsDisplayed()
            compose.onNodeWithContentDescription("Audio: $shown").performClick()
            compose.onNodeWithContentDescription("Audio: $next").assertIsDisplayed()
        }
        compose.onNodeWithText(expected, substring = true).assertIsDisplayed()
    }

    @Test
    fun openingFromTheLibraryPlaysTheRememberedLanguage() {
        val asset = asset()
        showApp(asset, remembered = "de") { RecordingSelectionGateway().open(it) }

        compose.libraryPlay().performClick()

        compose.onNodeWithContentDescription("Audio: German").assertIsDisplayed()
        awaitLanguage(Track(asset.storedAudio.extraTracks[1].path, 48_000, MimeTypes.AUDIO_OPUS))
    }

    @Test
    fun choicesInTheAppAreSavedAndAReopenedVideoUsesTheLastOne() {
        val asset = asset()
        val gateway = RecordingSelectionGateway()
        // The Library state never changes here, as before its next reload.
        showApp(asset) { gateway.open(it) }
        compose.libraryPlay().performClick()
        awaitLanguage(Original)

        compose.onNodeWithContentDescription("Audio: English").performClick()
        compose.onNodeWithContentDescription("Audio: French").performClick()
        compose.onNodeWithContentDescription("Audio: German").performClick()
        compose.onNodeWithContentDescription("Audio: English").performClick()
        compose.waitUntil(10_000) { gateway.saved.size == 4 }
        // The original is stored as no choice.
        assertEquals(listOf("item-1" to "fr", "item-1" to "de", "item-1" to null, "item-1" to "fr"), gateway.saved.toList())
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Back").performClick()
        compose.libraryPlay().performClick()

        compose.onNodeWithContentDescription("Audio: French").assertIsDisplayed()
        awaitLanguage(Track(asset.storedAudio.extraTracks[0].path, 32_000, MimeTypes.AUDIO_AAC))
    }

    @Test
    fun aFailedSaveKeepsPlayingTheChosenLanguageAndStoresNothing() {
        val asset = asset()
        val attempts = CopyOnWriteArrayList<String>()
        showApp(asset) { path ->
            attempts += path
            error("injected save failure")
        }
        compose.libraryPlay().performClick()
        awaitLanguage(Original)

        compose.onNodeWithContentDescription("Audio: English").performClick()

        compose.waitUntil(10_000) { attempts.size == 1 }
        compose.onNodeWithContentDescription("Audio: French").assertIsDisplayed()
        awaitLanguage(Track(asset.storedAudio.extraTracks[0].path, 32_000, MimeTypes.AUDIO_AAC))
        compose.onNodeWithContentDescription("Back").performClick()
        compose.libraryPlay().performClick()
        compose.onNodeWithContentDescription("Audio: English").assertIsDisplayed()
        awaitLanguage(Original)
    }

    /** The real native call, off the main thread as in the app, for an item the database lacks. */
    @Test
    fun theNativeSaveReportsAMissingItemWithoutThrowing() {
        val database = File(context.cacheDir, "audio-selection.sqlite3").also { fixtures += it }

        val result = GeneratedUniffiAudioSelectionGateway.open(database.absolutePath)
            .use { it.saveSelectedAudioTrack("missing", "fr") }

        assertFalse(result.value!!)
        assertEquals("MISSING_ASSET", result.error?.kind)
    }

    private class RecordingSelectionGateway {
        val saved = CopyOnWriteArrayList<Pair<String, String?>>()

        /** The production gateway with only the native call replaced. */
        fun open(databasePath: String): AppAudioSelectionGateway =
            GeneratedUniffiAudioSelectionGateway(databasePath) { _, item, track ->
                saved += item to track
                FfiSelectedAudioTrackResult(saved = true, error = null)
            }
    }

    private fun showApp(
        asset: LocalPlaybackAsset,
        remembered: String? = null,
        gatewayFactory: (String) -> AppAudioSelectionGateway,
    ) {
        val row = LibraryRowModel(
            id = requireNotNull(asset.itemId),
            title = asset.title,
            detail = "720p",
            videoPath = asset.videoPath,
            audioPath = asset.audioPath,
            storedAudio = asset.storedAudio.copy(rememberedTrackId = remembered),
        )
        connectObserver()
        compose.setContent {
            OfflineYTPlayerApp(
                libraryState = LibraryScreenState.Ready(listOf(row)),
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
                audioSelectionGatewayFactory = gatewayFactory,
            )
        }
    }

    private fun pathOf(asset: LocalPlaybackAsset, language: String): String? =
        if (language == "English") asset.audioPath else asset.storedAudio.extraTracks.first { it.displayName == language }.path

    private data class Track(val path: String?, val sampleRate: Int, val mimeType: String)

    private val Original get() = Track(File(context.cacheDir, "lang_original_44k_20s.m4a").absolutePath, 44_100, MimeTypes.AUDIO_AAC)

    private fun copy(name: String): String {
        val file = File(context.cacheDir, name)
        instrumentation.context.assets.open("playback/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
        fixtures += file
        return file.absolutePath
    }

    private fun extra(id: String, file: String, language: String, name: String) =
        LocalExtraAudioTrack(id, copy(file), language, name)

    private fun asset(
        subtitles: Boolean = false,
        extras: List<LocalExtraAudioTrack> = listOf(
            extra("fr", "lang_aac_32k_20s.m4a", "fr", "French"),
            extra("de", "lang_opus_20s.webm", "de", "German"),
        ),
    ): LocalPlaybackAsset {
        fun vtt(name: String) = File(context.cacheDir, name).apply {
            writeText("WEBVTT\n\n00:00:00.000 --> 00:00:20.000\n$name\n")
            fixtures += this
        }.absolutePath
        return LocalPlaybackAsset(
            videoPath = copy("lang_video_20s.mp4"),
            audioPath = copy("lang_original_44k_20s.m4a"),
            title = "Language fixture",
            itemId = "item-1",
            subtitleTracks = if (!subtitles) emptyList() else listOf(
                LocalSubtitleTrack(vtt("lang-en.vtt"), "en", "English", MimeTypes.TEXT_VTT),
                LocalSubtitleTrack(vtt("lang-fr.vtt"), "fr", "French", MimeTypes.TEXT_VTT),
            ),
            storedAudio = StoredAudioLanguages("en", "English", extras),
        )
    }

    @androidx.compose.runtime.Composable
    private fun Screen(
        asset: LocalPlaybackAsset,
        settings: AppSettingsSnapshot,
        remembered: String? = null,
        librarySubtitles: List<LocalSubtitleTrack>? = null,
    ) {
        hostView = LocalView.current
        PortraitPlayerScreen(
            asset = asset,
            settings = settings,
            onUpdateSettings = {},
            positionGatewayFactory = { NoopPositionGateway },
            rememberedAudioLanguageId = remembered?.let(AudioTrackKey::of),
            onAudioLanguageSelected = { item, entry -> hooked += item to entry },
            librarySubtitles = librarySubtitles,
            onBack = {},
        )
    }

    private fun show(asset: LocalPlaybackAsset, settings: AppSettingsSnapshot = AppSettingsSnapshot(), remembered: String? = null) {
        connectObserver()
        compose.setContent { Screen(asset, settings, remembered) }
    }

    private fun connectObserver() {
        val token = SessionToken(context, ComponentName(context, PlaybackSessionService::class.java))
        observer = MediaController.Builder(context, token).buildAsync().get(10, TimeUnit.SECONDS)
    }

    private fun ExoPlayer.isMerged() = currentMediaItem?.let(LocalPlaybackPolicy::isMergedAudio) == true

    private fun ExoPlayer.mergedPaths() = currentMediaItem?.let(LocalPlaybackPolicy::mergedAudioPaths).orEmpty()

    private fun ExoPlayer.selectedTextLanguage(): String? = currentTracks.groups
        .firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected }?.getTrackFormat(0)?.language

    private fun awaitLanguage(track: Track) {
        await("audio $track") {
            playingAudioPath() == track.path &&
                playbackState == Player.STATE_READY &&
                audioFormat?.sampleRate == track.sampleRate &&
                audioFormat?.sampleMimeType == track.mimeType &&
                videoFormat != null
        }
        // The controls wait until the screen has settled on that track.
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasContentDescription("Play/Pause") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync { block() }

    private fun <T> player(read: ExoPlayer.() -> T): T {
        var value: T? = null
        onMain { value = requireNotNull(servicePlayer).read() }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    private fun await(what: String, timeoutMs: Long = 10_000, predicate: ExoPlayer.() -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (servicePlayer != null && player(predicate)) return
            // Keeps Compose (and so the screen's own callbacks) running while waiting.
            compose.waitForIdle()
            SystemClock.sleep(20)
        }
        fail(
            "Timed out waiting for $what: " + player {
                "state=$playbackState playing=$isPlaying position=$currentPosition audio=${playingAudioPath()} " +
                    "rate=${audioFormat?.sampleRate} mime=${audioFormat?.sampleMimeType} error=$playerError"
            },
        )
    }

    private fun shutterView(): View {
        compose.waitForIdle()
        var found: View? = null
        onMain { found = hostView.rootView.findViewById(androidx.media3.ui.R.id.exo_shutter) }
        assertNotNull(found)
        return requireNotNull(found)
    }

    /** Counts display frames on which PlayerView's shutter covered the video. */
    private inner class ShutterWatcher(private val shutter: View) : Choreographer.FrameCallback {
        @Volatile var visibleFrames = 0
        @Volatile private var running = true

        init { onMain { Choreographer.getInstance().postFrameCallback(this) } }

        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            if (shutter.visibility == View.VISIBLE) visibleFrames++
            Choreographer.getInstance().postFrameCallback(this)
        }

        fun reset() { visibleFrames = 0 }
        fun stop() { running = false }
    }

    private class Recorder : Player.Listener {
        @Volatile var reloads = 0
        @Volatile var firstFrames = 0

        fun reset() { reloads = 0; firstFrames = 0 }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { reloads++ }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) reloads++
        }

        override fun onRenderedFirstFrame() { firstFrames++ }
    }

    /** The media time of the frame most recently sent to the screen. */
    private class FrameRecorder : androidx.media3.exoplayer.video.VideoFrameMetadataListener {
        @Volatile private var lastUs = -1L

        fun reset() { lastUs = -1 }
        fun lastMs() = lastUs / 1_000

        override fun onVideoFrameAboutToBeRendered(
            presentationTimeUs: Long,
            releaseTimeNs: Long,
            format: androidx.media3.common.Format,
            mediaFormat: android.media.MediaFormat?,
        ) { lastUs = presentationTimeUs }
    }

    private object NoopPositionGateway : AppPlaybackPositionGateway {
        override fun savePlaybackPosition(itemId: String, positionMs: Long, durationMs: Long?): CoreGatewayResult<Boolean> =
            CoreGatewayResult(value = true, error = null)

        override fun close() = Unit
    }

    private companion object {
        const val Tag = "AudioLanguageSwitch"
    }
}
