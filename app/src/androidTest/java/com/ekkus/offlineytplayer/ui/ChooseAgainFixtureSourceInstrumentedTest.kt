package com.ekkus.offlineytplayer.ui

// Needs a core built with `cargo build -p offline-yt-core --features fixture-sources` and is
// skipped with any other. Do not add it to the default smoke lists, which build the default core
// and must not contain a skipped test.

import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.playback.playingAudioPath
import com.ekkus.offlineytplayer.playback.stopPlaybackServiceIfRunning
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * "Choose again" from the Downloads row to a video in the Library, with the app's own gateways,
 * scheduler, worker and core (ADR 0008). The download is added on the Add page. Its video arrives,
 * its audio link is then refused and the source, read again, no longer lists that stream, so the
 * worker itself stops the download. Nothing is written to the database by the test.
 */
@RunWith(AndroidJUnit4::class)
class ChooseAgainFixtureSourceInstrumentedTest : LibraryAudioLanguagesTestBase() {
    private lateinit var manifestUrl: String
    private lateinit var item: String

    @Test
    fun theStoppedDownloadFinishesWithTheChosenAudioAndTheSavedVideo() {
        stopForLackOfTheAudio("403 Forbidden")
        val video = File(itemDirectory(item), VideoFile)
        val saved = video.lastModified()
        val requestedBefore = server.requests.size

        openApp().use {
            openChooseAgain()
            awaitText("The audio you chose can't be matched now.")
            compose.onNode(hasText("Saved and kept: video (", substring = true)).assertIsDisplayed()
            download().assertIsNotEnabled()
            // Both streams the source lists now, and neither taken for the viewer.
            scrollTo(hasText(HigherName))
            compose.onNodeWithText(HigherName).assertIsNotSelected()
            pick(LowerName)
            compose.onNodeWithText(LowerName).assertIsSelected()
            downloadAndAwaitCompletion()
            compose.waitUntil(20_000) { !exists(hasText(Stopped)) }
        }

        // Only the list and the chosen audio were asked for after the choice was opened.
        assertEquals(listOf(Chosen), server.requests.drop(requestedBefore).filter { it != ManifestFile })
        assertEquals(listOf(Video, Gone, Chosen), mediaRequests())
        assertSavedVideo()
        assertEquals("the saved video was written again", saved, video.lastModified())
        assertFiles(item, AudioFile, VideoFile)
        assertArrayEquals(asset(Chosen), File(itemDirectory(item), AudioFile).readBytes())
        assertEquals(listOf("audio", "video"), assetIds(manifestUrl))
        assertEquals(listOf(manifestUrl to CoreDownloadState.COMPLETED), downloads())
        playsFromTheLibrary()
    }

    @Test
    fun cancelChangesNothingAndAnUnreachableSourceCanBeTriedAgain() {
        stopForLackOfTheAudio("410 Gone")
        val stopped = records()
        val requestedBefore = server.requests.size

        openApp().use {
            openChooseAgain()
            pick(LowerName)
            download().assertIsEnabled()
            compose.onNodeWithText("Cancel").performClick()
            awaitText(Stopped)
        }
        assertEquals("records after Cancel", stopped, records())
        assertFiles(item, VideoFile)
        assertSavedVideo()
        assertEquals(listOf(manifestUrl to CoreDownloadState.FAILED), downloads())

        val listed = server.manifest
        server.manifest = null
        openApp().use {
            openChooseAgain()
            awaitText("No connection. Your saved files are unchanged.")
            compose.onNodeWithText("Download").assertDoesNotExist()
            assertEquals("records with the source unreachable", stopped, records())

            server.manifest = listed
            compose.onNodeWithText("Try again").performClick()
            awaitText("The audio you chose can't be matched now.")
            download().assertIsNotEnabled()
            // Reading and cancelling asked for no media.
            assertEquals(emptyList<String>(), server.requests.drop(requestedBefore).filter { it != ManifestFile })
            pick(LowerName)
            downloadAndAwaitCompletion()
        }
        assertEquals(listOf(Video, Gone, Chosen), mediaRequests())
        assertFiles(item, AudioFile, VideoFile)
        assertSavedVideo()
    }

    /**
     * Adds the video on the Add page and leaves it stopped: the worker saves the video, is refused
     * the audio with [status], reads the source again and finds other streams of the audio only.
     */
    private fun stopForLackOfTheAudio(status: String) {
        manifestUrl = server.url(ManifestFile)
        item = itemOf(manifestUrl)
        server.manifest = manifest(Gone to 128_000)
        assumeFixtureSource(manifestUrl)
        server.refusal = { file ->
            if (file != Gone) {
                null
            } else {
                server.manifest = manifest(Chosen to 48_000, Higher to 160_000)
                status
            }
        }

        openApp().use {
            compose.waitUntil(20_000) { exists(hasText("Add")) }
            compose.onNodeWithText("Add").performClick()
            compose.onNode(hasSetTextAction()).performTextInput(manifestUrl)
            compose.onNodeWithText("Analyze").performClick()
            compose.waitUntil(20_000) { exists(hasText("Download")) }
            compose.onNodeWithText("Download").performClick()
            compose.waitUntil(60_000) {
                downloads() == listOf(manifestUrl to CoreDownloadState.FAILED)
            }
        }
        assertEquals(listOf(Video, Gone), mediaRequests())
        assertFiles(item, VideoFile)
        assertSavedVideo()
    }

    /**
     * The job stays Failed until the choice is saved, so its leaving that state is awaited first.
     * The "Download queued again" message is not: it goes as soon as the download starts,
     * which can be before the test looks; `ChooseAgainScreenInstrumentedTest` covers it.
     */
    private fun downloadAndAwaitCompletion() {
        download().assertIsEnabled().performClick()
        compose.waitUntil(20_000) { downloads().none { it.second == CoreDownloadState.FAILED } }
        awaitCompleted(manifestUrl)
    }

    private fun openChooseAgain() {
        compose.waitUntil(20_000) { exists(hasText("Downloads")) }
        compose.onNodeWithText("Downloads").performClick()
        awaitText(Stopped)
        compose.onNodeWithText("Choose again").performClick()
    }

    /** The video plays from the Library with the chosen audio and nothing more from the source. */
    private fun playsFromTheLibrary() {
        server.offline = true
        val requests = server.requests.size
        assertNull(playback(manifestUrl).selectedAudioTrackId)
        openApp().use {
            compose.waitUntil(20_000) { exists(hasText(Title)) }
            compose.libraryAction("Details")
            val play = hasClickAction() and (hasText("Play") or hasText("Continue at", substring = true))
            compose.waitUntil(15_000) { exists(play) }
            compose.onNode(play).performClick()
            val expected = File(itemDirectory(item), AudioFile).canonicalPath
            awaitPlayer("the chosen audio playing") {
                playbackState == Player.STATE_READY && isPlaying && currentPosition >= 500 &&
                    playingAudioPath()?.let { File(it).canonicalPath } == expected &&
                    audioFormat?.sampleRate == ChosenSampleRate && videoFormat != null
            }
            instrumentation.runOnMainSync { assertNull(servicePlayer?.playerError) }
        }
        stopPlaybackServiceIfRunning()
        assertEquals("playback asked the server for something", requests, server.requests.size)
    }

    private fun awaitPlayer(what: String, condition: androidx.media3.exoplayer.ExoPlayer.() -> Boolean) {
        var seen = false
        var last = ""
        runCatching {
            compose.waitUntil(20_000) {
                instrumentation.runOnMainSync {
                    val player = servicePlayer
                    seen = player != null && player.condition()
                    last = player?.run {
                        "state=$playbackState playing=$isPlaying at=$currentPosition " +
                            "rate=${audioFormat?.sampleRate} file=${playingAudioPath()}"
                    } ?: "no player"
                }
                seen
            }
        }.onFailure { throw AssertionError("$what: $last", it) }
    }

    private fun download() = compose.onNodeWithText("Download")

    private fun scrollTo(matcher: androidx.compose.ui.test.SemanticsMatcher) =
        compose.onNodeWithTag(ChooseAgainListTag).performScrollToNode(matcher)

    private fun pick(name: String) {
        compose.waitUntil(20_000) { runCatching { scrollTo(hasText(name)) }.isSuccess }
        compose.onNodeWithText(name).performClick()
    }

    private fun mediaRequests() = server.requests.filter { it != ManifestFile }

    private fun assertSavedVideo() =
        assertArrayEquals(asset(Video), File(itemDirectory(item), VideoFile).readBytes())

    /** The download's stored plan and state, read while no activity of the app is open. */
    private fun records(): List<String> =
        SQLiteDatabase.openDatabase(database.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery(
                "SELECT j.job_id, w.plan_json, j.state_json, j.bytes_downloaded, j.attempt, j.error_json " +
                    "FROM download_jobs j JOIN download_work_items w ON w.job_id = j.job_id",
                null,
            ).use { rows ->
                buildList {
                    while (rows.moveToNext()) add((0 until rows.columnCount).joinToString("|") { rows.getString(it) })
                }
            }
        }.also { assertEquals(1, it.size) }

    /** One video without sound, and the given files as streams of its original audio. */
    private fun manifest(vararg streams: Pair<String, Int>): ByteArray {
        val tracks = streams.map { (file, bitrate) ->
            JSONObject()
                .put("track_id", "en.1")
                .put("language", "en")
                .put("name", "English")
                .put("original", true)
                .put("stream", file)
                .put("bitrate_bps", bitrate)
                .put("file", file)
                .put("bytes", asset(file).size)
        }
        val video = JSONObject()
            .put("format_id", "v720")
            .put("width", 1280)
            .put("height", 720)
            .put("file", Video)
            .put("bytes", asset(Video).size)
        return JSONObject()
            .put("title", Title)
            .put("duration_ms", 20_000)
            .put("audio_tracks", JSONArray(tracks))
            .put("videos", JSONArray().put(video))
            .toString()
            .toByteArray()
    }

    private companion object {
        // As the core lays out a download the fixture source planned.
        const val VideoFile = "fixture/video.mp4"
        const val AudioFile = "fixture/audio.m4a"
        const val Video = "lang_video_20s.mp4"
        const val Gone = "lang_original_44k_20s.m4a"
        const val Chosen = "lang_aac_32k_20s.m4a"
        const val ChosenSampleRate = 32_000
        const val Higher = "lang_opus_20s.webm"
        const val LowerName = "M4A, 48 kbps"
        const val HigherName = "WEBM, 160 kbps"
        const val Stopped = "Stopped: choose again to continue"
    }
}
