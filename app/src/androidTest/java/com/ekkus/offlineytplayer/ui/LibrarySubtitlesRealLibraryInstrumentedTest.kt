package com.ekkus.offlineytplayer.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreSubtitleInventoryTrack
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Listing and removing the subtitles of a saved video, on the app's own database and core and
 * with no source to reach: its address cannot resolve, as when offline.
 */
@RunWith(AndroidJUnit4::class)
class LibrarySubtitlesRealLibraryInstrumentedTest : LibrarySubtitlesTestBase() {
    private val item = "subtitle-item"

    private fun seed() {
        val subtitles = listOf(subtitle(item, "en", "English"), subtitle(item, "fr", "French"))
        seedDownload(item, item, listOf(video(item), original(item)) + subtitles)
    }

    @Test
    fun savedSubtitlesAreListedAndMoreNeedAConnection() {
        seed()
        openApp().use {
            awaitCompleted(item)
            openSubtitles("English, French")
            subtitleRow("English").assertIsOn()
            subtitleRow("French").assertIsOn()
            compose.waitUntil(30_000) {
                exists(hasText("More subtitles could not be listed. Adding one needs a connection.", substring = true))
            }
        }
    }

    @Test
    fun removingAsksFirstAndDeletesOnlyThatSubtitle() {
        seed()
        openApp().use {
            awaitCompleted(item)
            openSubtitles("English, French")
            subtitleRow("French").performClick()
            compose.onNodeWithText("Use these subtitles").performClick()
            compose.onNodeWithText("Remove French subtitles from this phone? The video stays.").assertIsDisplayed()
            compose.onNodeWithText("Cancel removal").performClick()
            assertFiles(item, "audio.m4a", "subtitles/en.vtt", "subtitles/fr.vtt", "video.mp4")

            compose.onNodeWithText("Use these subtitles").performClick()
            compose.onNodeWithText("Confirm removal").performClick()

            awaitDetailsRow("English")
            assertFiles(item, "audio.m4a", "subtitles/en.vtt", "video.mp4")
            assertEquals(listOf("audio", "subtitle:en:en.vtt", "video"), assetIds(item))
        }
    }

    /** A file deleted outside the app stays listed, is not shown by the Player, and can be removed. */
    @Test
    fun aMissingFileStaysListedAndCanBeRemoved() {
        seed()
        openApp().use { awaitCompleted(item) }
        assertTrue(File(itemDirectory(item), "subtitles/fr.vtt").delete())

        openApp().use {
            openSubtitles("English, French")
            compose.waitUntil(15_000) { exists(hasText("File is missing. Repair it or remove it.")) }
            compose.onNode(isToggleable() and hasText("French")).assertDoesNotExist()
            compose.onNodeWithContentDescription("Repair French subtitles").assertIsDisplayed()
            backToDetails()
            play()
            awaitDescription("Subtitles: English")
            awaitTextTracks("en")
            compose.onNodeWithContentDescription("Back").performClick()
            compose.waitUntil(15_000) { exists(hasText("Subtitles")) || exists(hasText(Title)) }
            if (!exists(hasText("Subtitles"))) compose.libraryAction("Details")
            openSubtitlesFromDetails("English, French")

            compose.onNodeWithContentDescription("Remove French subtitles").performClick()
            compose.onNodeWithText("Remove French subtitles from this video? Its file is already missing.")
                .assertIsDisplayed()
            compose.onNodeWithText("Confirm removal").performClick()
            awaitDetailsRow("English")
            assertEquals(listOf("audio", "subtitle:en:en.vtt", "video"), assetIds(item))
        }
    }

    /** The session still holds the video's old tracks when it is opened again after a removal. */
    @Test
    fun thePlayerFollowsARemovalOfTheSubtitlesItWasShowing() {
        seed()
        openApp().use {
            awaitCompleted(item)
            openSubtitles("English, French")
            backToDetails()
            play()
            awaitDescription("Subtitles: English")
            awaitTextTracks("en", "fr")
            compose.onNodeWithContentDescription("Back").performClick()
            compose.waitUntil(15_000) { exists(hasText("Subtitles")) || exists(hasText(Title)) }
            if (!exists(hasText("Subtitles"))) compose.libraryAction("Details")
            openSubtitlesFromDetails("English, French")

            subtitleRow("English").performClick()
            compose.onNodeWithText("Use these subtitles").performClick()
            compose.onNodeWithText("Confirm removal").performClick()
            awaitDetailsRow("French")
            play()

            awaitDescription("Subtitles: French")
            awaitTextTracks("fr")
        }
    }

    @Test
    fun atTheLargestTextTheRowsAndTheRemovalStepStayReachable() {
        val tracks = listOf(CoreSubtitleInventoryTrack("en.vtt", "en", fileState = CoreAudioFileState.Present))
        val row = LibraryRowModel(id = item, title = Title, detail = "720p", videoPath = "/v.mp4", subtitleInventory = tracks)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val density = LocalDensity.current.density
                    CompositionLocalProvider(LocalDensity provides Density(density, 2.0f)) {
                        OfflineYTPlayerTheme {
                            Surface {
                                Box(Modifier.requiredSize(320.dp, 640.dp)) {
                                    LibrarySubtitlesPage(row, null, null, null, { null }, null, SubtitleChanges.of(), {})
                                }
                            }
                        }
                    }
                }
            }

            compose.onNodeWithText("Use these subtitles").assertIsDisplayed()
            subtitleRow("English").assertIsDisplayed().performClick()
            compose.onNodeWithText("Use these subtitles").performClick()
            compose.onNodeWithText("Cancel removal").assertIsDisplayed()
            compose.onNodeWithText("Confirm removal").assertIsDisplayed()
        }
    }
}
