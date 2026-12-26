package com.ekkus.offlineytplayer.ui

// Needs a core built with `cargo build -p offline-yt-core --features fixture-sources` and is
// skipped with any other. Do not add it to the default smoke lists, which build the default core
// and must not contain a skipped test.

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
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
 * Adding and repairing subtitles from the page succeed: the extra source in that core reads the
 * offered tracks from a manifest on this device.
 */
@RunWith(AndroidJUnit4::class)
class LibraryAddSubtitlesFixtureSourceInstrumentedTest : LibrarySubtitlesTestBase() {
    @Test
    fun addingSubtitlesFromThePageDownloadsThemAndThePlayerShowsThem() {
        val manifestUrl = useFixtureSource()
        val item = itemOf(manifestUrl)
        seedDownload(manifestUrl, item, listOf(video(item), original(item)), manifestUrl)

        openApp().use {
            awaitCompleted(manifestUrl)
            openSubtitles("None")
            compose.waitUntil(15_000) { exists(hasText("French")) }
            subtitleRow("French").assertIsOff()
            subtitleRow("English (auto)").assertIsOff()
            assertEquals(0, server.requests.count { it.endsWith(".vtt") })

            subtitleRow("French").performClick()
            subtitleRow("French").assertIsOn()
            compose.onNodeWithText("Use these subtitles").performClick()

            awaitCompleted("subtitle:fr:fr.vtt@$manifestUrl")
            // The open page takes the new track from the Library.
            awaitDetailsRow("French")
            assertEquals(1, server.requests.count { it == "sub_fr.vtt" })
            val stored = playback(manifestUrl).subtitleTracks.single()
            assertEquals(listOf("fr.vtt", "fr", "French"), listOf(stored.trackId, stored.language, stored.displayName))
            assertArrayEquals(asset("sub_fr.vtt"), File(context.filesDir, stored.relativePath).readBytes())
            play()
            awaitDescription("Subtitles: French")
            awaitTextTracks("fr")
        }
    }

    @Test
    fun deletedSubtitlesAreRepairedFromThePage() {
        val manifestUrl = useFixtureSource()
        val item = itemOf(manifestUrl)
        val french = subtitle(item, "fr", "French")
        seedDownload(manifestUrl, item, listOf(video(item), original(item), french), manifestUrl)
        openApp().use { awaitCompleted(manifestUrl) }
        val file = File(itemDirectory(item), "subtitles/fr.vtt")
        assertTrue(file.delete())

        openApp().use {
            openSubtitles("French")
            compose.waitUntil(15_000) { exists(hasText("File is missing. Repair it or remove it.")) }
            compose.onNodeWithContentDescription("Repair French subtitles").assertIsDisplayed().performClick()

            awaitCompleted("subtitle:fr:fr.vtt@$manifestUrl")
            // The page takes the repaired file from the Library and offers it as saved.
            compose.waitUntil(15_000) { exists(isToggleable() and hasText("French")) }
            subtitleRow("French").assertIsOn()
            awaitText("French subtitles are repaired.")
            assertArrayEquals(asset("sub_fr.vtt"), file.readBytes())
            assertEquals(2, server.requests.count { it == "sub_fr.vtt" })
        }
    }

    /** The manifest's address, with only production gateways left: the page and the core resolve it. */
    private fun useFixtureSource(): String {
        val manifestUrl = server.url(ManifestFile)
        server.manifest = manifest()
        GeneratedUniffiSourceAnalysisGateway.open().use { gateway ->
            val analysis = gateway.analyze(manifestUrl)
            assertNull(analysis.error)
            // Without the feature the manifest's name makes it an ordinary direct link.
            assumeTrue(
                "core built without the fixture-sources feature",
                analysis.value?.sourceProvider != "direct-link",
            )
        }
        MainActivityDependencyOverrides.clearForInstrumentation()
        return manifestUrl
    }

    /** A download of a link owns the directory named after that link. */
    private fun itemOf(manifestUrl: String) =
        "by-job-" + MessageDigest.getInstance("SHA-256").digest(manifestUrl.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun manifest(): ByteArray {
        fun subtitle(language: String, id: String, name: String, auto: Boolean, fixture: String) = JSONObject()
            .put("track_id", id)
            .put("language", language)
            .put("name", name)
            .put("auto_generated", auto)
            .put("file", fixture)
            .put("bytes", asset(fixture).size)
        val original = JSONObject()
            .put("track_id", "en.1")
            .put("language", "en")
            .put("name", "English")
            .put("original", true)
            .put("file", "lang_original_44k_20s.m4a")
            .put("bytes", asset("lang_original_44k_20s.m4a").size)
        return JSONObject()
            .put("title", Title)
            .put("duration_ms", 20_000)
            .put("audio_tracks", JSONArray().put(original))
            .put(
                "subtitles",
                JSONArray()
                    .put(subtitle("fr", "fr.vtt", "French", false, "sub_fr.vtt"))
                    .put(subtitle("en", "a.en.vtt", "English", true, "sub_en.vtt")),
            )
            .toString()
            .toByteArray()
    }
}
