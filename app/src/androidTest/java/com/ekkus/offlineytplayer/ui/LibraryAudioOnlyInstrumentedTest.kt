package com.ekkus.offlineytplayer.ui

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.settings.AppearanceSetting
import com.ekkus.offlineytplayer.settings.SharedPreferencesAppSettingsStore
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A video saved as audio alone, through the app's own worker, core, Library and Player: the
 * original audio is its primary file and there is no video file at all.
 */
@RunWith(AndroidJUnit4::class)
class LibraryAudioOnlyInstrumentedTest : LibrarySubtitlesTestBase() {
    private val settings by lazy { SharedPreferencesAppSettingsStore.open(context) }

    @After
    fun restoreAppearance() {
        settings.update { appearance = AppearanceSetting.Dark }
        settings.close()
    }

    /** With [artwork] the source has a thumbnail, without it the placeholders stand in. */
    private fun downloadAndCheck(appearance: AppearanceSetting, suffix: String, artwork: Boolean) {
        settings.update { this.appearance = appearance }
        val item = "audio-only-item"
        seedDownload(
            item, item,
            listOfNotNull(
                original(item),
                german(item),
                subtitle(item, "en", "English"),
                planAsset(item, "thumbnail", "Thumbnail", "thumb_320x180.png", "thumbnail.jpg", "image/jpeg")
                    .takeIf { artwork },
            ),
            audioOnly = true,
        )
        openApp().use {
            awaitCompleted(item)
            val stored = playback(item)
            assertTrue(stored.audioOnly)
            assertNull(stored.audioRelativePath)
            assertEquals("items/$item/audio.m4a", stored.videoRelativePath)
            assertEquals(listOf("de.1"), stored.extraAudioTracks.map { it.trackId })
            assertFiles(
                item,
                *listOfNotNull("audio.m4a", "audio/de.1.webm", "subtitles/en.vtt", "thumbnail.jpg".takeIf { artwork })
                    .toTypedArray(),
            )

            compose.waitUntil(20_000) { exists(hasText(Title)) }
            compose.waitUntil(10_000) { exists(hasText("Audio only", substring = true)) }
            assertNull("nothing claims a resolution", "720p".takeIf { exists(hasText(it, substring = true)) })
            saveScreen("library-tile-$suffix")

            compose.libraryAction("Details")
            awaitSummary("English, German")
            compose.waitUntil(10_000) { exists(hasText("Audio only", substring = true)) }
            saveScreen("library-details-$suffix")

            play()
            awaitSampleRate(OriginalSampleRate)
            compose.waitUntil(10_000) { exists(hasContentDescription("Audio only")) }
            compose.onNodeWithContentDescription("Fullscreen").assertDoesNotExist()
            awaitTextTracks("en")
            saveScreen("player-$suffix")

            compose.onNodeWithContentDescription("Audio: English").performClick()
            awaitSampleRate(GermanSampleRate)
            compose.waitUntil(10_000) { exists(hasContentDescription("Audio only")) }
        }
    }

    @Test
    fun itDownloadsIsListedPlaysAndSwitchesLanguageInDark() = downloadAndCheck(AppearanceSetting.Dark, "dark", artwork = false)

    @Test
    fun itDownloadsIsListedPlaysAndSwitchesLanguageInLight() = downloadAndCheck(AppearanceSetting.Light, "light", artwork = true)

    @Test
    fun removingItLeavesNoFiles() {
        val item = "audio-only-item"
        seedDownload(item, item, listOf(original(item)), audioOnly = true)
        openApp().use {
            awaitCompleted(item)
            compose.waitUntil(20_000) { exists(hasText(Title)) }
            compose.libraryAction("Details")
            awaitSummary("English")
            compose.onNodeWithText("Remove").performClick()
            compose.waitUntil(10_000) { exists(hasText("The audio", substring = true)) }
            compose.onNodeWithText("Confirm remove").performClick()
            compose.waitUntil(15_000) { !File(itemDirectory(item), "audio.m4a").exists() }
        }
    }
}
