package com.ekkus.offlineytplayer.ui

import android.os.SystemClock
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
 * CURRENT behavior of the saved position between the Player, the core and the Library for a 20 s
 * video (review item FIX-54). The app treats the last quarter (at most 30 s) as finished; the core
 * treats the last 10 s as finished. On a video under 40 s the two disagree. These tests record that
 * disagreement; they are not a statement that it is right.
 */
@RunWith(AndroidJUnit4::class)
class DubLengthLibraryCurrentBehaviorInstrumentedTest : LibraryAudioLanguagesTestBase() {
    @Test
    fun currentBehaviorStoppingBeforeTheLastTenSecondsOffersToContinue() {
        val item = "dub-length-continue"
        seedDownload(item, item, listOf(video(item), original(item)))
        openApp().use {
            awaitCompleted(item)
            leavePlayerAt(3_000)
            awaitStored(item, 3_000)
            compose.waitUntil(15_000) { exists(hasText("Continue,", substring = true)) }
        }
    }

    /** 12 s of 20 s: the app saves 12000, the core stores the full length, and Play starts at the end. */
    @Test
    fun currentBehaviorStoppingInTheCoresLastTenSecondsStoresTheFullLength() {
        val item = "dub-length-core-window"
        seedDownload(item, item, listOf(video(item), original(item)))
        openApp().use {
            awaitCompleted(item)
            leavePlayerAt(12_000)
            awaitStored(item, 20_000)
        }
        openApp().use {
            compose.waitUntil(20_000) { exists(playAction) }
            assertEquals(false, exists(hasText("Continue", substring = true)))
            compose.onNode(playAction).performClick()
            compose.waitUntil(15_000) { playerState() == Player.STATE_ENDED }
            var position = 0L
            instrumentation.runOnMainSync { position = requireNotNull(servicePlayer).currentPosition }
            assertTrue("ended at $position", position in 20_000L..20_500L)
        }
    }

    /** A 24 s original on the 20 s video, left while only audio is left: the Library stores 0. */
    @Test
    fun currentBehaviorLeavingDuringAudioPastTheVideoStoresFinished() {
        val item = "dub-length-long"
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
            compose.waitUntil(15_000) {
                var position = 0L
                instrumentation.runOnMainSync { position = requireNotNull(servicePlayer).currentPosition }
                position > 21_000
            }
            compose.onNodeWithContentDescription("Back").performClick()
            awaitStored(item, 0)
        }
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
