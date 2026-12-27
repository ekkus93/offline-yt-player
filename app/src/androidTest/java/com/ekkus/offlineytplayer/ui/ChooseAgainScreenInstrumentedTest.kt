package com.ekkus.offlineytplayer.ui

import android.content.ContentValues
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.CoreDownloadChoices
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreMissingPiece
import com.ekkus.offlineytplayer.coregateway.CorePlanFile
import com.ekkus.offlineytplayer.coregateway.CorePlanFileKind
import com.ekkus.offlineytplayer.coregateway.CoreStreamOption
import com.ekkus.offlineytplayer.coregateway.FakeDownloadControlGateway
import com.ekkus.offlineytplayer.settings.AppearanceSetting
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Choosing again for a whole video whose selected stream is gone, from the Downloads row to the
 * queued choice, on a 320 x 640 dp screen at three text sizes. The gateway records; the core's
 * part is tested against its own database and files in `core/tests/choose_again.rs`.
 */
@RunWith(AndroidJUnit4::class)
class ChooseAgainScreenInstrumentedTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val video = DownloadRowModel(
        id = "job",
        title = "A long film about the sea and everything that lives in it",
        state = DownloadUiState.Failed,
        percent = 80,
        size = "2.3 GB of 2.4 GB",
        error = "The source no longer offers the requested format",
        errorKind = "SELECTION_UNAVAILABLE",
        retryable = false,
    )

    private val offered = CoreDownloadChoices(
        revision = "r1",
        title = "Film",
        missing = listOf(
            CoreMissingPiece(
                "audio",
                CorePlanFile(CorePlanFileKind.ORIGINAL_AUDIO),
                listOf(
                    CoreStreamOption("high", codec = "opus", bitrateBps = 160_000, bytes = 110_000_000),
                    CoreStreamOption("low", codec = "aac", bitrateBps = 48_000, bytes = 32_000_000),
                ),
            ),
        ),
        kept = listOf(CorePlanFile(CorePlanFileKind.VIDEO, bytes = 2_300_000_000)),
    )

    private class Gateway(
        var read: CoreGatewayResult<CoreDownloadChoices>,
    ) : AppDownloadControlGateway by FakeDownloadControlGateway() {
        var written = CoreGatewayResult(true, null)
        val applied = CopyOnWriteArrayList<Triple<String, String, Map<String, String>>>()

        override fun downloadChoices(jobId: String) = read

        override fun chooseAgain(jobId: String, revision: String, selections: Map<String, String>) =
            written.also { applied += Triple(jobId, revision, selections) }
    }

    private val gateway = Gateway(CoreGatewayResult(offered, null))

    private var fontScale by mutableStateOf(1f)
    private var theme by mutableStateOf(AppearanceSetting.Light)

    @androidx.compose.runtime.Composable
    private fun Screen(row: DownloadRowModel = video) {
        val density = LocalDensity.current.density
        CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
            OfflineYTPlayerTheme(theme) {
                Box(Modifier.requiredSize(320.dp, 640.dp).testTag(Frame)) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        DownloadsScreen(DownloadsScreenState.Ready(listOf(row)), gateway)
                    }
                }
            }
        }
    }

    private fun show(row: DownloadRowModel = video) = compose.setContent { Screen(row) }

    private fun waitFor(text: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun open() {
        compose.onNodeWithText("Choose again").performClick()
        waitFor("can't be matched now")
    }

    private fun pick(text: String) {
        compose.onNodeWithTag(ChooseAgainListTag).performScrollToNode(hasText(text))
        compose.onNodeWithText(text).performClick()
    }

    private val download get() = compose.onNodeWithText("Download")

    @Test
    fun theStoppedVideoOffersChooseAgainBesideRemove() {
        show()

        compose.onNodeWithText("Stopped: choose again to continue").assertIsDisplayed()
        compose.onNodeWithText("Choose again").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("Remove").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertDoesNotExist()
    }

    @Test
    fun theRowsButtonsCanBeReachedAtEveryTextSize() {
        show()
        hideSystemBars()
        for (appearance in listOf(AppearanceSetting.Light, AppearanceSetting.Dark)) {
            for (scale in listOf(1f, 1.3f, 2f)) {
                compose.runOnIdle {
                    theme = appearance
                    fontScale = scale
                }
                compose.waitForIdle()
                for (action in listOf("Choose again", "Remove")) {
                    compose.onNodeWithText(action).performScrollTo().assertWholeAndAtLeast48()
                }
                save("downloads-row-${appearance.name.lowercase()}-$scale")
            }
        }
    }

    @Test
    fun aStoppedLanguageKeepsRetry() {
        // The row mapping marks a language retryable, since Retry chooses it anew.
        show(video.copy(retryable = true, audioLanguage = DownloadRowAudioLanguage("item", "fr", "fr.4", "French")))

        compose.onNodeWithText("Retry").assertIsDisplayed()
        compose.onNodeWithText("Choose again").assertDoesNotExist()
    }

    @Test
    fun whatIsPickedIsWhatIsSentOnce() {
        show()
        open()
        compose.onNodeWithText("Saved and kept: video", substring = true).assertIsDisplayed()
        download.assertIsNotEnabled()
        pick("AAC, 48 kbps")
        compose.onNodeWithText("AAC, 48 kbps").assertIsSelected()

        download.assertIsEnabled().performClick()

        waitFor("Download queued again for")
        assertEquals(listOf(Triple("job", "r1", mapOf("audio" to "low"))), gateway.applied.toList())
    }

    @Test
    fun theQueuedMessageStaysUntilTheDownloadStarts() {
        messageStaysUntilTheDownloadStarts("Download queued again for")
    }

    @Test
    fun theCouldNotStartWarningStaysUntilTheDownloadStarts() {
        gateway.written = CoreGatewayResult(true, CoreGatewayError("scheduler_rejected", "refused", true))
        messageStaysUntilTheDownloadStarts("but Android could not start it yet.")
    }

    /** Chosen under the Failed filter, which the download leaves as soon as it is queued. */
    private fun messageStaysUntilTheDownloadStarts(text: String) {
        var row by mutableStateOf(video)
        compose.setContent { Screen(row) }
        compose.onNodeWithText("Failed").performClick()
        open()
        pick("AAC, 48 kbps")
        download.performClick()
        waitFor(text)

        val queued = video.copy(state = DownloadUiState.Active, queued = true, error = null, errorKind = null)
        compose.runOnIdle { row = queued }
        compose.waitForIdle()
        compose.onNodeWithText("No downloads match the Failed filter").assertIsDisplayed()
        compose.onNodeWithText(text, substring = true).assertIsDisplayed()

        compose.runOnIdle { row = queued.copy(queued = false) }
        compose.waitForIdle()
        compose.onNodeWithText(text, substring = true).assertDoesNotExist()
    }

    @Test
    fun cancelAndBackChangeNothing() {
        show()
        open()
        pick("AAC, 48 kbps")

        compose.onNodeWithText("Cancel").performClick()

        compose.onNodeWithText("Stopped: choose again to continue").assertIsDisplayed()
        open()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
        compose.onNodeWithText("Stopped: choose again to continue").assertIsDisplayed()
        assertEquals(0, gateway.applied.size)
    }

    @Test
    fun anUnreachableSourceSaysSoAndCanBeTriedAgain() {
        gateway.read = CoreGatewayResult(null, CoreGatewayError("NETWORK_UNAVAILABLE", "offline", true))
        show()
        compose.onNodeWithText("Choose again").performClick()
        waitFor("No connection. Your saved files are unchanged.")

        gateway.read = CoreGatewayResult(offered, null)
        compose.onNodeWithText("Try again").performClick()

        waitFor("can't be matched now")
        download.assertIsNotEnabled()
    }

    @Test
    fun nothingCompatibleSaysSoAndOffersNoDownload() {
        gateway.read = CoreGatewayResult(
            offered.copy(missing = listOf(offered.missing[0].copy(options = emptyList()))),
            null,
        )
        show()
        open()

        compose.onNodeWithText(ChooseAgainPolicy.NothingOffered).assertIsDisplayed()
        download.assertIsNotEnabled()
        compose.onNodeWithText("Cancel").assertIsEnabled()
    }

    @Test
    fun aDownloadThatChangedSaysSoAndReadsAgain() {
        gateway.written = CoreGatewayResult(false, null)
        show()
        open()
        pick("AAC, 48 kbps")
        gateway.read = CoreGatewayResult(CoreDownloadChoices(revision = null), null)

        download.performClick()

        waitFor(ChooseAgainPolicy.Changed)
        waitFor(ChooseAgainPolicy.NothingToChoose)
        download.assertIsNotEnabled()
    }

    @Test
    fun theScreenAndThePickSurviveRecreation() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Screen() }
        open()
        pick("AAC, 48 kbps")

        restoration.emulateSavedInstanceStateRestore()

        waitFor("can't be matched now")
        compose.onNodeWithTag(ChooseAgainListTag).performScrollToNode(hasText("AAC, 48 kbps"))
        compose.onNodeWithText("AAC, 48 kbps").assertIsSelected()
        download.assertIsEnabled()
    }

    @Test
    fun everyTextSizeKeepsTheActionsOnScreenAndReachesEveryOption() {
        show()
        hideSystemBars()
        open()
        for (appearance in listOf(AppearanceSetting.Light, AppearanceSetting.Dark)) {
            for (scale in listOf(1f, 1.3f, 2f)) {
                compose.runOnIdle {
                    theme = appearance
                    fontScale = scale
                }
                compose.waitForIdle()
                val name = "choose-again-${appearance.name.lowercase()}-$scale"
                download.assertWholeAndAtLeast48()
                compose.onNodeWithText("Cancel").assertWholeAndAtLeast48()
                compose.onNodeWithTag(ChooseAgainListTag).performScrollToNode(hasText("The audio you chose", substring = true))
                save(name)
                compose.onNodeWithTag(ChooseAgainListTag).performScrollToNode(hasText("AAC, 48 kbps"))
                compose.onNodeWithText("AAC, 48 kbps").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            }
        }
    }

    /** A 320 x 640 dp device is no taller than the frame, so the bars would cover part of it. */
    private fun hideSystemBars() {
        compose.runOnUiThread {
            val window = compose.activity.window
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        compose.waitForIdle()
    }

    private fun SemanticsNodeInteraction.assertWholeAndAtLeast48() {
        assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val node = fetchSemanticsNode()
        assertEquals("clipped", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
    }

    /** Keeps a picture of the 320 x 640 dp frame, in Downloads/offline-yt-player-quality. */
    private fun save(name: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val bitmap = compose.onNodeWithTag(Frame).captureToImage().asAndroidBitmap()
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/offline-yt-player-quality")
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        checkNotNull(resolver.openOutputStream(uri)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val Frame = "choose-again-frame"
    }
}
