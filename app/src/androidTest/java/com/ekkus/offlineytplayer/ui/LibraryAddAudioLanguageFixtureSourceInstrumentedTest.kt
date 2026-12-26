package com.ekkus.offlineytplayer.ui

// Needs a core built with `cargo build -p offline-yt-core --features fixture-sources` and is
// skipped with any other. Do not add it to the default smoke lists, which build the default core
// and must not contain a skipped test.

import com.ekkus.offlineytplayer.settings.SharedPreferencesAppSettingsStore
import com.ekkus.offlineytplayer.settings.DefaultQualitySetting
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.MainActivityDependencyOverrides
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiSourceAnalysisGateway
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Adding, repairing and replacing an audio language from the page succeed (ADR 0008): the extra
 * source in that core reads the offered languages from a manifest on this device.
 */
@RunWith(AndroidJUnit4::class)
class LibraryAddAudioLanguageFixtureSourceInstrumentedTest : LibraryAudioLanguagesTestBase() {
    @Test
    fun addingALanguageFromThePageDownloadsItAndItPlays() {
        val manifestUrl = useFixtureSource()
        val item = itemOf(manifestUrl)
        val languageJob = "audio:de:de.1@$manifestUrl"
        seedDownload(manifestUrl, item, listOf(video(item), original(item)), manifestUrl)

        openApp().use {
            awaitCompleted(manifestUrl)
            openAudioLanguages("English")
            row("English").assertIsOn().assertIsNotEnabled()
            awaitRow("German")
            row("German").assertIsOff().assertIsEnabled().assert(hasText(size(GermanFixture)))
            assertFiles(item, "audio.m4a", "video.mp4")
            assertEquals(0, server.requests.count { it == GermanFixture })

            row("German").performClick()
            row("German").assertIsOn()
            // The file is withheld for now, so the message is read before the download ends.
            val release = CountDownLatch(1)
            server.holdGerman = release
            compose.onNodeWithText("Use these languages").performClick()
            awaitText("Downloading German audio. See Downloads.")
            assertEquals(emptyList<String>(), playback(manifestUrl).extraAudioTracks.map { it.trackId })
            release.countDown()

            awaitCompleted(languageJob)
            // The open page takes the new language from the Library.
            awaitSummary("English, German")
            assertEquals(1, server.requests.count { it == GermanFixture })
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "video.mp4")
            assertArrayEquals(asset(GermanFixture), File(itemDirectory(item), "audio/de.1.webm").readBytes())
            val stored = playback(manifestUrl).extraAudioTracks.single()
            assertEquals(listOf("de.1", "de", "German"), listOf(stored.trackId, stored.language, stored.displayName))
            assertEquals(listOf("audio", "audio:de:de.1", "video"), assetIds(manifestUrl))
        }

        openApp().use {
            openAudioLanguages("English, German")
            row("German").assertIsOn().assertIsEnabled().assert(hasText(size(GermanFixture)))

            compose.onNodeWithContentDescription("Back to video details").performClick()
            compose.onNodeWithText("Play").performClick()
            awaitSampleRate(OriginalSampleRate)
            compose.onNodeWithContentDescription("Audio: English").performClick()
            compose.onNodeWithContentDescription("Audio: German").assertIsDisplayed()
            awaitSampleRate(GermanSampleRate)
        }
    }

    /**
     * A language file deleted outside the app is repaired from the page: one more request for
     * that file only, the same record, the remembered choice kept, and it plays offline.
     */
    @Test
    fun aDeletedLanguageFileIsRepairedAndPlaysOfflineAsTheRememberedChoice() {
        val manifestUrl = useFixtureSource()
        val item = itemOf(manifestUrl)
        val languageJob = "audio:de:de.1@$manifestUrl"
        seedDownload(manifestUrl, item, listOf(video(item), original(item), german(item)), manifestUrl)
        openApp().use {
            awaitCompleted(manifestUrl)
            openAudioLanguages("English, German")
            compose.onNodeWithContentDescription("Back to video details").performClick()
            play()
            awaitSampleRate(OriginalSampleRate)
            compose.onNodeWithContentDescription("Audio: English").performClick()
            awaitSampleRate(GermanSampleRate)
            compose.waitUntil(10_000) { playback(manifestUrl).selectedAudioTrackId == "de.1" }
        }
        assertTrue(File(itemDirectory(item), "audio/de.1.webm").delete())

        // The missing language is not played, and the choice of it is not forgotten.
        openApp().use {
            openAudioLanguages("English")
            compose.waitUntil(15_000) { exists(hasText("File is missing. Repair it or remove it.")) }
            compose.onNode(isToggleable() and hasText("German")).assertDoesNotExist()
            compose.onNodeWithContentDescription("Back to video details").performClick()
            play()
            awaitSampleRate(OriginalSampleRate)
            assertEquals("de.1", playback(manifestUrl).selectedAudioTrackId)
        }

        openApp().use {
            openAudioLanguages("English")
            val release = CountDownLatch(1)
            server.holdGerman = release
            val videoRequests = server.requests.count { it == "lang_video_20s.mp4" }
            compose.waitUntil(15_000) { exists(hasContentDescription("Repair German audio")) }
            compose.onNodeWithContentDescription("Repair German audio").performClick()
            compose.waitUntil(15_000) { exists(hasText("Downloading German audio again. See Downloads.", substring = true)) }
            compose.onNodeWithContentDescription("Repair German audio").assertDoesNotExist()
            release.countDown()

            awaitCompleted(languageJob)
            compose.waitUntil(15_000) { exists(hasText("German audio is repaired.", substring = true)) }
            row("German").assertIsOn().assertIsEnabled().assert(hasText(size(GermanFixture)))
            assertEquals(2, server.requests.count { it == GermanFixture })
            assertEquals(videoRequests, server.requests.count { it == "lang_video_20s.mp4" })
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "video.mp4")
            assertArrayEquals(asset(GermanFixture), File(itemDirectory(item), "audio/de.1.webm").readBytes())
            assertEquals(listOf("audio", "audio:de:de.1", "video"), assetIds(manifestUrl))
            assertEquals(listOf("de.1"), playback(manifestUrl).extraAudioTracks.map { it.trackId })
            assertEquals("de.1", playback(manifestUrl).selectedAudioTrackId)
        }

        server.close()
        openApp().use {
            openAudioLanguages("English, German")
            compose.onNodeWithContentDescription("Back to video details").performClick()
            play()
            compose.waitUntil(10_000) { exists(hasContentDescription("Audio: German")) }
            awaitSampleRate(GermanSampleRate)
        }
    }

    /** French is swapped for German: French goes only after German is saved and removal confirmed. */
    @Test
    fun aReplacedLanguageStaysUntilItsReplacementIsSavedAndItsRemovalConfirmed() {
        val manifestUrl = useFixtureSource()
        val item = itemOf(manifestUrl)
        val languageJob = "audio:de:de.1@$manifestUrl"
        seedDownload(manifestUrl, item, listOf(video(item), original(item), french(item)), manifestUrl)

        openApp().use {
            awaitCompleted(manifestUrl)
            openAudioLanguages("English, French")
            awaitRow("German")
            row("French").performClick()
            row("German").performClick()
            compose.onNodeWithText(
                "German is downloaded first. French stays on this phone until you remove it.",
                substring = true,
            ).assertIsDisplayed()
            val release = CountDownLatch(1)
            server.holdGerman = release
            compose.onNodeWithText("Use these languages").performClick()
            compose.waitUntil(15_000) { exists(hasText("French is kept until German is saved.", substring = true)) }
            assertFiles(item, "audio.m4a", "audio/fr.1.m4a", "video.mp4")
            release.countDown()

            awaitCompleted(languageJob)
            awaitSummary("English, German, French")
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "audio/fr.1.m4a", "video.mp4")
            compose.onNodeWithText("Audio languages").performClick()
            compose.waitUntil(15_000) { exists(hasText("French is still on this phone.", substring = true)) }
            compose.onNodeWithText("Remove French").performClick()
            compose.onNodeWithText("Remove French from this phone? Frees ${size(FrenchFixture)}.").assertIsDisplayed()
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "audio/fr.1.m4a", "video.mp4")
            compose.onNodeWithText("Confirm removal").performClick()

            awaitSummary("English, German")
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "video.mp4")
            assertEquals(listOf("audio", "audio:de:de.1", "video"), assetIds(manifestUrl))
            play()
            awaitSampleRate(OriginalSampleRate)
            compose.onNodeWithContentDescription("Audio: English").performClick()
            awaitSampleRate(GermanSampleRate)
        }
    }

    /** Add, with the manifest's address: Audio only is downloaded as audio and plays. */
    @Test
    fun anAudioOnlyDownloadFromTheAddPagePlaysWithoutAVideoFile() {
        val manifestUrl = useFixtureSource()
        SharedPreferencesAppSettingsStore.open(context).use { it.update { defaultQuality = DefaultQualitySetting.AudioOnly } }
        try {
            openApp().use {
                compose.waitUntil(20_000) { exists(hasText("Add")) }
                compose.onNodeWithText("Add").performClick()
                compose.onNode(hasSetTextAction()).performTextInput(manifestUrl)
                compose.onNodeWithText("Analyze").performClick()
                compose.waitUntil(20_000) { exists(hasText("Download")) }
                compose.onNodeWithText("Audio only").assertIsSelected()
                compose.onNodeWithText("Download").performClick()
                awaitCompleted(manifestUrl)
                val stored = playback(manifestUrl)
                assertTrue(stored.audioOnly)
                assertNull(stored.audioRelativePath)
                assertTrue(server.requests.none { it == "lang_video_20s.mp4" })

                compose.onNodeWithText("Library").performClick()
                compose.waitUntil(20_000) { exists(hasText(Title)) }
                compose.libraryAction("Details")
                play()
                awaitSampleRate(OriginalSampleRate)
                compose.waitUntil(10_000) { exists(hasContentDescription("Audio only")) }
            }
        } finally {
            SharedPreferencesAppSettingsStore.open(context).use {
                it.update { defaultQuality = DefaultQualitySetting.BestCompatible }
            }
        }
    }

    private fun play() =
        compose.onNode(hasClickAction() and (hasText("Play") or hasText("Continue at", substring = true))).performClick()

    /** The manifest's address, with only production gateways left: the page and the core resolve it. */
    private fun useFixtureSource(): String {
        val manifestUrl = server.url(ManifestFile)
        server.manifest = dubbedManifest()
        assumeFixtureSource(manifestUrl)
        MainActivityDependencyOverrides.clearForInstrumentation()
        return manifestUrl
    }

    /** A download of a link owns the directory named after that link. */
    private fun itemOf(manifestUrl: String) =
        "by-job-" + MessageDigest.getInstance("SHA-256").digest(manifestUrl.toByteArray())
            .joinToString("") { "%02x".format(it) }

    /** Skips on a core without the test-only source, which is every core not built for this. */
    private fun assumeFixtureSource(manifestUrl: String) {
        GeneratedUniffiSourceAnalysisGateway.open().use { gateway ->
            val analysis = gateway.analyze(manifestUrl)
            assertNull(analysis.error)
            // Without the feature the manifest's name makes it an ordinary direct link.
            assumeTrue(
                "core built without the fixture-sources feature",
                analysis.value?.sourceProvider != "direct-link",
            )
        }
    }

    private fun dubbedManifest(): ByteArray {
        fun track(id: String, language: String, name: String, original: Boolean, fixture: String) = JSONObject()
            .put("track_id", id)
            .put("language", language)
            .put("name", name)
            .put("original", original)
            .put("file", fixture)
            .put("bytes", asset(fixture).size)
        return JSONObject()
            .put("title", Title)
            .put("duration_ms", 20_000)
            .put(
                "audio_tracks",
                JSONArray()
                    .put(track("en.1", "en", "English", true, "lang_original_44k_20s.m4a"))
                    .put(track("de.1", "de", "German", false, GermanFixture)),
            )
            .toString()
            .toByteArray()
    }
}
