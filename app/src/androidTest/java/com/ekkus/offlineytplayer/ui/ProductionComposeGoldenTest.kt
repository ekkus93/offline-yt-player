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
                    LibraryRowModel("one", "Fixture one", "720p · 0:42", completed = false),
                    LibraryRowModel("two", "Fixture two", "1080p · 1:23", completed = false),
                )), settings = lightSettings,
            
                onUpdateSettings = {},
                onQueryChanged = {},
            )
        }
        compose.onNodeWithText("Fixture one").assertIsDisplayed()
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
                DownloadRowModel("active", "Fixture active download", DownloadUiState.Active, 42, "42 / 100 MB", stateLabel = "Downloading", speedLabel = "2.4 MB/s", etaLabel = "ETA 24s"),
            )))
        }
        compose.onNodeWithText("Fixture active download").assertIsDisplayed()
        assertGolden("downloads_active")
    }

    @Test
    fun golden_downloads_failure() {
        setGoldenContent {
            DownloadsScreen(state = DownloadsScreenState.Ready(listOf(
                DownloadRowModel("failed", "Fixture failed download", DownloadUiState.Failed, 37, "37 / 100 MB", error = "Deterministic fixture write failure", stateLabel = "Failed", speedLabel = "Speed unavailable", etaLabel = "ETA unavailable"),
            )))
        }
        compose.onNodeWithText("Error: Deterministic fixture write failure").assertIsDisplayed()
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
            "library_empty" to setOf("1ab01c25c1fbb2d165311e895b83fcd82648c79eac6939a6770d9fe826a772f2", "f6a008040ff2bc3c3dd1aa170aec1e2f09c597e55dc7bf936dcfa7c5b0ad0443", "dab7e67a9af5ac219bbf6168b28ae1666a37e3205e79488aa42d1c6f375f7542", "419d59980ec0a33a922597d38f2c3915bc66411e8425534f53c31fdd969d04bb", "93870e911453403666e51a296cc52c14179820851e48ccf99d860bc079595812", "70aafc863e134daae4163fff902dc8da8319744480a334b92feb359f03967796"),
            "library_populated" to setOf("69a0c4a62f147af7b3fbccfc09fb3e9952a6491ad6e0ccb263d1a92e1f097c32", "6be56fdbea5f3a875ec625514c059a59824777488758b4086568c2603fdfe628", "6fb3b3b7a8309990987a2b2ce3bb46fa50943cede0f59b9f8b48894088eee64c", "cae9c4866d3097c0f15c3345ef348de0db7fd3cf5849b169f9515930821e30dd", "ea7471ca88040acd64eeb9dfca58762ef946e96c0ea70e527c735eef3c3ac111", "61fe9f70e01cd6b6bde62cb503d425a0974c936424659fa8dabcb3c857bd49de", "30abf3e1b863dce35bbdb7b1250e62bb6f35520d1dc0c0287fd1f4bb92358f41"),
            "add_invalid" to setOf("a0de221ecc84f92c725c6077d121ec3e9b11d07351dc20cf67eb5db62bf28a6e", "64feb00fe7a58a43e49b1dfc66055894145b9ce7d3e15c40ab2f23069e5c2d14", "ce03c82ba712fcc083fc7fdb0ea19149b2555f22dae11d8b7f3b98d4d4282ea9", "43f380e7cb6f67e84165ebbb1286ffb7f4942501cb79256cedfa1a14404b4795", "5b42ce8a7b04e26eda5a9730ac3f75b0ced9529e7a4e4198c6f211bde43655e3", "9e497d52da3fd232daffdd6570fbe08a7133fb1e172adf5934bb7a946f32a210", "937f539db6f6316abd6e270a41a96819ca6d535f2d8d0e79c1a92457ccc90a39", "2cdb963b56c333184048711646b3d800a2d1ce3e1d47437d84ef7f491dd65cdf"),
            "add_resolved" to setOf("0a57f16ceed3ac30f5f2ef26a2bd56f92991018788dc64a64bdb0ca654174d8c", "6a2ea0e3e5bddbe0a32a33b671c112fe5e548c0c3dfeaa885b3c8d6a2d34722a", "845695b597c6e966ef994a0a1fd50c4680c1d742f6b2eaf2df66bf66db33c4c1", "aa367595e3dafcdc8e468def5e977523a5e65e7bcc02f294a59ca590c3c751e8", "76ee878d6699c3d63b8f94077f39b0a9e533e8dfe3936f1e14e2aa1d28f93e2b", "4d117539c4a3b1890e179a4b1c783a93c3f1a6957e87cd9d783f583d9e951eee", "fc671cd390e1a8a9ff43e318a3b0b819cfa8d5bb92b530b44d2a494bc779e2ff", "7f86176ef06431143933fa9902b2940076b559722f910c679bea4e24a12fedd2"),
            "download_setup" to setOf("400b8f89775e011c0e2e285aca7bab40bfe0c099546a2e42c71ff3928adb1958", "afb9a1a883beadc48b61658c6d43f7cc96819db7bb0705453d4a7bb5f5651476", "464ee553fe778bec26dae8daffabc11fb9ce946ccb21f40005ae1eb8ee0e8f49", "9cfd346c4254a4510e5a363212d9e8d0992813e45c2c749007c6cd62b0facd72", "577c0cb6e2d2d0ca32722243d648184a44a75b2b6ae14d9fb14077656fee00d0", "c90bcdf712cb67c9153e376c58f0b0a97f10558a3b334608412a06a495685fd4", "4a03c54fa9f30c463a06f93d9d579cd3a7f53f768f04acb22027eae413c7e8a1", "9e2e8de87a17dc64bbfd86c5b19c71fb7096d4b4a21f1abe5376cdb6c53a4eb3", "40bff315f56a05ab0da2539ac0b332693a1e8f38af83b765d7404e385cbf5a04"),
            "downloads_active" to setOf("6724d5eef99d0d639c7dbe5812a4dd744757be9cd4b3d73f8b1d85da0b874b02", "9c3de92a8ad6a299e9445383040cd80ec9e7509f608b64782ef78f291ba177a4", "cde415e2e295b8b45cdd5f014d0d3f3eb687ee02f990637f6a4942c4dbb9377f", "8542cef097faead2e077a7e8125fff78400a6fb086b73a0e80f09bdd8c0fe50c"),
            "downloads_failure" to setOf("6c4cbb55f97ef254429332d5ed31397c777debcc789a8840bfc7ae40d023a89a", "a6ead88023e69561dfd555c9b9baf7a0c53437fff71e1ebfb4bc6729443e0a73", "cc3ccef1bbd11f4838ee26a9f05014d1b4847591e6bd27bdf670767c8e5006b1", "94b3140b49638c13be8f4961b2f222c70918f5927caad531c79eeae473792e30"),
            "player" to setOf("bf3575836add842e2d9dae445c77c1194a6247ff26f9adac3a7851c3bd353f77", "9d29c633509966b60823cde060d681cb3dbd7b9849607c5576bb7879797b0ed2", "ac97f999b0b98dac7c76d0098a8c509bb80c5149a6c9a98b3882fa663c2e5f6e", "64d63501e527d6017912f5f827c7274b50e9306c06ba16878f8fd81e176503b8", "ae55075893fb102b8c52beaa387761e5505e1805d0418cca7338b6a50d4bd29f", "1e8113e8e3a44f395ded4d0145622f7a674713a78e6fda2bfcfc8d2f0333f6d1"),
            "settings_hub" to setOf("67419aab65dd201a5a81a9740caa4c4f1b91be650d096b09e79bbefb511f2420", "a11c4d996f897a6ef95166de52bca13db9ec259f3d5539ef35861be57b1d7880", "7d2ff5e75438029229ce7564920cc419304356ead6fb3a53c65d535b6d04f726", "44d8499ef807188062093ade51e912496bf1c4b396ccf3d8061ec644a2062cd2"),
            "smallest_portrait" to setOf("54e27dfa0c00e4ee672d13ac7d80193512406be63a0a015ac1a44fce66fc8498", "f3876b9b72dc46b778566181a603204a26ac8e214e51607fec46854532df5028", "1817f041f023f67d485e86cd47d431701f5438d66589c8344f49509a97869218", "ed2e9515fe8100e72270bde2065d670de34fb6b1251d4471ad9421854dfd8b5a", "4f63d8f00e9e6c3f44bdf1f4367000d9036c0f8a4b394fc69451019645ae4e8a", "8a997dc81381123b7cbb454cbeec12ceec8c55fbf9e81a89d963eaf25effd570"),
            "large_font_library" to setOf("307936d82d0b4bd812638249cb888112437355f73852c697a6c1cba2487a9838", "3ac570d0d5c821bb915930ade85901f3786a377264737c7cbae1108b28bd0288", "7ab4b6e7b6dd646d1f4b1879345ce71c57dca92349ffcf6b6a3ae1edea9c76f8", "883ed39b8bc5b0f6134abf0cf2a17f21000abe17a18b2102e3f4a16161735a49", "b708027dbba1163e434ed3e0b5fef281c6862a8b0280413217819ee1a0dc4ea2", "9b37898e4fc66e08922f2c70e4f462138b0a1185bc3dcdb6025f1a6a6ecea737"),
            "large_font_settings" to setOf("ff51e69e5f07c165ede55813fb04a479dcb00e184638a0f236afe27ec0bb2743", "137299d4759afe8af9d07127c8aaf1ba5ec7d2cb0e2506521d8bb904eaddd22e", "17bacc734098adcb731f719b6a32150646fdfd53dbe30c72dc931140d0022fb9"),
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
