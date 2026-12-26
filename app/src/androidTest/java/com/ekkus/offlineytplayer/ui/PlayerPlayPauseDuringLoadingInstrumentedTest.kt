package com.ekkus.offlineytplayer.ui

import android.content.ComponentName
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.coregateway.AppPlaybackPositionGateway
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.PlaybackSessionService
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import com.ekkus.offlineytplayer.playback.stopPlaybackServiceIfRunning
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * One tap on Play/Pause does what the viewer meant while the player is loading, and the button
 * shows what that tap will do: just after an audio language switch (by track selection, and by the
 * reload that replaces it), at the end of the video, and from a headset button.
 *
 * The loading moment is short, so the "held" tests stop ExoPlayer's playback thread in it with a
 * player message. The "offset" tests tap at set delays after the switch with nothing held.
 * Fullscreen has no Audio control and moving the video to it needs the playback thread, so that
 * case holds the player in the loading that follows a seek.
 *
 * `rmdIterations` sets how often each case is repeated; the default keeps the class quick.
 */
@RunWith(AndroidJUnit4::class)
class PlayerPlayPauseDuringLoadingInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = mutableListOf<File>()
    private val iterations = InstrumentationRegistry.getArguments().getString("rmdIterations")?.toInt() ?: 2

    @Volatile
    private var servicePlayer: ExoPlayer? = null
    private var observer: MediaController? = null

    /** Released to let a held playback thread run again. */
    private var held: CountDownLatch? = null

    @get:Rule(order = 0)
    val freshPlaybackService = object : ExternalResource() {
        override fun before() {
            stopPlaybackServiceIfRunning()
            PlaybackSessionService.playerCreationObserver = { servicePlayer = it }
        }

        override fun after() {
            held?.countDown()
            observer?.let { instrumentation.runOnMainSync { it.release() } }
            PlaybackSessionService.playerCreationObserver = null
            stopPlaybackServiceIfRunning()
            fixtures.forEach(File::delete)
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Test
    fun heldTrackSwitchWhilePlaying() = held(Path.Select, playing = true)

    @Test
    fun heldTrackSwitchWhilePaused() = held(Path.Select, playing = false)

    @Test
    fun heldReloadSwitchWhilePlaying() = held(Path.Reload, playing = true)

    @Test
    fun heldReloadSwitchWhilePaused() = held(Path.Reload, playing = false)

    @Test
    fun heldSeekInFullscreen() = held(Path.Select, playing = true, fullscreen = true)

    @Test
    fun heldReloadSwitchOfAnAudioOnlyItem() = held(Path.Reload, playing = true, audioOnly = true)

    @Test
    fun offsetsAfterTrackSwitchWhilePlaying() = offsets(Path.Select, playing = true)

    @Test
    fun offsetsAfterTrackSwitchWhilePaused() = offsets(Path.Select, playing = false)

    @Test
    fun offsetsAfterReloadSwitchWhilePlaying() = offsets(Path.Reload, playing = true)

    @Test
    fun offsetsAfterReloadSwitchWhilePaused() = offsets(Path.Reload, playing = false)

    @Test
    fun theHeadsetButtonPausesDuringAHeldReloadSwitch() {
        show(Path.Reload)
        val failures = mutableListOf<String>()
        repeat(iterations) { run ->
            settle(playing = true)
            tapAudioAndHold()
            val audio = context.getSystemService(AudioManager::class.java)
            listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).forEach {
                audio.dispatchMediaKeyEvent(KeyEvent(it, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
            }
            val arrived = eventually(3_000) { !playWhenReady }
            release()
            if (!arrived || !holds(playing = false)) failures += "run $run: ${describe()}"
        }
        report("headset button", iterations, failures)
    }

    @Test
    fun playAtTheEndPlaysTheVideoAgain() {
        show(Path.Select)
        val failures = mutableListOf<String>()
        repeat(iterations) { run ->
            onMain { requireNotNull(servicePlayer).apply { seekTo(duration - 300); play() } }
            await("the end") { playbackState == Player.STATE_ENDED }
            SystemClock.sleep(SettleMs)
            compose.waitForIdle()
            tapPlayPause()
            val again = eventually(5_000) { playbackState == Player.STATE_READY && isPlaying && currentPosition < 10_000 }
            if (!again) failures += "run $run: ${describe()}"
        }
        report("play at the end", iterations, failures)
    }

    private enum class Path { Select, Reload }

    private fun held(path: Path, playing: Boolean, fullscreen: Boolean = false, audioOnly: Boolean = false) {
        show(path, audioOnly)
        if (fullscreen) compose.onNodeWithContentDescription("Fullscreen").performClick()
        // What the button looks like when a tap will pause, and when it will play.
        settle(playing = true)
        val pauseIcon = icon()
        settle(playing = false)
        val playIcon = icon()
        assertTrue("the two icons look alike", difference(pauseIcon, playIcon) > 0)

        val failures = mutableListOf<String>()
        var buffering = 0
        repeat(iterations) { run ->
            settle(playing)
            if (fullscreen) seekAndHold() else tapAudioAndHold()
            // Lets the screen's controller and ticker catch up with the held player.
            SystemClock.sleep(SettleMs)
            compose.waitForIdle()
            if (player { playbackState } == Player.STATE_BUFFERING) buffering++
            showControls()
            val problems = mutableListOf<String>()
            if (!enabled()) {
                // A disabled button is an honest answer: nothing is swallowed unseen.
                release()
            } else {
                val shown = icon()
                val looksLikePause = difference(shown, pauseIcon) < difference(shown, playIcon)
                if (looksLikePause != playing) problems += "icon offers ${if (looksLikePause) "Pause" else "Play"}"
                tapPlayPause()
                SystemClock.sleep(100)
                release()
                if (!holds(playing = !playing)) problems += "tap did not ${if (playing) "pause" else "play"}"
            }
            if (problems.isNotEmpty()) failures += "run $run: $problems ${describe()}"
        }
        Log.i(Tag, "held $path playing=$playing: the player was buffering in $buffering of $iterations runs")
        report("held $path playing=$playing fullscreen=$fullscreen audioOnly=$audioOnly", iterations, failures)
    }

    private fun offsets(path: Path, playing: Boolean) {
        show(path)
        val failed = mutableListOf<String>()
        OffsetsMs.forEach { offset ->
            val failures = mutableListOf<String>()
            repeat(iterations) { run ->
                settle(playing)
                tapAudio()
                if (offset > 0) SystemClock.sleep(offset)
                val before = describe()
                if (enabled()) {
                    tapPlayPause()
                    if (!holds(playing = !playing)) failures += "run $run: at the tap $before, then ${describe()}"
                }
            }
            val case = "$path playing=$playing offset=$offset ms"
            Log.i(Tag, "RESULT $case: ${failures.size} of $iterations failed")
            failures.take(3).forEach { Log.i(Tag, "  $it") }
            if (failures.isNotEmpty()) failed += "$case: ${failures.size} of $iterations, first ${failures.first()}"
        }
        if (failed.isNotEmpty()) fail(failed.joinToString("\n"))
    }

    private fun report(case: String, runs: Int, failures: List<String>) {
        Log.i(Tag, "RESULT $case: ${failures.size} of $runs failed")
        failures.take(3).forEach { Log.i(Tag, "  $it") }
        if (failures.isNotEmpty()) fail("$case: ${failures.size} of $runs failed, first ${failures.first()}")
    }

    /** Playing or paused near the start, loaded, with the screen caught up. */
    private fun settle(playing: Boolean) {
        onMain {
            requireNotNull(servicePlayer).apply {
                playWhenReady = playing
                seekTo(StartMs)
            }
        }
        await("settled playing=$playing") {
            playbackState == Player.STATE_READY && playWhenReady == playing && isPlaying == playing
        }
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasContentDescription("Play/Pause") and isEnabled()).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodes(hasContentDescription("Video")).fetchSemanticsNodes().isNotEmpty()
        }
        SystemClock.sleep(SettleMs)
        compose.waitForIdle()
        showControls()
    }

    /** True when the player ends up as [playing] says once it has loaded, and stays so. */
    private fun holds(playing: Boolean): Boolean {
        val reached = eventually(5_000) {
            playbackState == Player.STATE_READY && playWhenReady == playing && isPlaying == playing
        }
        if (!reached) return false
        SystemClock.sleep(SettleMs)
        compose.waitForIdle()
        return player { playWhenReady == playing }
    }

    private fun tapAudio() {
        val audio = hasContentDescription("Audio: ", substring = true) and isEnabled()
        compose.waitUntil(10_000) { compose.onAllNodes(audio).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(audio).performClick()
    }

    /** Seeks with the playback thread stopped, so the player stays loading. */
    private fun seekAndHold() {
        val latch = CountDownLatch(1)
        held = latch
        onMain {
            requireNotNull(servicePlayer).apply {
                createMessage { _, _ -> latch.await(20, TimeUnit.SECONDS) }.send()
                seekTo(StartMs + 5_000)
            }
        }
    }

    /** Switches language and stops the playback thread as soon as the player starts loading. */
    private fun tapAudioAndHold() {
        val latch = CountDownLatch(1)
        held = latch
        var asked = false
        fun hold(player: ExoPlayer) {
            if (asked) return
            asked = true
            player.createMessage { _, _ -> latch.await(20, TimeUnit.SECONDS) }.send()
        }
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_BUFFERING) hold(requireNotNull(servicePlayer))
            }
        }
        onMain { requireNotNull(servicePlayer).addListener(listener) }
        tapAudio()
        eventually(1_000) { asked }
        onMain { requireNotNull(servicePlayer).removeListener(listener) }
        assertTrue("the switch never started loading: ${describe()}", asked)
    }

    private fun release() {
        held?.countDown()
        held = null
    }

    private fun showControls() {
        val video = compose.onAllNodes(hasContentDescription("Video")).fetchSemanticsNodes().isNotEmpty()
        val button = compose.onAllNodes(hasContentDescription("Play/Pause")).fetchSemanticsNodes().isNotEmpty()
        if (video && !button) compose.onNodeWithContentDescription("Video").performClick()
    }

    private fun enabled(): Boolean {
        showControls()
        return compose.onAllNodes(hasContentDescription("Play/Pause") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }

    private fun tapPlayPause() {
        showControls()
        compose.onNodeWithContentDescription("Play/Pause").performClick()
    }

    /** The glyph alone: the middle of the button, past any press effect at its edges. */
    private fun icon(): IntArray {
        showControls()
        SystemClock.sleep(SettleMs)
        compose.waitForIdle()
        showControls()
        val bitmap = compose.onNodeWithContentDescription("Play/Pause", useUnmergedTree = true)
            .captureToImage().asAndroidBitmap()
        val width = bitmap.width
        val height = bitmap.height
        return IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
    }

    private fun difference(a: IntArray, b: IntArray): Int =
        if (a.size != b.size) Int.MAX_VALUE else a.indices.count { a[it] != b[it] }

    private fun describe(): String = player {
        "state=$playbackState playWhenReady=$playWhenReady playing=$isPlaying position=$currentPosition"
    }

    private fun show(path: Path, audioOnly: Boolean = false) {
        val extras = when (path) {
            Path.Select -> listOf(
                extra("fr", copy("lang_aac_32k_20s.m4a"), "French"),
                extra("de", copy("lang_opus_20s.webm"), "German"),
            )
            // Nine audio files are one more than are loaded together, so a switch reloads.
            Path.Reload -> {
                val french = File(copy("lang_aac_32k_20s.m4a"))
                (1..8).map { number ->
                    val file = File(context.cacheDir, "lang-many-$number.m4a")
                    french.copyTo(file, overwrite = true)
                    fixtures += file
                    extra("x$number", file.absolutePath, "French $number")
                }
            }
        }
        val original = copy("lang_original_44k_20s.m4a")
        val asset = LocalPlaybackAsset(
            videoPath = if (audioOnly) original else copy("lang_video_20s.mp4"),
            audioPath = if (audioOnly) null else original,
            title = "Language fixture",
            itemId = "item-1",
            storedAudio = StoredAudioLanguages("en", "English", extras),
            audioOnly = audioOnly,
        )
        val token = SessionToken(context, ComponentName(context, PlaybackSessionService::class.java))
        observer = MediaController.Builder(context, token).buildAsync().get(10, TimeUnit.SECONDS)
        compose.setContent {
            PortraitPlayerScreen(
                asset = asset,
                settings = AppSettingsSnapshot(),
                onUpdateSettings = {},
                positionGatewayFactory = { NoopPositionGateway },
                fullscreenWindow = NoWindow,
                onBack = {},
            )
        }
        await("loaded") { playbackState == Player.STATE_READY && isPlaying }
    }

    private fun copy(name: String): String {
        val file = File(context.cacheDir, name)
        instrumentation.context.assets.open("playback/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
        fixtures += file
        return file.absolutePath
    }

    private fun extra(id: String, path: String, name: String) = LocalExtraAudioTrack(id, path, "fr", name)

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync { block() }

    private fun <T> player(read: ExoPlayer.() -> T): T {
        var value: T? = null
        onMain { value = requireNotNull(servicePlayer).read() }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    private fun eventually(timeoutMs: Long, predicate: ExoPlayer.() -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (servicePlayer != null && player(predicate)) return true
            compose.waitForIdle()
            SystemClock.sleep(20)
        }
        return false
    }

    private fun await(what: String, predicate: ExoPlayer.() -> Boolean) {
        if (!eventually(10_000, predicate)) fail("Timed out waiting for $what: ${describe()}")
    }

    private object NoWindow : PlayerFullscreenWindow {
        override fun enter() = Unit
        override fun exit() = Unit
    }

    private object NoopPositionGateway : AppPlaybackPositionGateway {
        override fun savePlaybackPosition(itemId: String, positionMs: Long, durationMs: Long?): CoreGatewayResult<Boolean> =
            CoreGatewayResult(true, null)

        override fun close() = Unit
    }

    private companion object {
        const val Tag = "PlayPauseLoading"
        const val StartMs = 2_000L
        /** Longer than the screen's 250 ms tick. */
        const val SettleMs = 400L
        val OffsetsMs = listOf(0L, 16L, 50L, 100L, 200L, 400L, 1_000L)
    }
}
