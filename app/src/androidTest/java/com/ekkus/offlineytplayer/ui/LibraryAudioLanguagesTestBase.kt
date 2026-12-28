package com.ekkus.offlineytplayer.ui

import android.Manifest
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.MainActivity
import com.ekkus.offlineytplayer.MainActivityDependencyOverrides
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreLibraryPlaybackAsset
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule

/**
 * What the Audio languages tests of a real Library row share (ADR 0008): the app's own database,
 * download worker and core, media served from this device, and downloads seeded the way the core
 * stores them.
 */
abstract class LibraryAudioLanguagesTestBase {
    @get:Rule
    val compose = createEmptyComposeRule()

    protected val instrumentation = InstrumentationRegistry.getInstrumentation()
    protected val context = instrumentation.targetContext
    protected val database = File(context.filesDir, "offline-yt-player.sqlite3")
    protected val server = MediaServer()

    /** The playback service's own player. */
    @Volatile
    protected var servicePlayer: ExoPlayer? = null
        private set

    /** Production gateways unless a test class replaces one. */
    protected open fun installOverrides() = Unit

    /**
     * True for a class whose tests are phases run in separate processes on one library. Nothing is
     * then deleted around a test.
     */
    protected open val keepsLibrary: Boolean = false

    @Before
    fun setUp() {
        System.loadLibrary("offline_yt_core")
        stopPlaybackServiceIfRunning()
        if (!keepsLibrary) deleteLibrary()
        PlaybackSessionService.playerCreationObserver = { servicePlayer = it }
        // Scheduling a download makes the app ask for this, and the dialog would cover it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        installOverrides()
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
        if (!keepsLibrary) deleteLibrary()
    }

    protected fun openApp(): ActivityScenario<MainActivity> = ActivityScenario.launch(MainActivity::class.java)

    protected fun openAudioLanguages(summary: String) {
        compose.waitUntil(20_000) { exists(hasText(Title)) }
        compose.libraryAction("Details")
        awaitSummary(summary)
        compose.onNodeWithText("Audio languages").performClick()
        awaitRow("English")
    }

    protected fun row(language: String) = compose.onNode(isToggleable() and hasText(language))

    protected fun awaitRow(language: String) =
        awaitShown("the $language row", 10_000, isToggleable() and hasText(language))

    protected fun awaitText(text: String) = awaitShown("\"$text\"", 15_000, hasText(text))

    /** The Audio languages row reads out every name, also when it has room to show only a count. */
    protected fun awaitSummary(names: String) =
        awaitShown("the summary $names", 15_000, hasContentDescription("Audio languages, $names"))

    /** Fails with what the screen showed instead and what was requested, which a CI log keeps. */
    private fun awaitShown(what: String, timeoutMs: Long, matcher: SemanticsMatcher) {
        try {
            compose.waitUntil(timeoutMs) { exists(matcher) }
        } catch (timeout: ComposeTimeoutException) {
            val shown = runCatching {
                compose.onAllNodes(SemanticsMatcher("any node") { true }, useUnmergedTree = true).fetchSemanticsNodes()
                    .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString() }
            }
            throw AssertionError("Waited $timeoutMs ms for $what. Shown: $shown. Requested: ${server.requests}", timeout)
        }
    }

    /** False, not a failure, while a just-launched activity has not composed yet. */
    protected fun exists(matcher: SemanticsMatcher): Boolean =
        runCatching { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    protected fun awaitSampleRate(rate: Int) {
        var seen: Int? = null
        compose.waitUntil(20_000) {
            instrumentation.runOnMainSync { seen = servicePlayer?.audioFormat?.sampleRate }
            seen == rate
        }
    }

    protected fun awaitCompleted(jobId: String) {
        var state: CoreDownloadState? = null
        val deadline = SystemClock.elapsedRealtime() + 60_000
        while (SystemClock.elapsedRealtime() < deadline) {
            state = downloads().firstOrNull { it.first == jobId }?.second
            if (state == CoreDownloadState.COMPLETED || state == CoreDownloadState.FAILED) break
            SystemClock.sleep(100)
        }
        assertEquals("download of $jobId", CoreDownloadState.COMPLETED, state)
    }

    protected fun downloads(): List<Pair<String, CoreDownloadState>> =
        GeneratedUniffiCoreGateway.open(database.absolutePath).use { core ->
            val queue = core.listDownloadQueue()
            assertNull(queue.error)
            requireNotNull(queue.value).map { it.jobId to it.state }
        }

    protected fun playback(item: String): CoreLibraryPlaybackAsset =
        GeneratedUniffiLibraryPlaybackGateway.open(database.absolutePath).use { gateway ->
            val assets = gateway.listPlaybackAssets()
            assertNull(assets.error)
            requireNotNull(assets.value).single { it.itemId == item }.also { assertTrue(it.playable) }
        }

    /** Asset rows of the item, read off the main thread through the production details call. */
    protected fun assetIds(item: String): List<String> =
        GeneratedUniffiLibraryDetailsGateway.open(database.absolutePath).use { gateway ->
            val details = gateway.getDetails(item)
            assertNull(details.error)
            requireNotNull(details.value).assets.map { it.assetId }.sorted()
        }

    protected fun itemDirectory(item: String) = File(context.filesDir, "items/$item")

    /**
     * The item's files by path. A download is recorded as complete just before its hidden
     * transfer files go, so those get a moment; one that stays is returned with the rest.
     */
    protected fun itemFiles(item: String): Map<String, File> {
        val directory = itemDirectory(item)
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (true) {
            val files = directory.walkTopDown().filter(File::isFile).toList()
            if (files.none { it.name.startsWith(".") } || SystemClock.elapsedRealtime() >= deadline) {
                return files.associateBy { it.relativeTo(directory).path }
            }
            SystemClock.sleep(50)
        }
    }

    protected fun assertFiles(item: String, vararg expected: String) =
        assertEquals(expected.toList(), itemFiles(item).keys.sorted())

    protected fun asset(name: String): ByteArray =
        instrumentation.context.assets.open("playback/$name").use { it.readBytes() }

    protected fun size(fixture: String) = DisplayFormat.bytes(asset(fixture).size.toLong())

    protected fun planAsset(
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

    protected fun video(item: String) =
        planAsset(item, "video", "Video", "lang_video_20s.mp4", "video.mp4", "video/mp4")

    protected fun original(item: String) = planAsset(
        item, "audio", "Audio", "lang_original_44k_20s.m4a", "audio.m4a", "audio/mp4", Triple("en", "en.1", "English"),
    )

    protected fun french(item: String) = planAsset(
        item, "audio:fr:fr.1", "Audio", FrenchFixture, "audio/fr.1.m4a", "audio/mp4", Triple("fr", "fr.1", "French"),
    )

    protected fun german(item: String) = planAsset(
        item, "audio:de:de.1", "Audio", GermanFixture, "audio/de.1.webm", "audio/webm", Triple("de", "de.1", "German"),
    )

    protected fun canonicalUrl(item: String) = "https://fixture.invalid/watch/$item"

    /** Writes a queued download the way the core stores one. No native call may be running. */
    protected fun seedDownload(
        jobId: String,
        item: String,
        assets: List<JSONObject>,
        sourceUrl: String = canonicalUrl(item),
        audioOnly: Boolean = false,
        title: String = Title,
    ) {
        val plan = JSONObject()
            .put(
                "source",
                JSONObject().put("provider", "fixture").put("media_id", item).put("canonical_url", sourceUrl),
            )
            .put("title", title)
            .put("duration_ms", 20_000)
            .put(
                "quality",
                JSONObject()
                    .put("choice_id", if (audioOnly) "audio-only" else "fixture")
                    .put("label", if (audioOnly) "Audio only" else "720p")
                    .put("estimated_bytes", JSONObject.NULL)
                    .put("video_height", if (audioOnly) JSONObject.NULL else 720)
                    .put("audio_only", audioOnly)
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
                arrayOf<Any>(jobId, title),
            )
        }
    }

    protected fun deleteLibrary() {
        AudioLanguageChanges.forgetProcessForTests(context, clearStorage = true)
        SubtitleChanges.forgetProcessForTests()
        context.filesDir.listFiles()?.forEach { file ->
            if (file.name == "items" || file.name.startsWith(database.name)) file.deleteRecursively()
        }
    }

    /** A download of a link owns the directory named after that link. */
    protected fun itemOf(manifestUrl: String) =
        "by-job-" + MessageDigest.getInstance("SHA-256").digest(manifestUrl.toByteArray())
            .joinToString("") { "%02x".format(it) }

    /** Skips on a core without the test-only source, which is every core not built for this. */
    protected fun assumeFixtureSource(manifestUrl: String) {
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

    /** Serves the packaged media fixtures on the loopback interface until closed. */
    protected inner class MediaServer {
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val requests = CopyOnWriteArrayList<String>()

        /** While null, asking for the manifest is answered with a server error. */
        @Volatile
        var manifest: ByteArray? = null

        /** While set, every connection is closed unanswered, as with no network. */
        @Volatile
        var offline = false

        /** While set and not counted down, the German file is requested but not sent. */
        @Volatile
        var holdGerman: CountDownLatch? = null

        /** Asked as each file is requested; a status line it returns is the answer, with no body. */
        @Volatile
        var refusal: (String) -> String? = { null }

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
                            if (offline) return@use
                            if (file == GermanFixture) holdGerman?.await(60, TimeUnit.SECONDS)
                            val refused = refusal(file)
                            val found = when {
                                refused != null -> null
                                file == ManifestFile -> manifest
                                else -> asset(file)
                            }
                            val status = refused ?: if (found == null) "500 Internal Server Error" else "200 OK"
                            val body = found ?: ByteArray(0)
                            it.getOutputStream().apply {
                                write(
                                    "HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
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

    protected companion object {
        const val Title = "Dubbed fixture video"
        const val FrenchFixture = "lang_aac_32k_20s.m4a"
        const val GermanFixture = "lang_opus_20s.webm"
        const val ManifestFile = "video.oyp-dubbed.mp4"
        const val OriginalSampleRate = 44_100
        const val GermanSampleRate = 48_000
    }
}
