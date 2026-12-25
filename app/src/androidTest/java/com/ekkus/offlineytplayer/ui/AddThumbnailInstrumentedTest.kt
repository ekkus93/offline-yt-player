package com.ekkus.offlineytplayer.ui

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.coregateway.CoreSourceAnalysis
import com.ekkus.offlineytplayer.coregateway.CoreSourceQualityChoice
import com.ekkus.offlineytplayer.coregateway.FakeDownloadControlGateway
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Rule
import org.junit.Test

/**
 * The artwork on the resolved Add screen. The loader reads a local file instead of the network;
 * the link stays one the production URL policy accepts. Each test uses its own link, because
 * decoded thumbnails are kept for the life of the process.
 */
class AddThumbnailInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    private val artwork: File by lazy {
        val bitmap = Bitmap.createBitmap(480, 270, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawPaint(
            Paint().apply {
                shader = LinearGradient(0f, 0f, 480f, 270f, Color.rgb(230, 150, 60), Color.rgb(30, 110, 100), Shader.TileMode.CLAMP)
            },
        )
        File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "add-artwork.png").also { file ->
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private val online = AtomicBoolean(true)
    private val loader: (String) -> Bitmap? = {
        if (online.get()) decodeBoundedSetupThumbnail(artwork.readBytes()) else null
    }

    private fun analysis(name: String) = CoreSourceAnalysis(
        sourceUrl = "https://youtu.be/dQw4w9WgXcQ",
        title = "Artwork fixture",
        durationMs = 42_000L,
        thumbnailUrl = "https://i.ytimg.com/vi/$name/hqdefault.jpg",
        qualityLabel = "720p",
        estimatedBytes = 10_000_000L,
        qualityOptions = listOf(
            CoreSourceQualityChoice("720p", 10_000_000L, "video-720p"),
            CoreSourceQualityChoice("Audio only", 1_000_000L, "audio-only"),
        ),
    )

    @Composable
    private fun App(name: String, load: (String) -> Bitmap?, fontScale: Float) {
        CompositionLocalProvider(
            LocalSetupThumbnailLoader provides load,
            LocalDensity provides Density(LocalDensity.current.density, fontScale),
        ) {
            OfflineYTPlayerApp(
                initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ",
                sourceAnalysisGateway = FakeSourceAnalysisGateway(analysis = analysis(name)),
                downloadControlGateway = FakeDownloadControlGateway(),
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
    }

    private fun analyze() {
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("Artwork fixture").assertIsDisplayed() }.isSuccess
        }
    }

    private fun show(name: String, load: (String) -> Bitmap? = loader, fontScale: Float = 1f) {
        compose.setContent { App(name, load, fontScale) }
        analyze()
    }

    private fun awaitThumbnail() {
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithContentDescription("Video thumbnail").assertIsDisplayed() }.isSuccess
        }
        compose.onNodeWithContentDescription("Preview unavailable").assertDoesNotExist()
    }

    @Test
    fun anAvailableThumbnailIsShownForEveryQuality() {
        show("available")
        awaitThumbnail()
        compose.onNodeWithText("Audio only").performClick()
        compose.onNodeWithContentDescription("Video thumbnail").assertIsDisplayed()
        screenshot("add_thumbnail")
    }

    @Test
    fun aThumbnailThatCannotBeLoadedLeavesThePlaceholderAndTheDownload() {
        show("unavailable", load = { null })
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithContentDescription("Preview unavailable").assertIsDisplayed() }.isSuccess
        }
        compose.onNodeWithContentDescription("Video thumbnail").assertDoesNotExist()
        compose.onNodeWithText("Download").assertIsEnabled()
    }

    @Test
    fun aSlowThumbnailIsNotCalledUnavailableWhileItLoads() {
        val release = CountDownLatch(1)
        show("slow", load = { release.await(20, TimeUnit.SECONDS); loader(it) })

        compose.onNodeWithContentDescription("Preview unavailable").assertDoesNotExist()
        compose.onNodeWithContentDescription("Loading preview").assertIsDisplayed()
        release.countDown()
        awaitThumbnail()
    }

    @Test
    fun aThumbnailAlreadyShownSurvivesLeavingAddWhileOffline() {
        show("tabs")
        awaitThumbnail()
        online.set(false)

        compose.onNodeWithText("Library").performClick()
        compose.onNodeWithText("Add").performClick()
        compose.onNodeWithText("Artwork fixture").assertIsDisplayed()
        awaitThumbnail()
    }

    @Test
    fun aThumbnailAlreadyShownSurvivesRecreationWhileOffline() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { App("recreated", loader, 1f) }
        analyze()
        awaitThumbnail()
        online.set(false)

        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Artwork fixture").assertIsDisplayed()
        awaitThumbnail()
    }

    @Test
    fun atLargeTextTheSmallerArtworkStillShowsTheThumbnail() {
        show("large", fontScale = 1.3f)
        awaitThumbnail()
        screenshot("add_thumbnail_large_text")
    }

    @Test
    fun atTheLargestTextThereIsNoArtworkOrPlaceholder() {
        show("largest", fontScale = 2f)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Video thumbnail").assertDoesNotExist()
        compose.onNodeWithContentDescription("Preview unavailable").assertDoesNotExist()
        compose.onNodeWithContentDescription("Loading preview").assertDoesNotExist()
    }

    /** Kept in Download/ so it outlives the app's uninstall after the class. */
    private fun screenshot(name: String) {
        compose.waitForIdle()
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name-${System.currentTimeMillis()}.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/offline-yt-player-add")
        }
        if (android.os.Build.VERSION.SDK_INT < 29) return
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        resolver.openOutputStream(uri).use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, checkNotNull(it))
        }
    }
}
