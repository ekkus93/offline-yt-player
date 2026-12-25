package com.ekkus.offlineytplayer.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.coregateway.AppLibraryDetailsGateway
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetailAsset
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetails
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.LocalSubtitleTrack
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Diagnostics page, reached the way a user reaches it: Settings, About, Diagnostics. */
@RunWith(AndroidJUnit4::class)
class DiagnosticsPageInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val chooserIntents = CopyOnWriteArrayList<Intent>()
    private var monitor: Instrumentation.ActivityMonitor? = null

    @After
    fun removeMonitor() {
        monitor?.let(instrumentation::removeMonitor)
    }

    private val tutorial = LibraryRowModel(
        id = "item-a",
        title = "Dubbed tutorial",
        detail = "720p",
        videoPath = "$Root/items/a/video.mp4",
        audioPath = "$Root/items/a/audio.m4a",
        storedAudio = StoredAudioLanguages(
            "en",
            "English",
            listOf(LocalExtraAudioTrack("fr.1", "$Root/items/a/audio/fr.1.m4a", "fr", "French")),
        ),
        subtitleTracks = listOf(LocalSubtitleTrack("$Root/items/a/fr.vtt", "fr", "French", "text/vtt")),
    )
    private val broken = LibraryRowModel(id = "item-b", title = "Unreadable clip", detail = "360p")

    private val tutorialDetails = CoreLibraryDetails(
        itemId = "item-a",
        provider = "fixture",
        mediaId = "media-1",
        canonicalUrl = "https://fixture.invalid/watch/1",
        displayTitle = "Dubbed tutorial",
        durationMs = 120_000,
        qualityLabel = "720p",
        completed = true,
        playbackPositionMs = 65_000,
        totalBytes = 15_804_999,
        assets = listOf(
            CoreLibraryDetailAsset("video", "video", "items/a/video.mp4", 12_300_000, "video/mp4", true),
            CoreLibraryDetailAsset("audio", "audio", "items/a/audio.m4a", 2_000_000, "audio/mp4", false),
            CoreLibraryDetailAsset("audio:fr:fr.1", "audio", "items/a/audio/fr.1.m4a", 1_500_000, "audio/mp4", false),
            CoreLibraryDetailAsset("subtitle:fr", "subtitle", "items/a/fr.vtt", 999, "text/vtt", false),
            CoreLibraryDetailAsset("thumbnail", "thumbnail", "items/a/thumb.jpg", 4_000, "image/jpeg", false),
        ),
    )

    private val tutorialFacts = listOf(
        "Source" to "fixture / media-1",
        "Link" to "https://fixture.invalid/watch/1",
        "Quality" to "720p",
        "Video" to "items/a/video.mp4, 12.3 MB, checksum recorded",
        "Audio, English" to "items/a/audio.m4a, 2.0 MB, no checksum recorded",
        "Audio, French" to "items/a/audio/fr.1.m4a, 1.5 MB, no checksum recorded",
        "Subtitles, French" to "items/a/fr.vtt, 999 B",
        "Thumbnail" to "items/a/thumb.jpg, 4.0 KB",
        "Resume position" to "1:05",
    )

    /** Knows the tutorial; every other video's details fail to read. Refuses the main thread. */
    private val gateway = object : AppLibraryDetailsGateway {
        override fun getDetails(itemId: String): CoreGatewayResult<CoreLibraryDetails?> {
            check(Looper.myLooper() != Looper.getMainLooper()) { "details read on the main thread" }
            return if (itemId == "item-a") {
                CoreGatewayResult(tutorialDetails, null)
            } else {
                CoreGatewayResult(null, CoreGatewayError("library_details", "injected failure", false))
            }
        }

        override fun close() = Unit
    }

    @Test
    fun aboutLeadsToTheListOfVideosAndBackReturnsThroughEachPage() {
        openAbout(LibraryScreenState.Ready(listOf(tutorial, broken)))
        compose.onNodeWithText("2 videos").assertExists()

        compose.onNodeWithText("Diagnostics").performScrollTo().performClick()

        compose.onNodeWithText("Dubbed tutorial").assertIsDisplayed().assert(isState("Collapsed"))
        compose.onNodeWithText("Unreadable clip").assertIsDisplayed().assert(isState("Collapsed"))
        compose.onNodeWithText("Export diagnostics").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Source").assertDoesNotExist()

        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Source revision").assertExists()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Version and licenses").assertExists()
    }

    @Test
    fun openingAVideoShowsItsSourceAndEveryFileAndOnlyOneStaysOpen() {
        openDiagnostics(LibraryScreenState.Ready(listOf(tutorial, broken)))

        compose.onNodeWithText("Dubbed tutorial").performClick()
        compose.waitUntil(10_000) { exists("Resume position") }
        compose.onNodeWithText("Dubbed tutorial").assert(isState("Expanded"))
        tutorialFacts.forEach { (label, value) ->
            compose.onNode(hasText(label) and hasText(value)).performScrollTo().assertIsDisplayed()
        }

        // The open video can push the next row off a small screen. The list may keep that row
        // composed but not placed, where performScrollTo() does nothing and a click misses.
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
        compose.onNodeWithText("Unreadable clip").assertIsDisplayed().performClick()
        compose.waitUntil(10_000) { exists("Details unavailable.") }
        compose.onNodeWithText("Unreadable clip").assert(isState("Expanded"))
        compose.onNodeWithText("Dubbed tutorial").assert(isState("Collapsed"))
        compose.onNodeWithText("Resume position").assertDoesNotExist()

        compose.onNodeWithText("Unreadable clip").performClick()
        compose.onNodeWithText("Unreadable clip").assert(isState("Collapsed"))
        compose.onNodeWithText("Details unavailable.").assertDoesNotExist()
    }

    @Test
    fun anEmptyLibrarySaysSoAndOffersNoExport() {
        openDiagnostics(LibraryScreenState.Ready(emptyList()))

        compose.onNodeWithText("No videos saved yet.").assertIsDisplayed()
        compose.onNodeWithText("Export diagnostics").assertIsDisplayed().assertIsNotEnabled()
    }

    @Test
    fun aLibraryThatIsNotReadyIsNotCalledEmpty() {
        openDiagnostics(LibraryScreenState.Loading)

        compose.onNodeWithText("The library is not available.").assertIsDisplayed()
        compose.onNodeWithText("No videos saved yet.").assertDoesNotExist()
        compose.onNodeWithText("Export diagnostics").assertIsNotEnabled()
    }

    /** The app hands the report to the system share sheet; the launch is captured, not shown. */
    @Test
    fun exportSharesTheFactsOfEveryVideoAsPlainText() {
        openDiagnostics(LibraryScreenState.Ready(listOf(tutorial, broken)))
        captureChooser()

        compose.onNodeWithText("Export diagnostics").performClick()

        compose.waitUntil(10_000) { chooserIntents.isNotEmpty() }
        compose.waitForIdle()
        assertEquals(1, chooserIntents.size)
        val chooser = chooserIntents.single()
        assertEquals("Export diagnostics", chooser.getCharSequenceExtra(Intent.EXTRA_TITLE)?.toString())
        @Suppress("DEPRECATION")
        val send = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals("Offline YT Player diagnostics", send.getStringExtra(Intent.EXTRA_SUBJECT))
        val expected = "Dubbed tutorial\n" +
            tutorialFacts.joinToString("\n") { (label, value) -> "$label: $value" } +
            "\n\nUnreadable clip\nDetails unavailable."
        assertEquals(expected, send.getStringExtra(Intent.EXTRA_TEXT))
        compose.onNodeWithText("Export diagnostics").assertIsEnabled()
    }

    private fun captureChooser() {
        val capture = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CHOOSER) return null
                chooserIntents += Intent(intent)
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        monitor = capture
        instrumentation.addMonitor(capture)
    }

    private fun openDiagnostics(state: LibraryScreenState) {
        openAbout(state)
        compose.onNodeWithText("Diagnostics").performScrollTo().performClick()
        compose.onNodeWithText("Export diagnostics").assertExists()
    }

    private fun openAbout(state: LibraryScreenState) {
        compose.setContent {
            OfflineYTPlayerApp(
                libraryState = state,
                libraryDetailsGatewayProvider = { gateway },
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("About").performScrollTo().performClick()
    }

    private fun exists(text: String): Boolean =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun isState(value: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)

    private companion object {
        const val Root = "/data/user/0/com.ekkus.offlineytplayer/files"
    }
}
