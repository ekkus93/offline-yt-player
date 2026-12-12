package com.ekkus.offlineytplayer.ui

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.filters.SdkSuppress
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreSourceAnalysis
import com.ekkus.offlineytplayer.coregateway.CoreSourceQualityChoice
import com.ekkus.offlineytplayer.coregateway.CoreSourceSubtitleChoice
import com.ekkus.offlineytplayer.playback.LocalAudioTrack
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.LocalSubtitleTrack
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import com.ekkus.offlineytplayer.settings.AppearanceSetting
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@SdkSuppress(minSdkVersion = 29, maxSdkVersion = 29)
class ProductionComposeGoldenTest {
    @get:Rule
    val compose = createComposeRule()

    private val lightSettings = AppSettingsSnapshot(appearance = AppearanceSetting.Light)
    private val darkSettings = AppSettingsSnapshot(appearance = AppearanceSetting.Dark)

    @Test
    fun golden_library_empty() {
        setGoldenContent {
            LibraryScreen(onAdd = {}, onPlay = {}, state = LibraryScreenState.Ready(emptyList()), settings = lightSettings,
                onUpdateSettings = {},
                onQueryChanged = {},
            )
        }
        compose.onNodeWithText("No offline videos yet").assertIsDisplayed()
        assertGolden("library_empty")
    }

    @Test
    fun golden_library_populated() = libraryPopulated(AppearanceSetting.Light, "library_populated")

    @Test
    fun golden_library_populated_dark() = libraryPopulated(AppearanceSetting.Dark, "library_populated_dark")

    private fun libraryPopulated(theme: AppearanceSetting, name: String) {
        val rows = listOf(
            // A partly watched, playable item exercises the Continue watching card,
            // the duration badge and the watched-progress strip.
            LibraryRowModel(
                "sourdough", "Sourdough starter, day one", "1080p · 286 MB",
                videoPath = "/data/local/tmp/golden-sourdough.mp4",
                resumePositionMs = 5 * 60_000L, durationMs = 17 * 60_000L + 40_000L,
                thumbnailPath = goldenThumbnail("sourdough", 0xFF4F6AA8.toInt(), 0xFF1F6F69.toInt()),
                totalBytes = 286_000_000, quality = "1080p",
            ),
            LibraryRowModel(
                "boulder", "Bouldering footwork drills for beginners", "720p · 412 MB",
                videoPath = "/data/local/tmp/golden-boulder.mp4", durationMs = 18 * 60_000L + 4_000L,
                thumbnailPath = goldenThumbnail("boulder", 0xFF7A5BA8.toInt(), 0xFF2B4F8C.toInt()),
                totalBytes = 412_000_000, quality = "720p",
            ),
            LibraryRowModel(
                "lisbon", "Lisbon walking tour, Alfama at dawn", "1080p · 1.2 GB",
                videoPath = "/data/local/tmp/golden-lisbon.mp4", durationMs = 42 * 60_000L + 10_000L,
                thumbnailPath = goldenThumbnail("lisbon", 0xFFB5835B.toInt(), 0xFF276F68.toInt()),
                totalBytes = 1_200_000_000, quality = "1080p",
            ),
            LibraryRowModel(
                "sink", "Fixing a slow-draining sink", "720p · 168 MB", completed = false,
                durationMs = 7 * 60_000L + 32_000L,
                thumbnailPath = goldenThumbnail("sink", 0xFF3F7C76.toInt(), 0xFF5B76B5.toInt()),
            ),
        )
        setGoldenContent(theme = theme) {
            LibraryScreen(
                onAdd = {}, onPlay = {}, state = LibraryScreenState.Ready(rows), settings = settingsFor(theme),
                onUpdateSettings = {},
                onQueryChanged = {},
            )
        }
        compose.onNodeWithText("Continue watching", ignoreCase = true).assertIsDisplayed()
        awaitLibraryThumbnails()
        assertGolden(name)
    }

    @Test
    fun golden_add_invalid() {
        setGoldenContent {
            OfflineYTPlayerApp(initialSharedUrl = "not-a-video-url", sourceAnalysisGateway = RejectingSourceAnalysisGateway(), settingsSnapshot = lightSettings,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("Enter a supported YouTube video URL").assertIsDisplayed() }.isSuccess
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertGolden("add_invalid")
    }

    @Test
    fun golden_add_resolved() {
        setResolvedAddContent()
        assertGolden("add_resolved")
    }

    @Test
    fun golden_add_resolved_dark() {
        setResolvedAddContent(AppearanceSetting.Dark)
        assertGolden("add_resolved_dark")
    }

    @Test
    fun golden_download_setup_options() {
        setResolvedAddContent()
        compose.onNodeWithText("Options").performClick()
        compose.onNodeWithText("Quality choices").assertIsDisplayed()
        compose.waitForIdle()
        assertGolden("download_setup")
    }

    @Test
    fun golden_downloads_active() = downloadsActive(AppearanceSetting.Light, "downloads_active")

    @Test
    fun golden_downloads_active_dark() = downloadsActive(AppearanceSetting.Dark, "downloads_active_dark")

    @Test
    fun golden_downloads_failure() = downloadsFailure(AppearanceSetting.Light, "downloads_failure")

    @Test
    fun golden_downloads_failure_dark() = downloadsFailure(AppearanceSetting.Dark, "downloads_failure_dark")

    // Sizes, speed and time left use the production wording (toDownloadsScreenState).
    private fun downloadsActive(theme: AppearanceSetting, name: String) {
        setGoldenContent(theme = theme) {
            DownloadsScreen(state = DownloadsScreenState.Ready(listOf(
                DownloadRowModel("active", "Lisbon walking tour, Alfama at dawn", DownloadUiState.Active, 45, "540 MB of 1.2 GB", stateLabel = "Downloading", speedLabel = "2.4 MB/s", etaLabel = "4 min left"),
                DownloadRowModel("paused", "Knife skills: the rolling cut", DownloadUiState.Paused, 31, "96 MB of 310 MB", stateLabel = "Paused"),
                DownloadRowModel("done", "Bouldering footwork drills for beginners", DownloadUiState.Completed, 100, "412 MB", stateLabel = "Completed"),
            )))
        }
        compose.onNodeWithText("Lisbon walking tour, Alfama at dawn").assertIsDisplayed()
        assertGolden(name)
    }

    private fun downloadsFailure(theme: AppearanceSetting, name: String) {
        setGoldenContent(theme = theme) {
            DownloadsScreen(state = DownloadsScreenState.Ready(listOf(
                DownloadRowModel("failed", "Fixing a slow-draining sink", DownloadUiState.Failed, 37, "62 MB of 168 MB", error = "Network connection lost", stateLabel = "Failed", speedLabel = "Speed unavailable", etaLabel = "ETA unavailable"),
                DownloadRowModel("done", "Bouldering footwork drills for beginners", DownloadUiState.Completed, 100, "412 MB", stateLabel = "Completed"),
                DownloadRowModel("canceled", "Sourdough starter, day one", DownloadUiState.Canceled, 12, "34 MB of 286 MB", stateLabel = "Canceled"),
            )))
        }
        compose.onNodeWithText("Connection lost. It will resume on Wi-Fi.").assertIsDisplayed()
        assertGolden(name)
    }

    @Test
    fun golden_player() = player(AppearanceSetting.Light, "player")

    @Test
    fun golden_player_dark() = player(AppearanceSetting.Dark, "player_dark")

    // The media files do not exist, so playback never starts: the screenshot shows the
    // pre-roll art, the paused controls and no size line. The start position stays 0: a
    // later one is shown or not depending on when the failed controller reports.
    private fun player(theme: AppearanceSetting, name: String) {
        setGoldenContent(theme = theme) {
            PortraitPlayerScreen(
                asset = LocalPlaybackAsset(
                    videoPath = "/data/local/tmp/golden-video.mp4",
                    audioPath = "/data/local/tmp/golden-audio.m4a",
                    title = "Lisbon walking tour, Alfama at dawn",
                    subtitleTracks = listOf(LocalSubtitleTrack("/data/local/tmp/golden-en.vtt", "en", "English", "text/vtt")),
                    audioTracks = listOf(LocalAudioTrack("/data/local/tmp/golden-audio-en.m4a", "en", "Main")),
                ),
                settings = settingsFor(theme), onUpdateSettings = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Lisbon walking tour, Alfama at dawn").assertIsDisplayed()
        compose.waitForIdle()
        assertGolden(name)
    }

    @Test
    fun golden_settings_hub() = settingsHub(AppearanceSetting.Light, "settings_hub")

    @Test
    fun golden_settings_hub_dark() = settingsHub(AppearanceSetting.Dark, "settings_hub_dark")

    private fun settingsHub(theme: AppearanceSetting, name: String) {
        setGoldenContent(theme = theme) { OfflineYTPlayerApp(settingsSnapshot = settingsFor(theme),
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            ) }
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Tune downloads, playback, storage and appearance.").assertIsDisplayed()
        assertGolden(name)
    }

    @Test
    fun golden_smallest_supported_portrait() {
        setGoldenContent {
            LibraryScreen(onAdd = {}, onPlay = {}, state = LibraryScreenState.Ready(listOf(LibraryRowModel("compact", "Knife skills: the rolling cut", "720p · 310 MB", completed = false, durationMs = 9 * 60_000L + 15_000L))), settings = lightSettings,
                onUpdateSettings = {},
                onQueryChanged = {},
            )
        }
        compose.onNodeWithText("Knife skills: the rolling cut").assertIsDisplayed()
        assertGolden("smallest_portrait")
    }

    @Test
    fun golden_large_font_library() {
        setGoldenContent(fontScale = 1.30f) {
            LibraryScreen(onAdd = {}, onPlay = {}, state = LibraryScreenState.Ready(listOf(LibraryRowModel("large-font", "Fixing a slow-draining sink", "720p · 168 MB", completed = false, durationMs = 7 * 60_000L + 32_000L))), settings = lightSettings,
                onUpdateSettings = {},
                onQueryChanged = {},
            )
        }
        compose.onNodeWithText("Fixing a slow-draining sink").assertIsDisplayed()
        assertGolden("large_font_library")
    }

    @Test
    fun golden_large_font_settings() {
        setGoldenContent(fontScale = 1.30f) { OfflineYTPlayerApp(settingsSnapshot = lightSettings,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            ) }
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("About").assertIsDisplayed()
        assertGolden("large_font_settings")
    }

    private fun setResolvedAddContent(theme: AppearanceSetting = AppearanceSetting.Light) {
        setGoldenContent(theme = theme) {
            OfflineYTPlayerApp(initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ", sourceAnalysisGateway = GoldenSourceAnalysisGateway(), settingsSnapshot = settingsFor(theme),
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText(GoldenSourceTitle).assertIsDisplayed() }.isSuccess }
    }

    private fun settingsFor(theme: AppearanceSetting) = if (theme == AppearanceSetting.Dark) darkSettings else lightSettings

    private fun setGoldenContent(fontScale: Float = 1.0f, theme: AppearanceSetting = AppearanceSetting.Light, content: @Composable () -> Unit) {
        compose.setContent {
            val deviceDensity = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density = deviceDensity, fontScale = fontScale)) {
                OfflineYTPlayerTheme(theme) { Surface(modifier = Modifier.fillMaxSize()) { content() } }
            }
        }
        compose.waitForIdle()
    }

    /** Thumbnails decode off the main thread: wait until every one on screen has its image. */
    private fun awaitLibraryThumbnails() {
        compose.waitUntil(5_000) {
            val shown = compose.onAllNodesWithTag(LibraryThumbnailTag, useUnmergedTree = true).fetchSemanticsNodes().size
            val loaded = compose.onAllNodesWithTag(LibraryThumbnailLoadedTag, useUnmergedTree = true).fetchSemanticsNodes().size
            shown > 0 && loaded == shown
        }
        compose.waitForIdle()
    }

    /**
     * Soft two-glow art like the design's thumbnails, drawn in software and written as a
     * lossless PNG so the decoded pixels are the same on every run.
     */
    private fun goldenThumbnail(name: String, glowA: Int, glowB: Int): String {
        val bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(AndroidColor.rgb(28, 32, 44))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = RadialGradient(235f, 55f, 150f, glowA, AndroidColor.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 320f, 180f, paint)
        paint.shader = RadialGradient(65f, 145f, 130f, glowB, AndroidColor.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 320f, 180f, paint)
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "golden-thumbnail-$name.png")
        FileOutputStream(file).use { stream -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) }
        return file.absolutePath
    }

    private fun assertGolden(name: String) {
        compose.waitForIdle()
        val bitmap = compose.onRoot(useUnmergedTree = true).captureToImage().asAndroidBitmap()
        val outputDirectory = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "goldens").apply { mkdirs() }
        val output = File(outputDirectory, "$name.png")
        FileOutputStream(output).use { stream -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "Failed to encode golden screenshot $name" } }
        val actual = bitmapRasterSha256(bitmap)
        File(outputDirectory, "golden-raster-sha256.txt").appendText("$name=$actual\n")
        persistGoldenEvidence(output, name, actual)
        val expected = expectedHashes.getValue(name)
        assertTrue("Golden '$name' changed. Review the PNG artifact before updating pinned raster SHA-256 variants. actual=$actual expected=${expected.sorted()}", actual in expected)
    }

    private fun persistGoldenEvidence(output: File, name: String, actual: String) {
        // Golden smoke runs on API 29. Instrumentation must publish as the app,
        // not via UiAutomation shell/run-as: those identities cannot reliably
        // traverse app-scoped external storage on the emulator.
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "Golden evidence export requires Android API 29 or later"
        }
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val destination = Environment.DIRECTORY_DOWNLOADS + "/offline-yt-player-goldens/"

        fun publish(filename: String, mimeType: String, bytes: ByteArray) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, destination)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)) {
                "MediaStore refused golden export: $filename"
            }
            try {
                val stream = checkNotNull(resolver.openOutputStream(uri)) {
                    "Cannot open MediaStore golden export: $filename"
                }
                stream.use { it.write(bytes) }
                val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                check(resolver.update(uri, published, null, null) == 1) {
                    "Cannot publish golden export: $filename"
                }
            } catch (failure: Exception) {
                resolver.delete(uri, null, null)
                throw failure
            }
        }

        publish("$name.png", "image/png", output.readBytes())
        publish("$name.sha256", "text/plain", "$name=$actual\n".toByteArray(Charsets.UTF_8))
    }

    private fun bitmapRasterSha256(bitmap: Bitmap): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun updateInt(value: Int) {
            digest.update(((value ushr 24) and 0xff).toByte()); digest.update(((value ushr 16) and 0xff).toByte()); digest.update(((value ushr 8) and 0xff).toByte()); digest.update((value and 0xff).toByte())
        }
        updateInt(bitmap.width); updateInt(bitmap.height)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        pixels.forEach(::updateInt)
        return digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    companion object {
        private val expectedHashes = mapOf(
            "library_empty" to setOf("c9e0768433ce23945710711e308b10b43e070f982ac8917a5673b2cb9aa2620c", "1ceb65f46650b1d042633788701ac9165f1e2fb8f23997eb96ae09ceafc50346"),
            "library_populated" to setOf("5087272464f8b531e08165fecdfeb86c6241783bcb2d3b6b3f6da51e22dd371f"),
            "add_invalid" to setOf("2add4cca082f59138ef252653ccaace86726b8d4b0c2831d8da0d69e1918f504"),
            "add_resolved" to setOf("b584ea3bb478e66de8c052840312d30c2318b5a916ac84dd43d33b950e166350"),
            "download_setup" to setOf("2ff684f2ea2ced44e3e93a53482e1dd58f8595255b795bf22c39fd693740b50b"),
            "downloads_active" to setOf("bdfe6f9ab6df3ef04ff8518b90fb6582a326eacd8161decec2b06a3894d8c0ba"),
            "downloads_failure" to setOf("aaf5b0fa2054e668251f90579383a64b3ce85e472ee429a42d75df190347f29d"),
            "player" to setOf("5e9e0a50bc04ee1de62511120cd95d22f44f7a3a1415bffdface733325371ff8"),
            "settings_hub" to setOf("2166b97409430466b38d4dcb2f2b44f51a6d7a89151f9a8fe50358d449050751"),
            "smallest_portrait" to setOf("8989ed05a11544475d4d11db3e26febb5dc86a0f1dad5dd8114406fecdb3e5d5"),
            "large_font_library" to setOf("c78c6609ed6a639bd57d43573232e91aeea1370a0afa255687617d191d049caf"),
            "large_font_settings" to setOf("11d9e029cb14edec8746c8df6eb320db6adb22c80f7a93d25ccd843715762073"),
            "library_populated_dark" to setOf("56fa6d50834b1dfed54c847f03466e12659c89262b93d98f57f0bc84467a27f8"),
            "add_resolved_dark" to setOf("435027434a257dfef9a4cd75519f73535f43c4bd8e4c4926c4e283384e6d0cae"),
            "downloads_active_dark" to setOf("a875b4b0ab179d9c8391dc00ec43b8ea37fb3eac2539d836c6c8387f52a50bae"),
            "downloads_failure_dark" to setOf("ce31e780f19c9073fdd54cf82d922eed7478da1f30da7c3076f417e543b9425c"),
            "player_dark" to setOf("86e482950017542d7bd6ff7cd2fd6692ea0174c1902ab0a102ae880cc9c655e7"),
            "settings_hub_dark" to setOf("70949a252934e6a09af8d378d3db22ed261070aa5a4be41df355257c32d5c6fc"),
        )
    }
}

private const val GoldenSourceTitle = "Bouldering footwork drills for beginners"

// No thumbnail URL: the card draws its placeholder art without any network attempt.
private class GoldenSourceAnalysisGateway(
    private val analysis: CoreSourceAnalysis = CoreSourceAnalysis(
        sourceUrl = "https://youtu.be/dQw4w9WgXcQ", title = GoldenSourceTitle, durationMs = 18 * 60_000L + 4_000L,
        thumbnailUrl = null, qualityLabel = "720p", estimatedBytes = 412_000_000,
        qualityOptions = listOf(
            CoreSourceQualityChoice("1080p", 780_000_000), CoreSourceQualityChoice("720p", 412_000_000),
            CoreSourceQualityChoice("480p", 220_000_000), CoreSourceQualityChoice("Audio only", 18_000_000),
        ),
        subtitleOptions = listOf(CoreSourceSubtitleChoice("en", "en", "English", "vtt", false)),
        sourceProvider = "youtube",
    ),
) : AppSourceAnalysisGateway {
    override fun analyze(sourceUrl: String): CoreGatewayResult<CoreSourceAnalysis> = CoreGatewayResult(value = analysis, error = null)
    override fun close() = Unit
}

private class RejectingSourceAnalysisGateway : AppSourceAnalysisGateway {
    override fun analyze(sourceUrl: String): CoreGatewayResult<CoreSourceAnalysis> = CoreGatewayResult(value = null, error = CoreGatewayError(kind = "invalid_fixture", message = "Invalid fixture URL", retryable = false))
    override fun close() = Unit
}
