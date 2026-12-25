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
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.common.C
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
 * Switching between stored audio-language files in the Player (ADR 0008). The fixtures are silent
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
            await("playing $to") { recorder.readyAt > 0 && recorder.frameAt > 0 && isPlaying }
            val resumedAt = recorder.discontinuityTo
            Log.i(
                Tag,
                "PLAYING switch to $to: before=$before reloadStart=$resumedAt diff=${resumedAt - before}ms " +
                    "ready=${recorder.readyAt - clickedAt}ms firstFrame=${recorder.frameAt - clickedAt}ms shutterFrames=${shutter.visibleFrames}",
            )
            assertTrue("position moved from $before to $resumedAt", abs(resumedAt - before) < 750)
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
        show(asset(subtitles = true))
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
            await("ready in $to") { recorder.readyAt > 0 && recorder.frameAt > 0 }
            SystemClock.sleep(500)
            val position = player { currentPosition }
            Log.i(
                Tag,
                "PAUSED switch to $to at $from: position=$position diff=${position - from}ms frameShownMs=${frames.lastMs()} " +
                    "ready=${recorder.readyAt - clickedAt}ms firstFrame=${recorder.frameAt - clickedAt}ms",
            )
            assertEquals(from, position)
            assertTrue("switching must not start playback", !player { playWhenReady } && !player { isPlaying })
            assertTrue(player { C.TRACK_TYPE_TEXT in trackSelectionParameters.disabledTrackTypes })
            compose.onNodeWithContentDescription("Subtitles: Off").assertIsDisplayed()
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
        compose.onNodeWithContentDescription("Audio: French").assertIsDisplayed().performClick()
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
            currentAudioPath() == short.path && playbackState == Player.STATE_READY && currentPosition >= 15_000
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
            currentAudioPath() == asset.storedAudio.extraTracks[0].path && playbackState == Player.STATE_READY && audioFormat?.sampleRate == 16_000
        }
        val duration = player { duration }
        val started = SystemClock.elapsedRealtime()
        await("ends", 20_000) { playbackState == Player.STATE_ENDED }
        Log.i(Tag, "LONG dub: duration=$duration endedPosition=${player { currentPosition }} durationAtEnd=${player { duration }} took=${SystemClock.elapsedRealtime() - started}ms")
        assertNull(player { playerError })
        assertEquals("the video sets the duration", 20_000L, duration)
    }

    @Test
    fun aMissingLanguageFileFallsBackToTheOriginal() = assertFallsBack(
        LocalExtraAudioTrack("gone", File(context.cacheDir, "lang-gone.m4a").absolutePath, "es", "Spanish"),
    )

    @Test
    fun anUnreadableLanguageFileFallsBackToTheOriginal() {
        val corrupt = File(context.cacheDir, "lang-corrupt.m4a").apply { writeText("not audio") }
        fixtures += corrupt
        assertFallsBack(LocalExtraAudioTrack("bad", corrupt.absolutePath, "es", "Spanish"))
    }

    private fun assertFallsBack(broken: LocalExtraAudioTrack) {
        show(asset(extras = listOf(broken)))
        awaitLanguage(Original)
        compose.onNodeWithContentDescription("Play/Pause").performClick()
        await("paused") { !playWhenReady }
        onMain { requireNotNull(servicePlayer).seekTo(4_000L) }
        compose.onNodeWithContentDescription("Audio: English").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasContentDescription("Audio: English")).fetchSemanticsNodes().isNotEmpty()
        }
        awaitLanguage(Original)
        assertEquals(4_000L, player { currentPosition })
        assertTrue(!player { playWhenReady })
        assertNull(player { playerError })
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
    private fun Screen(asset: LocalPlaybackAsset, settings: AppSettingsSnapshot, remembered: String? = null) {
        hostView = LocalView.current
        PortraitPlayerScreen(
            asset = asset,
            settings = settings,
            onUpdateSettings = {},
            positionGatewayFactory = { NoopPositionGateway },
            rememberedAudioLanguageId = remembered?.let(AudioTrackKey::of),
            onAudioLanguageSelected = { item, entry -> hooked += item to entry },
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

    private fun ExoPlayer.currentAudioPath() = currentMediaItem?.let(LocalPlaybackPolicy::splitAudioPathFrom)

    private fun ExoPlayer.selectedTextLanguage(): String? = currentTracks.groups
        .firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected }?.getTrackFormat(0)?.language

    private fun awaitLanguage(track: Track) = await("audio $track") {
        currentAudioPath() == track.path &&
            playbackState == Player.STATE_READY &&
            audioFormat?.sampleRate == track.sampleRate &&
            audioFormat?.sampleMimeType == track.mimeType &&
            videoFormat != null &&
            currentTracks.groups.count { it.type == C.TRACK_TYPE_AUDIO } == 1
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
                "state=$playbackState playing=$isPlaying position=$currentPosition audio=${currentAudioPath()} " +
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
        @Volatile var readyAt = 0L
        @Volatile var frameAt = 0L
        @Volatile var discontinuityTo = -1L

        fun reset() { readyAt = 0; frameAt = 0; discontinuityTo = -1 }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) readyAt = SystemClock.elapsedRealtime()
        }

        override fun onRenderedFirstFrame() { frameAt = SystemClock.elapsedRealtime() }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (discontinuityTo < 0) discontinuityTo = newPosition.positionMs
        }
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
