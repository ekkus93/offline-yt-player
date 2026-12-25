package com.ekkus.offlineytplayer.ui

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.MainActivityDependencyOverrides
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreSourceAnalysis
import com.ekkus.offlineytplayer.coregateway.CoreSourceAudioTrack
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiDownloadControlGateway
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Audio languages page of a real Library row (ADR 0008): the app, its database, its download
 * worker and its core are the production ones, and the media comes from a server on this device.
 * The videos are downloaded from plans written into the database, as the core stores them.
 *
 * Only a YouTube source names extra languages in a release, so these tests replace one thing: the
 * languages offered come from a fake analysis gateway. The core resolves the source again itself
 * to add one, so there the page's "add" is refused; the second test checks that, then queues the
 * language download the core would have queued and lets the app run it. A successful add from the
 * page is in [LibraryAddAudioLanguageFixtureSourceInstrumentedTest].
 */
@RunWith(AndroidJUnit4::class)
class LibraryAudioLanguagesRealLibraryInstrumentedTest : LibraryAudioLanguagesTestBase() {
    private val analyzed = CopyOnWriteArrayList<String>()

    override fun installOverrides() {
        MainActivityDependencyOverrides.installForInstrumentation(
            sourceFactory = { OfferingSource() },
            controlsFactory = { GeneratedUniffiDownloadControlGateway.open(it) },
        )
    }

    @Test
    fun removingALanguageDeletesItFromThePageTheDatabaseAndTheDisk() {
        val item = "audio-languages-remove"
        seedDownload(item, item, listOf(video(item), original(item), french(item), german(item)))

        openApp().use {
            awaitCompleted(item)
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "audio/fr.1.m4a", "video.mp4")
            openAudioLanguages("English, German, French")

            row("English").assertIsOn().assertIsNotEnabled()
            compose.onNode(isToggleable() and hasText("Original, always kept")).assert(hasText("English"))
            row("French").assertIsOn().assertIsEnabled().assert(hasText(size(FrenchFixture)))
            row("German").assertIsOn().assertIsEnabled().assert(hasText(size(GermanFixture)))
            assertEquals(listOf(canonicalUrl(item)), analyzed.distinct())

            row("French").performClick()
            row("French").assertIsOff()
            compose.onNodeWithText("French is deleted from this phone.", substring = true).assertIsDisplayed()
            // Nothing is deleted before the page's action is pressed.
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "audio/fr.1.m4a", "video.mp4")
            compose.onNodeWithText("Use these languages").performClick()

            awaitText("English, German")
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "video.mp4")
            assertEquals(listOf("de.1"), playback(item).extraAudioTracks.map { it.trackId })
            assertEquals(listOf("audio", "audio:de:de.1", "video"), assetIds(item))

            compose.onNodeWithText("Audio languages").performClick()
            awaitRow("German")
            row("French").assertDoesNotExist()
            row("English").assertIsOn().assertIsNotEnabled()
        }

        // A new activity reads the Library again.
        openApp().use {
            openAudioLanguages("English, German")
            row("French").assertDoesNotExist()
            row("German").assertIsOn()
        }
    }

    @Test
    fun aLanguageDownloadedForALibraryVideoArrivesOnThePageAndPlays() {
        val item = "audio-languages-add"
        val languageJob = "audio:de:de.1@$item"
        seedDownload(item, item, listOf(video(item), original(item)))

        openApp().use {
            awaitCompleted(item)
            openAudioLanguages("English")
            row("English").assertIsOn().assertIsNotEnabled()
            awaitRow("German")
            row("German").assertIsOff().assertIsEnabled().assert(hasText(DisplayFormat.bytes(OfferedGermanBytes)))

            row("German").performClick()
            compose.onNodeWithText("Use these languages").performClick()
            // The production core cannot resolve a fixture source, and says so.
            compose.waitUntil(15_000) { exists(hasText("Could not add German", substring = true)) }
            assertEquals(listOf(item), downloads().map { it.first })
        }

        seedDownload(languageJob, item, listOf(german(item)))

        // Opening the app schedules the waiting download; its worker attaches it to the video.
        openApp().use {
            awaitCompleted(languageJob)
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "video.mp4")
            assertArrayEquals(asset(GermanFixture), File(itemDirectory(item), "audio/de.1.webm").readBytes())
            assertEquals(listOf("de.1"), playback(item).extraAudioTracks.map { it.trackId })
            assertEquals(listOf("audio", "audio:de:de.1", "video"), assetIds(item))

            openAudioLanguages("English, German")
            row("German").assertIsOn().assertIsEnabled().assert(hasText(size(GermanFixture)))

            // And from that real row to the Player.
            compose.onNodeWithContentDescription("Back to video details").performClick()
            compose.onNodeWithText("Play").performClick()
            awaitSampleRate(OriginalSampleRate)
            compose.onNodeWithContentDescription("Audio: English").performClick()
            compose.onNodeWithContentDescription("Audio: German").assertIsDisplayed()
            awaitSampleRate(GermanSampleRate)
        }
    }

    /** What a source with dubbed audio would list; French is deliberately not offered again. */
    private inner class OfferingSource : AppSourceAnalysisGateway {
        override fun analyze(sourceUrl: String): CoreGatewayResult<CoreSourceAnalysis> {
            analyzed += sourceUrl
            return CoreGatewayResult(
                CoreSourceAnalysis(
                    sourceUrl = sourceUrl,
                    title = Title,
                    durationMs = 20_000,
                    thumbnailUrl = null,
                    qualityLabel = "720p",
                    estimatedBytes = null,
                    audioTracks = listOf(
                        CoreSourceAudioTrack("en.1", "en", "English", true, null),
                        CoreSourceAudioTrack("de.1", "de", "German", false, OfferedGermanBytes),
                    ),
                ),
                null,
            )
        }

        override fun close() = Unit
    }

    private companion object {
        /** Unlike any fixture's size, so the offered row cannot be mistaken for a stored one. */
        const val OfferedGermanBytes = 7_700_000L
    }
}
