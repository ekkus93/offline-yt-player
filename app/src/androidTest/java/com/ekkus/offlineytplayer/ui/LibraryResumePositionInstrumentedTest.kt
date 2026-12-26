package com.ekkus.offlineytplayer.ui

import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiCoreGateway
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The saved position between the Player, the core and the Library for a real 20 s video. The core
 * alone says when a video is finished (the last tenth of its length, at least 1 s, at most 30 s),
 * and a finished video is stored and read as the start.
 */
@RunWith(AndroidJUnit4::class)
class LibraryResumePositionInstrumentedTest : LibraryAudioLanguagesTestBase() {
    @Test
    fun stoppingPartwayOffersToContinueAndResumesThere() {
        val item = "resume-partway"
        seedDownload(item, item, listOf(video(item), original(item)))
        openApp().use {
            awaitCompleted(item)
            leavePlayerAt(12_000)
            awaitStored(item, 12_000)
        }
        openApp().use {
            compose.waitUntil(20_000) { exists(hasText("Continue, ${libraryLength(8_000)} left")) }
            openPlayer()
            val position = playerPosition()
            assertTrue("resumed at $position", position in 12_000L..16_000L)
        }
    }

    @Test
    fun aFinishedVideoOffersPlayAndStartsAtTheBeginning() {
        val item = "resume-finished"
        seedDownload(item, item, listOf(video(item), original(item)))
        openApp().use {
            awaitCompleted(item)
            leavePlayerAt(19_000)
            awaitStored(item, 0)
        }
        assertPlaysFromTheStart()
    }

    /** Earlier builds stored the full length, also for a video stopped 10 s before its end. */
    @Test
    fun aFullLengthStoredByAnEarlierBuildStartsAtTheBeginning() {
        val item = "resume-earlier-build"
        seedDownload(item, item, listOf(video(item), original(item)))
        openApp().use { awaitCompleted(item) }
        SQLiteDatabase.openDatabase(database.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("UPDATE library_items SET playback_position_ms=20000 WHERE item_id=?", arrayOf<Any>(item))
        }
        assertPlaysFromTheStart()
    }

    /** A 24 s original on the 20 s video, left while only audio is left: the video is finished. */
    @Test
    fun leavingDuringAudioPastTheVideoStoresTheStart() {
        val item = "resume-long-dub"
        val long = planAsset(
            item, "audio", "Audio", "lang_long_12k_24s.m4a", "audio.m4a", "audio/mp4", Triple("en", "en.1", "English"),
        )
        seedDownload(item, item, listOf(video(item), long))
        openApp().use {
            awaitCompleted(item)
            leavePlayerAt(6_000)
            awaitStored(item, 6_000)
            openPlayer()
            instrumentation.runOnMainSync {
                requireNotNull(servicePlayer).seekTo(19_000)
                requireNotNull(servicePlayer).play()
            }
            compose.waitUntil(15_000) { playerPosition() > 21_000 }
            compose.onNodeWithContentDescription("Back").performClick()
            awaitStored(item, 0)
        }
    }

    private fun assertPlaysFromTheStart() {
        openApp().use {
            compose.waitUntil(20_000) { exists(hasText("Play") and hasClickAction()) }
            assertEquals(false, exists(hasText("Continue", substring = true)))
            openPlayer()
            assertEquals(Player.STATE_READY, playerState())
            val position = playerPosition()
            assertTrue("started at $position", position in 0L..5_000L)
        }
    }

    private fun playerPosition(): Long {
        var position = 0L
        instrumentation.runOnMainSync { position = requireNotNull(servicePlayer).currentPosition }
        return position
    }

    private val playAction
        get() = hasClickAction() and (hasText("Play") or hasText("Continue") or hasText("Continue at", substring = true))

    private fun openPlayer() {
        compose.waitUntil(20_000) { exists(playAction) }
        compose.onNode(playAction).performClick()
        compose.waitUntil(15_000) { playerState() == Player.STATE_READY }
        compose.waitUntil(10_000) { exists(hasContentDescription("Position", substring = true)) }
    }

    private fun leavePlayerAt(positionMs: Long) {
        openPlayer()
        instrumentation.runOnMainSync {
            requireNotNull(servicePlayer).pause()
            requireNotNull(servicePlayer).seekTo(positionMs)
        }
        compose.waitUntil(10_000) { exists(hasContentDescription("Position ${DisplayFormat.duration(positionMs)}")) }
        compose.onNodeWithContentDescription("Back").performClick()
    }

    private fun playerState(): Int {
        var state = 0
        instrumentation.runOnMainSync { state = servicePlayer?.playbackState ?: 0 }
        return state
    }

    private fun stored(item: String): Long =
        GeneratedUniffiCoreGateway.open(database.absolutePath).use { core ->
            val library = core.listLibrary()
            assertNull(library.error)
            requireNotNull(library.value).single { it.itemId == item }.playbackPositionMs
        }

    /** Waits through Compose, which only leaves the Player while the test drives its clock. */
    private fun awaitStored(item: String, expected: Long) {
        var seen = -1L
        runCatching {
            compose.waitUntil(10_000) {
                seen = stored(item)
                seen == expected
            }
        }
        assertEquals(expected, seen)
    }
}
