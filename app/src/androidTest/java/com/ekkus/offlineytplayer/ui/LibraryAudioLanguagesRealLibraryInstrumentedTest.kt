package com.ekkus.offlineytplayer.ui

import android.Manifest
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.MainActivity
import com.ekkus.offlineytplayer.MainActivityDependencyOverrides
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreLibraryPlaybackAsset
import com.ekkus.offlineytplayer.coregateway.CoreSourceAnalysis
import com.ekkus.offlineytplayer.coregateway.CoreSourceAudioTrack
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiCoreGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiLibraryDetailsGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiLibraryPlaybackGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiSourceAnalysisGateway
import com.ekkus.offlineytplayer.downloads.DownloadForegroundService
import com.ekkus.offlineytplayer.playback.PlaybackSessionService
import com.ekkus.offlineytplayer.playback.stopPlaybackServiceIfRunning
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Audio languages page of a real Library row (ADR 0008): the app, its database, its download
 * worker and its core are the production ones, and the media comes from a server on this device.
 * The videos are downloaded from plans written into the database, as the core stores them.
 *
 * Only a YouTube source names extra languages in a release, so the first two tests replace one
 * thing: the languages offered come from a fake analysis gateway. The core resolves the source
 * again itself to add one, so there the page's "add" is refused; the second test checks that,
 * then queues the language download the core would have queued and lets the app run it.
 *
 * The third test replaces nothing and adds a language from the page. It needs a core built with
 * `cargo build -p offline-yt-core --features fixture-sources`, whose extra source reads the
 * offered languages from a manifest on this device, and is skipped with any other core.
 */
@RunWith(AndroidJUnit4::class)
class LibraryAudioLanguagesRealLibraryInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val database = File(context.filesDir, "offline-yt-player.sqlite3")
    private val server = MediaServer()
    private val analyzed = CopyOnWriteArrayList<String>()

    @Volatile
    private var servicePlayer: ExoPlayer? = null

    @Before
    fun setUp() {
        System.loadLibrary("offline_yt_core")
        stopPlaybackServiceIfRunning()
        deleteLibrary()
        PlaybackSessionService.playerCreationObserver = { servicePlayer = it }
        // Scheduling a download makes the app ask for this, and the dialog would cover it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        MainActivityDependencyOverrides.installForInstrumentation(
            sourceFactory = { OfferingSource() },
            controlsFactory = { GeneratedUniffiDownloadControlGateway.open(it) },
        )
        // Creates the schema the plans below are written into.
        GeneratedUniffiDownloadControlGateway.open(database.absolutePath).close()
    }

    @After
    fun tearDown() {
        MainActivityDependencyOverrides.clearForInstrumentation()
        PlaybackSessionService.playerCreationObserver = null
        context.stopService(Intent(context, DownloadForegroundService::class.java))
        stopPlaybackServiceIfRunning()
        server.close()
        deleteLibrary()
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

    private fun openApp(): ActivityScenario<MainActivity> = ActivityScenario.launch(MainActivity::class.java)

    private fun openAudioLanguages(summary: String) {
        compose.waitUntil(20_000) { exists(hasText(Title)) }
        compose.libraryAction("Details")
        awaitText(summary)
        compose.onNodeWithText("Audio languages").performClick()
        compose.waitUntil(10_000) { exists(isToggleable() and hasText("English")) }
    }

    private fun row(language: String) = compose.onNode(isToggleable() and hasText(language))

    private fun awaitRow(language: String) =
        compose.waitUntil(10_000) { exists(isToggleable() and hasText(language)) }

    private fun awaitText(text: String) = compose.waitUntil(15_000) { exists(hasText(text)) }

    /** False, not a failure, while a just-launched activity has not composed yet. */
    private fun exists(matcher: SemanticsMatcher): Boolean =
        runCatching { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    private fun awaitSampleRate(rate: Int) {
        var seen: Int? = null
        compose.waitUntil(20_000) {
            instrumentation.runOnMainSync { seen = servicePlayer?.audioFormat?.sampleRate }
            seen == rate
        }
    }

    private fun awaitCompleted(jobId: String) {
        var state: CoreDownloadState? = null
        val deadline = SystemClock.elapsedRealtime() + 60_000
        while (SystemClock.elapsedRealtime() < deadline) {
            state = downloads().firstOrNull { it.first == jobId }?.second
            if (state == CoreDownloadState.COMPLETED || state == CoreDownloadState.FAILED) break
            SystemClock.sleep(100)
        }
        assertEquals("download of $jobId", CoreDownloadState.COMPLETED, state)
    }

    private fun downloads(): List<Pair<String, CoreDownloadState>> =
        GeneratedUniffiCoreGateway.open(database.absolutePath).use { core ->
            val queue = core.listDownloadQueue()
            assertNull(queue.error)
            requireNotNull(queue.value).map { it.jobId to it.state }
        }

    private fun playback(item: String): CoreLibraryPlaybackAsset =
        GeneratedUniffiLibraryPlaybackGateway.open(database.absolutePath).use { gateway ->
            val assets = gateway.listPlaybackAssets()
            assertNull(assets.error)
            requireNotNull(assets.value).single { it.itemId == item }.also { assertTrue(it.playable) }
        }

    /** Asset rows of the item, read off the main thread through the production details call. */
    private fun assetIds(item: String): List<String> =
        GeneratedUniffiLibraryDetailsGateway.open(database.absolutePath).use { gateway ->
            val details = gateway.getDetails(item)
            assertNull(details.error)
            requireNotNull(details.value).assets.map { it.assetId }.sorted()
        }

    private fun itemDirectory(item: String) = File(context.filesDir, "items/$item")

    private fun assertFiles(item: String, vararg expected: String) {
        val directory = itemDirectory(item)
        val found = directory.walkTopDown().filter(File::isFile).map { it.relativeTo(directory).path }.sorted().toList()
        assertEquals(expected.toList(), found)
    }

    private fun asset(name: String): ByteArray =
        instrumentation.context.assets.open("playback/$name").use { it.readBytes() }

    private fun size(fixture: String) = DisplayFormat.bytes(asset(fixture).size.toLong())

    private fun planAsset(
        item: String,
        id: String,
        kind: String,
        fixture: String,
        file: String,
        mime: String,
        label: Triple<String, String, String>? = null,
    ): JSONObject = JSONObject()
        .put("asset_id", id)
        .put("kind", kind)
        .put("url", server.url(fixture))
        .put("relative_path", "items/$item/$file")
        .put("expected_bytes", asset(fixture).size)
        .put("expected_sha256", JSONObject.NULL)
        .put("mime_type", mime)
        .apply {
            label?.let { (language, track, name) ->
                put("audio_label", JSONObject().put("language", language).put("track_id", track).put("display_name", name))
            }
        }

    private fun video(item: String) =
        planAsset(item, "video", "Video", "lang_video_20s.mp4", "video.mp4", "video/mp4")

    private fun original(item: String) = planAsset(
        item, "audio", "Audio", "lang_original_44k_20s.m4a", "audio.m4a", "audio/mp4", Triple("en", "en.1", "English"),
    )

    private fun french(item: String) = planAsset(
        item, "audio:fr:fr.1", "Audio", FrenchFixture, "audio/fr.1.m4a", "audio/mp4", Triple("fr", "fr.1", "French"),
    )

    private fun german(item: String) = planAsset(
        item, "audio:de:de.1", "Audio", GermanFixture, "audio/de.1.webm", "audio/webm", Triple("de", "de.1", "German"),
    )

    private fun canonicalUrl(item: String) = "https://fixture.invalid/watch/$item"

    /** Writes a queued download the way the core stores one. No native call may be running. */
    private fun seedDownload(
        jobId: String,
        item: String,
        assets: List<JSONObject>,
        sourceUrl: String = canonicalUrl(item),
    ) {
        val plan = JSONObject()
            .put(
                "source",
                JSONObject().put("provider", "fixture").put("media_id", item).put("canonical_url", sourceUrl),
            )
            .put("title", Title)
            .put("duration_ms", 20_000)
            .put(
                "quality",
                JSONObject()
                    .put("choice_id", "fixture")
                    .put("label", "720p")
                    .put("estimated_bytes", JSONObject.NULL)
                    .put("video_height", 720)
                    .put("audio_only", false)
                    .put("compatibility", "RequiresSeparateAssets"),
            )
            .put("assets", JSONArray(assets))
        SQLiteDatabase.openDatabase(database.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS download_work_items " +
                    "(job_id TEXT PRIMARY KEY, plan_json TEXT NOT NULL, created_at_epoch_ms INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS download_presentations (job_id TEXT PRIMARY KEY, display_title TEXT NOT NULL)",
            )
            db.execSQL(
                "INSERT INTO download_jobs(job_id, state_json, bytes_downloaded, total_bytes, attempt, " +
                    "retry_at_epoch_ms, error_json) VALUES(?, ?, 0, NULL, 0, NULL, NULL)",
                arrayOf<Any>(jobId, "\"Queued\""),
            )
            db.execSQL(
                "INSERT INTO download_work_items(job_id, plan_json, created_at_epoch_ms) VALUES(?, ?, ?)",
                arrayOf<Any>(jobId, plan.toString(), 1_700_000_000_000L),
            )
            db.execSQL(
                "INSERT INTO download_presentations(job_id, display_title) VALUES(?, ?)",
                arrayOf<Any>(jobId, Title),
            )
        }
    }

    private fun deleteLibrary() {
        context.filesDir.listFiles()?.forEach { file ->
            if (file.name == "items" || file.name.startsWith(database.name)) file.deleteRecursively()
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

    /** Serves the packaged media fixtures on the loopback interface until closed. */
    private inner class MediaServer {
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val requests = CopyOnWriteArrayList<String>()

        @Volatile
        var manifest: ByteArray? = null

        /** While set and not counted down, the German file is requested but not sent. */
        @Volatile
        var holdGerman: CountDownLatch? = null

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) {
                        client.use {
                            val reader = it.getInputStream().bufferedReader()
                            val path = reader.readLine()?.split(' ')?.getOrNull(1) ?: return@use
                            while (!reader.readLine().isNullOrEmpty()) Unit
                            val file = path.removePrefix("/")
                            requests += file
                            if (file == GermanFixture) holdGerman?.await(60, TimeUnit.SECONDS)
                            val body = if (file == ManifestFile) checkNotNull(manifest) else asset(file)
                            it.getOutputStream().apply {
                                write(
                                    "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                                        .toByteArray(),
                                )
                                write(body)
                                flush()
                            }
                        }
                    }
                }
            }
        }

        fun url(fixture: String) = "http://127.0.0.1:${socket.localPort}/$fixture"

        fun close() = socket.close()
    }

    private companion object {
        const val Title = "Dubbed fixture video"
        const val FrenchFixture = "lang_aac_32k_20s.m4a"
        const val GermanFixture = "lang_opus_20s.webm"
        const val ManifestFile = "video.oyp-dubbed.mp4"
        const val OriginalSampleRate = 44_100
        const val GermanSampleRate = 48_000

        /** Unlike any fixture's size, so the offered row cannot be mistaken for a stored one. */
        const val OfferedGermanBytes = 7_700_000L
    }
}
