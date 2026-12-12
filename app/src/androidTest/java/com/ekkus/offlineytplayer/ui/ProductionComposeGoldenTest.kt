package com.ekkus.offlineytplayer.ui

import android.content.ContentValues
import android.graphics.Bitmap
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
    fun golden_library_populated() {
        setGoldenContent {
            LibraryScreen(
                onAdd = {}, onPlay = {},
                state = LibraryScreenState.Ready(listOf(
                    // A partly watched, playable item exercises the Continue watching card,
                    // the duration badge and the watched-progress strip.
                    LibraryRowModel(
                        "one", "Fixture one", "720p · 0:42",
                        videoPath = "/data/local/tmp/golden-fixture-one.mp4",
                        resumePositionMs = 12_000, durationMs = 42_000,
                    ),
                    LibraryRowModel("two", "Fixture two", "1080p · 1:23", completed = false, durationMs = 83_000),
                )), settings = lightSettings,
            
                onUpdateSettings = {},
                onQueryChanged = {},
            )
        }
        compose.onNodeWithText("Continue watching", ignoreCase = true).assertIsDisplayed()
        compose.onNodeWithText("Fixture two").assertIsDisplayed()
        assertGolden("library_populated")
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
        compose.onNodeWithText("Fixture source").assertIsDisplayed()
        assertGolden("add_resolved")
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
    fun golden_downloads_active() {
        setGoldenContent {
            DownloadsScreen(state = DownloadsScreenState.Ready(listOf(
                DownloadRowModel("active", "Lisbon walking tour, Alfama at dawn", DownloadUiState.Active, 45, "540 / 1200 MB", stateLabel = "Downloading", speedLabel = "2.4 MB/s", etaLabel = "ETA 4m"),
                DownloadRowModel("paused", "Knife skills: the rolling cut", DownloadUiState.Paused, 31, "96 / 310 MB", stateLabel = "Paused"),
                DownloadRowModel("done", "Bouldering footwork drills for beginners", DownloadUiState.Completed, 100, "812 MB", stateLabel = "Completed"),
            )))
        }
        compose.onNodeWithText("Lisbon walking tour, Alfama at dawn").assertIsDisplayed()
        assertGolden("downloads_active")
    }

    @Test
    fun golden_downloads_failure() {
        setGoldenContent {
            DownloadsScreen(state = DownloadsScreenState.Ready(listOf(
                DownloadRowModel("failed", "Fixing a slow-draining sink", DownloadUiState.Failed, 37, "37 / 100 MB", error = "Network connection lost", stateLabel = "Failed", speedLabel = "Speed unavailable", etaLabel = "ETA unavailable"),
                DownloadRowModel("done", "Bouldering footwork drills for beginners", DownloadUiState.Completed, 100, "812 MB", stateLabel = "Completed"),
                DownloadRowModel("canceled", "Sourdough starter, day one", DownloadUiState.Canceled, 12, "12 / 240 MB", stateLabel = "Canceled"),
            )))
        }
        compose.onNodeWithText("Connection lost. It will resume on Wi-Fi.").assertIsDisplayed()
        assertGolden("downloads_failure")
    }

    @Test
    fun golden_player() {
        setGoldenContent {
            PortraitPlayerScreen(
                asset = LocalPlaybackAsset(
                    videoPath = "/data/local/tmp/golden-video.mp4",
                    audioPath = "/data/local/tmp/golden-audio.m4a",
                    title = "Fixture player",
                    subtitleTracks = listOf(LocalSubtitleTrack("/data/local/tmp/golden-en.vtt", "en", "English", "text/vtt")),
                    audioTracks = listOf(LocalAudioTrack("/data/local/tmp/golden-audio-en.m4a", "en", "Main")),
                ),
                settings = lightSettings, onUpdateSettings = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Fixture player").assertIsDisplayed()
        compose.waitForIdle()
        assertGolden("player")
    }

    @Test
    fun golden_settings_hub() {
        setGoldenContent { OfflineYTPlayerApp(settingsSnapshot = lightSettings,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            ) }
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Tune downloads, playback, storage and appearance.").assertIsDisplayed()
        assertGolden("settings_hub")
    }

    @Test
    fun golden_smallest_supported_portrait() {
        setGoldenContent {
            LibraryScreen(onAdd = {}, onPlay = {}, state = LibraryScreenState.Ready(listOf(LibraryRowModel("compact", "Compact fixture", "720p · 0:42", completed = false))), settings = lightSettings,
                onUpdateSettings = {},
                onQueryChanged = {},
            )
        }
        compose.onNodeWithText("Compact fixture").assertIsDisplayed()
        assertGolden("smallest_portrait")
    }

    @Test
    fun golden_large_font_library() {
        setGoldenContent(fontScale = 1.30f) {
            LibraryScreen(onAdd = {}, onPlay = {}, state = LibraryScreenState.Ready(listOf(LibraryRowModel("large-font", "Large-font fixture", "720p · 0:42", completed = false))), settings = lightSettings,
                onUpdateSettings = {},
                onQueryChanged = {},
            )
        }
        compose.onNodeWithText("Large-font fixture").assertIsDisplayed()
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

    private fun setResolvedAddContent() {
        setGoldenContent {
            OfflineYTPlayerApp(initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ", sourceAnalysisGateway = GoldenSourceAnalysisGateway(), settingsSnapshot = lightSettings,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Fixture source").assertIsDisplayed() }.isSuccess }
    }

    private fun setGoldenContent(fontScale: Float = 1.0f, content: @Composable () -> Unit) {
        compose.setContent {
            val deviceDensity = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density = deviceDensity, fontScale = fontScale)) {
                OfflineYTPlayerTheme(AppearanceSetting.Light) { Surface(modifier = Modifier.fillMaxSize()) { content() } }
            }
        }
        compose.waitForIdle()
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
            "library_populated" to setOf("30f508a38538aa83c8c019a20e420af8ffbd995949d371d1cce2478d496a3093", "af3287e8072470152f5d9ca6f755a5fdff28a65b7bfff758affc86287a1fd6e7"),
            "add_invalid" to setOf("fb2d1c26249d5b3d1bd7acd0968641ff5a4ddc736e21290c72ce0cafca676248", "ba1ceb2427e3e44a0a2e3c00ba35f86e8b95e0228c8c064ccb45e538287faeb4"),
            "add_resolved" to setOf("4fee5ebac48a91959c4f0f4b5bfc643a728ef75abe274fbba70820cc9e05b8e7", "1393c7fcf191bf39417928604329fab44075473c49d8d3adc0e605ad3d355e8d"),
            "download_setup" to setOf("d35ca9968f5446a3b407e430be37e30022fd81d46705e59b4dc21074d6c01601", "a5d73f400b065282f81c1473fec0bfb43f647e10a5121c2991c303bfd25f2123"),
            "downloads_active" to setOf("dce4722021f8abaffa632c1a8c5271be44190299fa5058907ccea54ad06af3ab", "5e8c2df5104639d5b0c0b03a8d740378e6ef4fbff533786d26f61a6418bc4328"),
            "downloads_failure" to setOf("a56e5e5c58229c20b3aa57bba6d28455f18db68c97e76f719b9bef866615faab", "814f6bcfe6b00850ddbf16735d6e0b94e0d19f554e452a6a1c134f2a71165637"),
            "player" to setOf("18bffb3fad83ed54ecb19aaa73d959efb00b057db4a20f40270ea10bfdf45edf", "fd316d3cb0ed793a3c485ede8da5ef045e607c86bb0b3d7200c311b848850294"),
            "settings_hub" to setOf("44d8499ef807188062093ade51e912496bf1c4b396ccf3d8061ec644a2062cd2", "bfda9fd31ffbcb05b87ea41d9051e0b3ae825f9ed24c7df412b07018d5d9c849"),
            "smallest_portrait" to setOf("1e47939a6018d8c5d21a15d876535755652cc575f021284b15624b833ccab098", "69fe741afcc5f5b57bc25cfabd8de00951035f97dd8eaf57a7cfe5816ff23712"),
            "large_font_library" to setOf("5b158403d121836fc05b43d22c0d11e1835433dfba92d7407c9361a57abc6c36", "324fc6b07f636631e500159974ebcf0c17e14c4505ae39f06bb8c21ae14ed62f"),
            "large_font_settings" to setOf("17bacc734098adcb731f719b6a32150646fdfd53dbe30c72dc931140d0022fb9"),
        )
    }
}

private class GoldenSourceAnalysisGateway(
    private val analysis: CoreSourceAnalysis = CoreSourceAnalysis(
        sourceUrl = "https://youtu.be/dQw4w9WgXcQ", title = "Fixture source", durationMs = 42_000,
        thumbnailUrl = "https://example.test/thumb.jpg", qualityLabel = "720p", estimatedBytes = 12L * 1024L * 1024L,
        qualityOptions = listOf(CoreSourceQualityChoice("720p", 12L * 1024L * 1024L), CoreSourceQualityChoice("Audio only", 2L * 1024L * 1024L)),
    ),
) : AppSourceAnalysisGateway {
    override fun analyze(sourceUrl: String): CoreGatewayResult<CoreSourceAnalysis> = CoreGatewayResult(value = analysis, error = null)
    override fun close() = Unit
}

private class RejectingSourceAnalysisGateway : AppSourceAnalysisGateway {
    override fun analyze(sourceUrl: String): CoreGatewayResult<CoreSourceAnalysis> = CoreGatewayResult(value = null, error = CoreGatewayError(kind = "invalid_fixture", message = "Invalid fixture URL", retryable = false))
    override fun close() = Unit
}
