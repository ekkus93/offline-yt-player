package com.ekkus.offlineytplayer.ui

import android.net.ConnectivityManager
import android.os.Process
import android.os.SystemClock
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiCoreGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiDownloadControlGateway
import com.ekkus.offlineytplayer.playback.LocalPlaybackPolicy
import com.ekkus.offlineytplayer.playback.playingAudioPath
import java.io.File
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Audio languages across real Android process death (ADR 0008). Each test is one phase, chosen by
 * the `rmdAudioPhase` argument and skipped without it, and they only mean something in order, each
 * in its own process: `scripts/run_audio_language_process_death.py` drives them.
 *
 * A phase that ends in [awaitProcessDeath] never returns: the host force-stops the app while it is
 * live, so no screen is disposed and nothing is torn down.
 */
@RunWith(AndroidJUnit4::class)
class AudioLanguagesProcessDeathInstrumentedTest : LibraryAudioLanguagesTestBase() {
    override val keepsLibrary = true

    private val state = File(context.filesDir, StateFile)

    @Test
    fun seedChoosesALanguageAndAwaitsProcessDeath() {
        assumePhase("seed")
        deleteLibrary()
        state.delete()
        // The set-up's database, with its schema, went with the library.
        GeneratedUniffiDownloadControlGateway.open(database.absolutePath).close()

        seedDownload(Item, Item, listOf(video(Item), original(Item), french(Item), german(Item)))
        openApp().use { awaitCompleted(Item) }
        // A language download that is still running when the process dies: its file is never sent.
        server.holdGerman = CountDownLatch(1)
        seedDownload(
            SpanishJob,
            Item,
            listOf(
                planAsset(
                    Item, "audio:es:es.1", "Audio", GermanFixture, "audio/es.1.webm", "audio/webm",
                    Triple("es", "es.1", "Spanish"),
                ),
            ),
        )

        // Deliberately never closed, here and below.
        openApp()
        await("the held Spanish download") { server.requests.count { it == GermanFixture } == 2 }
        play("Play")
        awaitAudio(Original, OriginalSampleRate)
        switchTo("French")
        awaitAudio(FrenchFile, FrenchSampleRate)
        // Not saved by leaving the Player, which never happens: by its periodic save, which writes
        // only a move of a whole cadence. So go to the start, let a save see it, then move on.
        pauseAt(0L)
        SystemClock.sleep(LocalPlaybackPolicy.PositionPersistCadenceMs + 1_000)
        pauseAt(Position)
        await("the saved position") { savedPosition() == Position && playback(Item).selectedAudioTrackId == "fr.1" }

        leaveLanguageChangesUnfinished()

        assertEquals(Position, player { currentPosition })
        awaitProcessDeath("seed")
    }

    @Test
    fun verifyRestoresTheLanguagePositionAndChangeOutcomesOffline() {
        assumePhase("verify-restored")
        startNewProcess("seed")
        assertEquals(Position, savedPosition())
        assertEquals("fr.1", playback(Item).selectedAudioTrackId)

        openApp().use {
            openDetails()
            // The call that never returned, the download that is gone, and the one still recorded.
            awaitNotice("Could not add Italian: the app closed before it was done.")
            awaitNotice("Could not add Portuguese: it is no longer in Downloads.")
            awaitNotice("Downloading Spanish audio. See Downloads.")
            assertEquals(
                mapOf("es.1" to AudioChangePhase.Queued, "it.1" to AudioChangePhase.Failed, "pt.1" to AudioChangePhase.Failed),
                AudioLanguageChanges.of(context).log.of(Item).associate { it.trackId to it.phase },
            )
            // What Italian was to replace still waits for it, and is not offered for removal.
            assertEquals(
                listOf(AudioReplacement(Item, German, listOf(Italian))),
                AudioLanguageChanges.of(context).log.replacementsOf(Item),
            )
            awaitNotice("German was kept.")
            compose.onNodeWithText("Remove German").assertDoesNotExist()
            assertTrue(downloads().any { it.first == SpanishJob && it.second != CoreDownloadState.COMPLETED })

            play("Continue at")
            compose.waitUntil(10_000) { exists(hasContentDescription("Audio: French")) }
            awaitAudio(FrenchFile, FrenchSampleRate)
            assertResumed()

            pauseAt(Position)
            compose.onNodeWithContentDescription("Back").performClick()
            await("the position saved on leaving") { savedPosition() == Position }
        }
        record("verify-restored")
    }

    @Test
    fun removeTheSelectedLanguageAndAwaitProcessDeath() {
        assumePhase("remove")
        startNewProcess("verify-restored")

        openApp()
        openDetails()
        openLanguagePage()
        row("French").assertIsOn().performClick()
        compose.onNodeWithText("Use these languages").performClick()
        compose.onNodeWithText("Confirm removal").performClick()
        await("French removed") { assetIds(Item) == listOf("audio", "audio:de:de.1", "video") }
        awaitNotice("French was removed.")

        assertFrenchGone()
        assertEquals(Position, savedPosition())
        awaitProcessDeath("remove")
    }

    @Test
    fun verifyRemovalFallsBackToTheOriginalAndAwaitProcessDeath() {
        assumePhase("verify-removed")
        startNewProcess("remove")
        assertFrenchGone()
        assertEquals(Position, savedPosition())

        openApp()
        openDetails()
        openLanguagePage()
        compose.onNode(isToggleable() and hasText("French")).assertDoesNotExist()
        row("English").assertIsOn()
        row("German").assertIsOn()
        compose.onNodeWithContentDescription("Back to video details").performClick()

        play("Continue at")
        compose.waitUntil(10_000) { exists(hasContentDescription("Audio: English")) }
        awaitAudio(Original, OriginalSampleRate)
        assertResumed()

        // For the next phase: German is chosen, and the host deletes its file.
        switchTo("German")
        awaitAudio(GermanFile, GermanSampleRate)
        pauseAt(Position)
        compose.onNodeWithContentDescription("Back").performClick()
        await("German and the position saved") {
            savedPosition() == Position && playback(Item).selectedAudioTrackId == "de.1"
        }
        awaitProcessDeath("verify-removed")
    }

    @Test
    fun verifyADeletedLanguageFileFallsBackAndIsListedAsMissing() {
        assumePhase("verify-missing")
        startNewProcess("verify-removed")
        assertFalse("the host must delete the German file", File(context.filesDir, "items/$Item/$GermanFile").exists())
        assertEquals("de.1", playback(Item).selectedAudioTrackId)
        assertEquals(Position, savedPosition())

        openApp().use {
            openDetails()
            play("Continue at")
            awaitAudio(Original, OriginalSampleRate)
            assertResumed()
            assertNull(player { playerError })
            pauseAt(Position)
            compose.onNodeWithContentDescription("Back").performClick()

            compose.waitUntil(10_000) { exists(hasText("Audio languages")) }
            openLanguagePage()
            compose.waitUntil(15_000) { exists(hasText("File is missing.", substring = true)) }
            assertTrue(exists(hasText("German")))
            compose.onNode(isToggleable() and hasText("German")).assertDoesNotExist()
            compose.onNodeWithContentDescription("Repair German audio").assertExists()
            compose.onNodeWithContentDescription("Remove German audio").assertExists()
            row("English").assertIsOn()
        }
        record("verify-missing")
        deleteLibrary()
    }

    // Phases.

    private fun assumePhase(phase: String) =
        assumeTrue(InstrumentationRegistry.getArguments().getString("rmdAudioPhase") == phase)

    /** The earlier phases ran, each in another process, and the device has no network. */
    private fun startNewProcess(previous: String) {
        // The server the media came from died with the first process; this one serves nothing.
        server.close()
        val earlier = state.readLines().map { it.split(' ') }
        assertEquals("the previous phase", previous, earlier.last()[0])
        assertFalse("this process ran an earlier phase", earlier.any { it[1].toInt() == Process.myPid() })
        assertEquals("true", InstrumentationRegistry.getArguments().getString("rmdNetworkDisabled"))
        assertNull(
            "the device must be offline",
            context.getSystemService(ConnectivityManager::class.java).activeNetwork,
        )
    }

    /** Tells the host that [phase] held, and in which process. */
    private fun record(phase: String) = state.appendText("$phase ${Process.myPid()}\n")

    private fun awaitProcessDeath(phase: String) {
        record(phase)
        SystemClock.sleep(120_000)
        fail("the host did not force-stop the app after $phase")
    }

    /**
     * One change left in each state the app can die with, made through the holder the page uses.
     * Only the core's answer is replaced, as no fixture source can be resolved.
     */
    private fun leaveLanguageChangesUnfinished() {
        val never = CountDownLatch(1)
        val real = GeneratedUniffiDownloadControlGateway.open(database.absolutePath)
        val answers = object : AppDownloadControlGateway by real {
            override fun addAudioLanguage(itemId: String, trackId: String): CoreGatewayResult<String> {
                if (trackId == "it.1") never.await()
                // Spanish has a real download; Portuguese names one the core does not have.
                return CoreGatewayResult(if (trackId == "es.1") SpanishJob else "audio:pt:pt.1@$itemId", null)
            }
        }
        val changes = AudioLanguageChanges.of(context)
        instrumentation.runOnMainSync {
            listOf("es.1" to "Spanish", "pt.1" to "Portuguese").forEach { (id, name) ->
                changes.add(Item, listOf(AudioTarget(id, name)), emptyList(), answers)
            }
            changes.add(Item, listOf(Italian), listOf(German), answers)
        }
        val expected = mapOf(
            "es.1" to AudioChangePhase.Queued,
            "pt.1" to AudioChangePhase.Queued,
            "it.1" to AudioChangePhase.Starting,
        )
        await("the changes") { changes.log.of(Item).associate { it.trackId to it.phase } == expected }
        // The preferences are written behind the app's back; the kill must not race that.
        val stored = File(context.applicationInfo.dataDir, "shared_prefs/audio-language-changes.xml")
        await("the changes on disk") {
            val text = if (stored.isFile) stored.readText() else ""
            "it.1" in text && "Starting" in text && "!replacement" in text && Regex("Queued").findAll(text).count() == 2
        }
    }

    // The app.

    private fun openDetails() {
        compose.waitUntil(20_000) { exists(hasText(Title)) }
        compose.libraryAction("Details")
        compose.waitUntil(15_000) { exists(hasText("Audio languages")) }
    }

    private fun openLanguagePage() {
        compose.onNodeWithText("Audio languages").performClick()
        compose.waitUntil(10_000) { exists(isToggleable() and hasText("English")) }
    }

    private fun awaitNotice(text: String) = compose.waitUntil(20_000) { exists(hasText(text, substring = true)) }

    private fun play(label: String) {
        val button = hasClickAction() and hasText(label, substring = true)
        compose.waitUntil(20_000) { exists(button) }
        compose.onNode(button).performClick()
    }

    /** The Audio control cycles through the languages. */
    private fun switchTo(language: String) {
        var shown = "English"
        repeat(3) {
            if (shown == language) return
            compose.tapAudioControl("$shown")
            compose.waitForIdle()
            shown = listOf("English", "French", "German").first { exists(hasContentDescription("Audio: $it")) }
        }
        assertEquals(language, shown)
    }

    private fun pauseAt(positionMs: Long) {
        await("playing") { player { playbackState == Player.STATE_READY } }
        if (player { playWhenReady }) {
            // The service can be ready before the screen has its controller; until then a tap does nothing.
            val button = hasContentDescription("Play/Pause") and isEnabled()
            compose.waitUntil(10_000) { exists(button) }
            compose.onNode(button).performClick()
        }
        await("paused") { !player { playWhenReady } }
        instrumentation.runOnMainSync { requireNotNull(servicePlayer).seekTo(positionMs) }
        await("at $positionMs ms") { player { playbackState == Player.STATE_READY && currentPosition == positionMs } }
    }

    /** [file], relative to the video's directory, is what the Player is decoding. */
    private fun awaitAudio(file: String, sampleRate: Int) {
        val path = File(context.filesDir, "items/$Item/$file").canonicalPath
        await("$file at $sampleRate Hz") {
            servicePlayer != null && player {
                val playing = playingAudioPath()
                playbackState == Player.STATE_READY && playing != null && File(playing).canonicalPath == path &&
                    audioFormat?.sampleRate == sampleRate
            }
        }
    }

    /** Within the app's own tolerance: the cadence it saves positions at. */
    private fun assertResumed() {
        val position = player { currentPosition }
        assertTrue(
            "resumed at $position, saved $Position",
            position in Position..Position + LocalPlaybackPolicy.PositionPersistCadenceMs,
        )
    }

    private fun assertFrenchGone() {
        assertEquals(listOf("audio", "audio:de:de.1", "video"), assetIds(Item))
        assertFalse(File(itemDirectory(Item), "audio/fr.1.m4a").exists())
        assertTrue(File(itemDirectory(Item), GermanFile).isFile)
        assertNull(playback(Item).selectedAudioTrackId)
    }

    private fun savedPosition(): Long = GeneratedUniffiCoreGateway.open(database.absolutePath).use { core ->
        val library = core.listLibrary()
        assertNull(library.error)
        val item = requireNotNull(library.value).singleOrNull { it.itemId == Item }
        assertNotNull(item)
        requireNotNull(item).playbackPositionMs
    }

    private fun <T> player(read: ExoPlayer.() -> T): T {
        var value: T? = null
        instrumentation.runOnMainSync { value = requireNotNull(servicePlayer).read() }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    private fun await(what: String, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        while (!predicate()) {
            assertTrue("Timed out waiting for $what", SystemClock.elapsedRealtime() < deadline)
            // Keeps Compose, and so the screen's own callbacks, running while waiting.
            compose.waitForIdle()
            SystemClock.sleep(50)
        }
    }

    private companion object {
        const val Item = "audio-languages-process-death"
        val Italian = AudioTarget("it.1", "Italian")
        val German = AudioTarget("de.1", "German")
        const val SpanishJob = "audio:es:es.1@$Item"
        const val StateFile = "audio-process-death.state"
        const val Original = "audio.m4a"
        const val FrenchFile = "audio/fr.1.m4a"
        const val GermanFile = "audio/de.1.webm"
        const val FrenchSampleRate = 32_000
        /**
         * More than 10 s from the end of the 20 s video: the core stores a position nearer the end
         * than that as the end itself.
         */
        const val Position = 8_000L
    }
}
