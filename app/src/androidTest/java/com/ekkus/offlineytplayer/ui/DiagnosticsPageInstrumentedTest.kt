package com.ekkus.offlineytplayer.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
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
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun tappingTheRowUnderAnOpenVideoKeepsItsTitleInPlace() = assertNextRowStaysPut(videos = 20, open = 1)

    @Test
    fun tappingTheRowUnderAnOpenVideoInAShortListKeepsItsTitleInPlace() = assertNextRowStaysPut(videos = 6, open = 1)

    /** Near the end, "Loading details…" is too short to hold the row up; it must come back. */
    @Test
    fun aRowNearTheEndReturnsToItsPlaceOnceItsDetailsHaveLoaded() {
        val gate = CountDownLatch(1)
        openSmallDiagnostics(videos = 20, gates = mapOf("video-18" to gate))
        openVideo(17)
        val top = putRowJustBelowTheListTop(18)

        row(18).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Loading details…").assertExists()
        gate.countDown()
        awaitFacts(18)

        assertTitleAt(18, top)
        compose.onNodeWithText("fixture / video-18", substring = true).assertIsDisplayed()
    }

    @Test
    fun tappingARowAboveTheOpenVideoKeepsItsTitleInPlace() {
        openSmallDiagnostics(videos = 20)
        openVideo(3)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
        compose.waitForIdle()
        val top = row(2).fetchSemanticsNode().boundsInRoot.top

        row(2).performClick()
        compose.waitForIdle()
        assertTitleAt(2, top)
        awaitFacts(2)

        assertTitleAt(2, top)
        compose.onNodeWithText("fixture / video-2", substring = true).assertIsDisplayed()
        // The closed row is now far down; bring it in before reading its state.
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        row(3).assert(isState("Collapsed"))
    }

    @Test
    fun aTouchDragWhileLoadingIsKeptWhenTheDetailsArrive() =
        assertScrollIsKept { dragList((-ScrollDp).dp) }

    /** Accessibility services scroll through semantics, which is not a drag. */
    @Test
    fun aSemanticsScrollByWhileLoadingIsKeptWhenTheDetailsArrive() =
        assertScrollIsKept { scrollListBy(ScrollDp.dp) }

    @Test
    fun aSemanticsScrollToIndexWhileLoadingIsKeptWhenTheDetailsArrive() =
        assertScrollIsKept { compose.onNode(hasScrollToIndexAction()).performScrollToIndex(HeldVideo - 1) }

    @Test
    fun detailsArrivingDuringAFlingDoNotStopIt() {
        val gate = openHeldVideo()
        val tapped = rowTop(HeldVideo)
        compose.mainClock.autoAdvance = false

        compose.onNode(hasScrollToIndexAction()).performTouchInput {
            swipe(center, center + Offset(0f, FlingDp.dp.toPx()), durationMillis = 200)
        }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        val arrival = releaseMidScroll(gate)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        assertTrue("the fling had already ended", rowTop(HeldVideo) > arrival)
        assertTrue("the list went back to the tapped row", arrival > tapped)
        assertFactsUnderRow(HeldVideo)
    }

    @Test
    fun detailsArrivingDuringASemanticsScrollDoNotStopIt() {
        val gate = openHeldVideo()
        val tapped = rowTop(HeldVideo)
        val distance = with(compose.density) { ScrollDp.dp.toPx() }
        compose.mainClock.autoAdvance = false

        scrollListBy(ScrollDp.dp)
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        val arrival = releaseMidScroll(gate)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        assertTrue("the scroll had already ended", arrival > rowTop(HeldVideo))
        assertEquals(tapped - distance, rowTop(HeldVideo), 2f)
        assertFactsUnderRow(HeldVideo)
    }

    @Test
    fun theLaterTapWinsWhenTheEarlierDetailsArriveFirst() = assertLaterTapWins(earlierFirst = true)

    @Test
    fun theLaterTapWinsWhenTheEarlierDetailsArriveLast() = assertLaterTapWins(earlierFirst = false)

    /** Opens a video whose details are held, partway down a long list. */
    private fun openHeldVideo(gates: Map<String, CountDownLatch> = emptyMap()): CountDownLatch {
        val gate = CountDownLatch(1)
        openSmallDiagnostics(videos = 20, gates = gates + ("video-$HeldVideo" to gate))
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(HeldVideo - 3)
        row(HeldVideo).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Loading details…").assertExists()
        return gate
    }

    private fun assertScrollIsKept(scroll: () -> Unit) {
        val gate = openHeldVideo()
        val tapped = viewport()

        scroll()
        compose.waitForIdle()
        val scrolled = viewport()
        assertTrue("the list did not scroll", tapped != scrolled)
        compose.onNodeWithText("Loading details…").assertExists()
        gate.countDown()
        awaitFacts(HeldVideo)

        assertViewport(scrolled)
        row(HeldVideo).assert(isState("Expanded"))
        assertFactsUnderRow(HeldVideo)
    }

    private fun assertLaterTapWins(earlierFirst: Boolean) {
        val later = HeldVideo + 1
        val laterGate = CountDownLatch(1)
        val earlierGate = openHeldVideo(mapOf("video-$later" to laterGate))
        scrollListBy(ScrollDp.dp)
        compose.waitForIdle()
        val top = rowTop(later)

        row(later).performClick()
        compose.waitForIdle()
        assertTitleAt(later, top)
        val order = listOf(earlierGate, laterGate).let { if (earlierFirst) it else it.reversed() }
        order.forEach {
            it.countDown()
            Thread.sleep(ResponseMillis)
            compose.waitForIdle()
        }
        awaitFacts(later)

        assertTitleAt(later, top)
        row(later).assert(isState("Expanded"))
        assertFactsUnderRow(later)
        compose.onNodeWithText("fixture / video-$HeldVideo", substring = true).assertDoesNotExist()
    }

    /** Lets the response in while the list is still moving. Returns the held row's top then. */
    private fun releaseMidScroll(gate: CountDownLatch): Float {
        compose.onNodeWithText("Loading details…").assertExists()
        gate.countDown()
        Thread.sleep(ResponseMillis)
        var frames = 0
        while (compose.onAllNodes(hasText("fixture / video-$HeldVideo", substring = true)).fetchSemanticsNodes().isEmpty()) {
            assertTrue("the details did not arrive", ++frames < 10)
            compose.mainClock.advanceTimeByFrame()
        }
        return rowTop(HeldVideo)
    }

    private fun dragList(by: Dp) {
        compose.onNode(hasScrollToIndexAction()).performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, by.toPx() / 10)) }
            // Resting before lifting leaves no velocity, so there is no fling.
            advanceEventTime(500)
            moveBy(Offset.Zero)
            up()
        }
    }

    private fun scrollListBy(distance: Dp) {
        val pixels = with(compose.density) { distance.toPx() }
        compose.onNode(hasScrollToIndexAction())
            .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, pixels) }
    }

    private fun rowTop(number: Int): Float = row(number).fetchSemanticsNode().positionInRoot.y

    /** The first row title showing in the list and where it is. */
    private fun viewport(): Pair<String, Float> {
        val listTop = compose.onNode(hasScrollToIndexAction()).fetchSemanticsNode().boundsInRoot.top
        return compose.onAllNodes(hasText("Video number ", substring = true)).fetchSemanticsNodes()
            .filter { it.layoutInfo.isPlaced && it.positionInRoot.y + it.size.height > listTop }
            .minBy { it.positionInRoot.y }
            .let { node -> node.config[SemanticsProperties.Text].first().text to node.positionInRoot.y }
    }

    private fun assertViewport(expected: Pair<String, Float>) {
        val actual = viewport()
        assertEquals("first visible row", expected.first, actual.first)
        assertEquals("offset of ${expected.first}", expected.second, actual.second, 2f)
    }

    private fun assertFactsUnderRow(number: Int) {
        val title = row(number).fetchSemanticsNode()
        val facts = compose.onNodeWithText("fixture / video-$number", substring = true).fetchSemanticsNode()
        assertTrue("details are above their row", facts.positionInRoot.y >= title.positionInRoot.y + title.size.height)
        val next = compose.onAllNodes(hasText("Video number ${number + 1}")).fetchSemanticsNodes()
            .firstOrNull { it.layoutInfo.isPlaced }
        if (next != null) assertTrue("details are below the next row", facts.positionInRoot.y < next.positionInRoot.y)
    }

    private fun assertNextRowStaysPut(videos: Int, open: Int) {
        openSmallDiagnostics(videos)
        openVideo(open)
        val next = open + 1
        val top = putRowJustBelowTheListTop(next)

        row(next).performClick()
        compose.waitForIdle()
        assertTitleAt(next, top)
        awaitFacts(next)

        assertTitleAt(next, top)
        row(next).assert(isState("Expanded"))
        compose.onNodeWithText("fixture / video-$next", substring = true).assertIsDisplayed()
    }

    private fun row(number: Int) = compose.onNodeWithText("Video number $number")

    private fun openVideo(number: Int) {
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(number - 1)
        row(number).performClick()
        awaitFacts(number)
    }

    private fun awaitFacts(number: Int) {
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText("fixture / video-$number", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    /** Scrolls so that most of the open video above [number] is gone. Returns the row's top. */
    private fun putRowJustBelowTheListTop(number: Int): Float {
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(number - 1)
        list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -RowGapPx) }
        compose.waitForIdle()
        val node = row(number).fetchSemanticsNode()
        assertTrue("row $number is not on screen", node.layoutInfo.isPlaced)
        return node.boundsInRoot.top
    }

    private fun assertTitleAt(number: Int, top: Float) {
        row(number).assertIsDisplayed()
        val node = row(number).fetchSemanticsNode()
        assertEquals("title of video $number is clipped", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
        assertEquals("title of video $number moved", top, node.boundsInRoot.top, 1f)
    }

    /** A 320 x 640 dp screen, whatever the device, with every video's details readable. */
    private fun openSmallDiagnostics(videos: Int, gates: Map<String, CountDownLatch> = emptyMap()) {
        val rows = (1..videos).map { LibraryRowModel("video-$it", "Video number $it", "720p") }
        val details = object : AppLibraryDetailsGateway {
            override fun getDetails(itemId: String): CoreGatewayResult<CoreLibraryDetails?> {
                gates[itemId]?.let { check(it.await(30, TimeUnit.SECONDS)) }
                return CoreGatewayResult(tutorialDetails.copy(itemId = itemId, mediaId = itemId), null)
            }

            override fun close() = Unit
        }
        compose.setContent {
            Box(Modifier.requiredSize(320.dp, 640.dp)) {
                OfflineYTPlayerApp(
                    libraryState = LibraryScreenState.Ready(rows),
                    libraryDetailsGatewayProvider = { details },
                    onLibraryQueryChanged = {},
                    onUpdateSettings = {},
                )
            }
        }
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("About").performScrollTo().performClick()
        compose.onNodeWithText("Diagnostics").performScrollTo().performClick()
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
        const val RowGapPx = 8f
        const val HeldVideo = 8
        const val ScrollDp = 80
        const val FlingDp = 50
        const val ResponseMillis = 200L
        const val Root = "/data/user/0/com.ekkus.offlineytplayer/files"
    }
}
