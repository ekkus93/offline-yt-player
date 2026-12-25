package com.ekkus.offlineytplayer.ui

import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.PlaybackSessionService
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Player fullscreen (ADR 0006) on a host Activity that, like MainActivity, handles rotation itself. */
@RunWith(AndroidJUnit4::class)
class PlayerFullscreenInstrumentedTest {
    @get:Rule
    val compose = createAndroidComposeRule<FullscreenTestHostActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var observer: MediaController
    private val fixtures = mutableListOf<File>()

    @Before
    fun connectObserver() {
        val token = SessionToken(context, ComponentName(context, PlaybackSessionService::class.java))
        observer = MediaController.Builder(context, token).buildAsync().get(10, TimeUnit.SECONDS)
    }

    @After
    fun releaseObserver() {
        instrumentation.runOnMainSync { observer.release() }
        fixtures.forEach(File::delete)
    }

    @Test
    fun enteringAndLeavingFullscreenKeepsPositionAndPlayState() {
        val audio = waveFixture("fullscreen-continuity.wav", seconds = 45)
        // The host's own request (portrait, like MainActivity) must come back after exit.
        val hostOrientation = compose.activity.requestedOrientation
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, hostOrientation)
        compose.setContent { Player(audio) }
        awaitPlaying(audio)
        instrumentation.runOnMainSync { observer.seekTo(20_000L) }
        awaitObserver { currentPosition in 19_000L..23_000L }

        compose.onNodeWithContentDescription("Fullscreen").performClick()
        awaitOrientation(Configuration.ORIENTATION_LANDSCAPE)
        compose.onNodeWithContentDescription("Exit fullscreen").assertIsDisplayed()
        assertSystemBarsVisible(false)
        awaitObserver { isPlaying && currentPosition >= 19_000L }

        compose.onNodeWithContentDescription("Play/Pause").performClick()
        awaitObserver { !playWhenReady }
        val pausedAt = observerValue { currentPosition }

        compose.onNodeWithContentDescription("Exit fullscreen").performClick()
        awaitOrientation(Configuration.ORIENTATION_PORTRAIT)
        compose.onNodeWithContentDescription("Fullscreen").assertIsDisplayed()
        compose.onNodeWithText("Fullscreen fixture").assertIsDisplayed()
        assertSystemBarsVisible(true)
        awaitObserver { !playWhenReady && kotlin.math.abs(currentPosition - pausedAt) < 1_000L }
        assertEquals(hostOrientation, compose.activity.requestedOrientation)
    }

    @Test
    fun portraitPlayPauseTogglesPlaybackWithoutChangingSize() {
        val audio = waveFixture("portrait-toggle.wav", seconds = 45)
        compose.setContent { Player(audio) }
        awaitPlaying(audio)
        val playing = playButtonSize()

        compose.onNodeWithContentDescription("Play/Pause").performClick()
        awaitObserver { !playWhenReady }
        compose.waitForIdle()
        assertEquals(playing, playButtonSize())

        compose.onNodeWithContentDescription("Play/Pause").performClick()
        awaitObserver { isPlaying }
    }

    private fun playButtonSize() = compose.onNodeWithContentDescription("Play/Pause").fetchSemanticsNode().size

    @Test
    fun backLeavesFullscreenBeforeLeavingThePlayer() {
        val audio = waveFixture("fullscreen-back.wav", seconds = 45)
        var outerBacks = 0
        compose.setContent {
            BackHandler { outerBacks++ }
            Player(audio)
        }
        awaitPlaying(audio)
        compose.onNodeWithContentDescription("Fullscreen").performClick()
        awaitOrientation(Configuration.ORIENTATION_LANDSCAPE)

        pressBack()
        awaitOrientation(Configuration.ORIENTATION_PORTRAIT)
        compose.onNodeWithContentDescription("Fullscreen").assertIsDisplayed()
        assertEquals(0, outerBacks)

        pressBack()
        compose.waitUntil(5_000) { outerBacks == 1 }
    }

    @Test
    fun controlsToggleOnTapHideWhilePlayingAndStayWhilePaused() {
        val audio = waveFixture("fullscreen-controls.wav", seconds = 45)
        compose.setContent { Player(audio) }
        awaitPlaying(audio)
        compose.onNodeWithContentDescription("Fullscreen").performClick()
        awaitOrientation(Configuration.ORIENTATION_LANDSCAPE)
        compose.onNodeWithContentDescription("Exit fullscreen").assertIsDisplayed()

        // Playing with no input: the controls hide on their own. The delay runs on the Compose
        // test clock, which draws every frame on the way, so it is bounded on that clock; a slow
        // device takes far longer than that in real time.
        val shownAt = compose.mainClock.currentTime
        awaitGone("Exit fullscreen", timeoutMs = 30_000L)
        val hiddenAfter = compose.mainClock.currentTime - shownAt
        assertTrue("controls hid after $hiddenAfter ms", hiddenAfter <= FullscreenControlsPolicy.AutoHideDelayMs + 4_000L)

        tapVideo()
        compose.onNodeWithContentDescription("Exit fullscreen").assertIsDisplayed()
        tapVideo()
        awaitGone("Exit fullscreen", timeoutMs = 2_000L)

        tapVideo()
        compose.onNodeWithContentDescription("Play/Pause").performClick()
        awaitObserver { !playWhenReady }
        // Paused: well past the auto-hide delay, the controls are still there.
        SystemClock.sleep(FullscreenControlsPolicy.AutoHideDelayMs + 1_500L)
        compose.waitForIdle()
        // Real time alone does not move the test clock that the auto-hide delay runs on.
        compose.mainClock.advanceTimeBy(FullscreenControlsPolicy.AutoHideDelayMs + 1_500L)
        compose.onNodeWithContentDescription("Exit fullscreen").assertIsDisplayed()
    }

    @Test
    fun leavingThePlayerOrReachingTheEndRestoresPortrait() {
        // Long enough to still be playing after the Player's first frames on a slow device.
        val audio = waveFixture("fullscreen-end.wav", seconds = 45)
        compose.setContent { Player(audio) }
        awaitPlaying(audio)
        compose.onNodeWithContentDescription("Fullscreen").performClick()
        awaitOrientation(Configuration.ORIENTATION_LANDSCAPE)
        // Playback reaches the end of the media: fullscreen closes with it.
        instrumentation.runOnMainSync { observer.seekTo(43_000L) }
        awaitObserver(timeoutMs = 10_000L) { playbackState == Player.STATE_ENDED }
        awaitOrientation(Configuration.ORIENTATION_PORTRAIT)
        compose.onNodeWithContentDescription("Fullscreen").assertIsDisplayed()
    }

    @Test
    fun removingThePlayerWhileFullscreenRestoresTheWindow() {
        val audio = waveFixture("fullscreen-leave.wav", seconds = 45)
        var showPlayer by mutableStateOf(true)
        val hostOrientation = compose.activity.requestedOrientation
        compose.setContent { if (showPlayer) Player(audio) }
        awaitPlaying(audio)
        compose.onNodeWithContentDescription("Fullscreen").performClick()
        awaitOrientation(Configuration.ORIENTATION_LANDSCAPE)

        showPlayer = false
        awaitOrientation(Configuration.ORIENTATION_PORTRAIT)
        assertSystemBarsVisible(true)
        assertEquals(hostOrientation, compose.activity.requestedOrientation)
    }

    @androidx.compose.runtime.Composable
    private fun Player(file: File) {
        PortraitPlayerScreen(
            asset = LocalPlaybackAsset(videoPath = file.absolutePath, title = "Fullscreen fixture"),
            settings = AppSettingsSnapshot(),
            onUpdateSettings = {},
            onBack = {},
        )
    }

    private fun awaitPlaying(file: File) = awaitObserver {
        currentMediaItem?.localConfiguration?.uri?.path == file.absolutePath && playbackState == Player.STATE_READY && isPlaying
    }

    // Left of centre: with the controls up, the centre of the screen is the play/pause button.
    private fun tapVideo() {
        compose.onNodeWithTag(FullscreenVideoTag).performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 0.15f, height * 0.5f)) }
        compose.waitForIdle()
    }

    private fun pressBack() {
        instrumentation.runOnMainSync { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun awaitOrientation(orientation: Int) {
        compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == orientation }
        compose.waitForIdle()
    }

    private fun awaitGone(description: String, timeoutMs: Long) {
        compose.waitUntil(timeoutMs) {
            compose.onAllNodesWithContentDescriptionCount(description) == 0
        }
    }

    private fun androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>.onAllNodesWithContentDescriptionCount(description: String): Int =
        onAllNodes(androidx.compose.ui.test.hasContentDescription(description)).fetchSemanticsNodes().size

    private fun assertSystemBarsVisible(expected: Boolean) {
        compose.waitUntil(5_000) {
            var visible = !expected
            instrumentation.runOnMainSync {
                visible = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.statusBars()) ?: !expected
            }
            visible == expected
        }
    }

    private fun <T> observerValue(read: MediaController.() -> T): T {
        var value: T? = null
        instrumentation.runOnMainSync { value = observer.read() }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    private fun awaitObserver(timeoutMs: Long = 5_000L, predicate: MediaController.() -> Boolean) {
        val caller = Throwable().stackTrace.getOrNull(1)?.let { "${it.methodName}:${it.lineNumber}" }
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (observerValue(predicate)) return
            SystemClock.sleep(50)
        }
        val state = observerValue { "state=$playbackState playing=$isPlaying position=$currentPosition" }
        assertFalse("Timed out waiting for the playback session at $caller ($state)", true)
    }

    /** Silent mono 8 kHz PCM WAV: real, seekable local media without any network or codec setup. */
    private fun waveFixture(name: String, seconds: Int): File {
        val sampleRate = 8_000
        val pcmBytes = sampleRate * seconds * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII)); putInt(pcmBytes + 36)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII)); putInt(16)
            putShort(1); putShort(1); putInt(sampleRate); putInt(sampleRate * 2); putShort(2); putShort(16)
            put("data".toByteArray(Charsets.US_ASCII)); putInt(pcmBytes)
        }
        return File(context.cacheDir, name).apply {
            outputStream().use { output ->
                output.write(header.array())
                output.write(ByteArray(pcmBytes))
            }
            fixtures += this
            assertTrue(length() > 44)
        }
    }
}
