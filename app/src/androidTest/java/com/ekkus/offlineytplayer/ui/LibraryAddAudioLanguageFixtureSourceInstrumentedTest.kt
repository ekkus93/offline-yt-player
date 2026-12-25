package com.ekkus.offlineytplayer.ui

// Needs a core built with `cargo build -p offline-yt-core --features fixture-sources` and is
// skipped with any other. Do not add it to the default smoke lists, which build the default core
// and must not contain a skipped test.

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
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
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Adding an audio language from the page succeeds (ADR 0008), with nothing replaced: the extra
 * source in that core reads the offered languages from a manifest on this device.
 */
@RunWith(AndroidJUnit4::class)
class LibraryAddAudioLanguageFixtureSourceInstrumentedTest : LibraryAudioLanguagesTestBase() {
    @Test
    fun addingALanguageFromThePageDownloadsItAndItPlays() {
        val manifestUrl = server.url(ManifestFile)
        server.manifest = dubbedManifest()
        assumeFixtureSource(manifestUrl)
        // Production gateways only: the page and the core both resolve the manifest.
        MainActivityDependencyOverrides.clearForInstrumentation()
        // A download of a link owns the directory named after that link.
        val item = "by-job-" + MessageDigest.getInstance("SHA-256").digest(manifestUrl.toByteArray())
            .joinToString("") { "%02x".format(it) }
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
            // The file is withheld for now: the app clears the message when the Library changes.
            val release = CountDownLatch(1)
            server.holdGerman = release
            compose.onNodeWithText("Use these languages").performClick()
            awaitText("Downloading German audio. See Downloads.")
            assertEquals(emptyList<String>(), playback(manifestUrl).extraAudioTracks.map { it.trackId })
            release.countDown()

            awaitCompleted(languageJob)
            // The open page takes the new language from the Library.
            awaitText("English, German")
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
