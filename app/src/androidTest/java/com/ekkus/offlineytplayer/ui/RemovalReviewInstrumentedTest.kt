package com.ekkus.offlineytplayer.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.coregateway.AppLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreAudioInventoryTrack
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetails
import com.ekkus.offlineytplayer.coregateway.CoreReplacedAudioRemoval
import com.ekkus.offlineytplayer.coregateway.CoreSourceAnalysis
import com.ekkus.offlineytplayer.coregateway.CoreSourceSubtitleChoice
import com.ekkus.offlineytplayer.coregateway.CoreSubtitleInventoryTrack
import com.ekkus.offlineytplayer.coregateway.FakeDownloadControlGateway
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The removal step of the Audio languages and Subtitles pages on a 320 x 640 dp screen, with names
 * too long and too many for eight lines: everything that would be removed can be read, Cancel and
 * Confirm stay on screen, and what is confirmed is exactly what is shown. The gateways record; the
 * same step over the real database, core and files is in
 * [LibraryAudioLanguagesRealLibraryInstrumentedTest].
 */
@RunWith(AndroidJUnit4::class)
class RemovalReviewInstrumentedTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var row by mutableStateOf(libraryRow())
    private val mutations = RecordingRemovals()
    private val downloads = FakeDownloadControlGateway()
    private val log = AudioChangeLog(MemoryStorage())
    private var details: CoreLibraryDetails? by mutableStateOf(null)
    private var source: AppSourceAnalysisGateway? = null

    @Test
    fun theWholeAudioRemovalWarningCanBeReadAtNormalText() = audioWarningIsWhole(1f)

    @Test
    fun theWholeAudioRemovalWarningCanBeReadAtLargeText() = audioWarningIsWhole(1.3f)

    @Test
    fun theWholeAudioRemovalWarningCanBeReadAtTheLargestText() = audioWarningIsWhole(2f)

    @Test
    fun theWholeSubtitleRemovalWarningCanBeReadAtNormalText() = subtitleWarningIsWhole(1f)

    @Test
    fun theWholeSubtitleRemovalWarningCanBeReadAtLargeText() = subtitleWarningIsWhole(1.3f)

    @Test
    fun theWholeSubtitleRemovalWarningCanBeReadAtTheLargestText() = subtitleWarningIsWhole(2f)

    @Test
    fun cancelingTheRemovalDeletesNothingAndGivesFocusBackToTheButtonThatAsked() {
        showAudio(2f)
        uncheck(AudioNames.values)

        ask("Use these languages")
        compose.onNodeWithText("Cancel removal").performClick()
        compose.onNodeWithText("Use these languages").assertIsFocused()

        ask("Use these languages")
        compose.onNodeWithContentDescription("Back to video details").performClick()
        compose.onNodeWithText("Use these languages").assertIsFocused()

        ask("Use these languages")
        pressBack()
        compose.onNodeWithText("Use these languages").assertIsFocused()

        compose.waitForIdle()
        assertEquals(emptyList<String>(), mutations.calls)
        // The draft is still there to be asked about again.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(isToggleable() and hasText(AudioNames.getValue("pt.1")))
        compose.onNode(isToggleable() and hasText(AudioNames.getValue("pt.1"))).assertIsOff()
    }

    @Test
    fun cancelingGivesFocusBackToTheRemoveButtonOfARow() {
        val name = AudioNames.getValue("de.1")
        row = libraryRow().copy(audioInventory = listOf(track("de.1", CoreAudioFileState.Missing)))
        showAudio(1f)

        compose.onNodeWithContentDescription("Remove $name audio").performClick()
        compose.onNodeWithText("Cancel removal").performClick()

        compose.onNodeWithContentDescription("Remove $name audio").assertIsFocused()
        assertEquals(emptyList<String>(), mutations.calls)
    }

    @Test
    fun aListThatChangesWhileItIsReviewedCannotBeConfirmed() {
        showAudio(1f)
        uncheck(AudioNames.values)
        ask("Use these languages")

        // One of the reviewed tracks can no longer be checked, so it left what would be removed.
        row = libraryRow().copy(
            audioInventory = AudioNames.keys.map {
                track(it, if (it == "es.1") CoreAudioFileState.Inaccessible else CoreAudioFileState.Present)
            },
        )

        compose.onNodeWithText(RemovalListChanged).assertIsDisplayed()
        compose.onNodeWithText("Confirm removal").assertIsNotEnabled().performClick()
        compose.waitForIdle()
        assertEquals(emptyList<String>(), mutations.calls)
        assertEquals(AudioNames.keys.toList() - "es.1", listed("To be removed"))

        // Asked again, what is confirmed is the list as it now stands.
        compose.onNodeWithText("Cancel removal").performClick()
        ask("Use these languages")
        compose.onNodeWithText(RemovalListChanged).assertDoesNotExist()
        val shown = listed("To be removed")
        compose.onNodeWithText("Confirm removal").performClick()
        compose.waitUntil(5_000) { mutations.calls.size == shown.size }
        assertEquals(shown.map { "audio $it" }, mutations.calls)
    }

    @Test
    fun aReplacedLanguageIsOnlyRemovedWhileEveryShownReplacementIsSaved() {
        val old = "pt.1"
        val required = AudioNames.keys.toList() - old
        log.replace(replacement(old, required))
        showAudio(2f)
        val button = "Remove ${AudioNames.getValue(old)}"

        compose.onNodeWithText(button).performClick()
        compose.onNodeWithText("Cancel removal").performClick()
        compose.onNodeWithText(button).assertIsFocused()

        compose.onNodeWithText(button).performClick()
        assertEquals(required, listed("Replaced by"))
        assertNothingCutShort(AudioNames.values)
        required.forEach { assertRow("Replaced by", it, AudioNames.getValue(it), "Saved on this phone. It stays.") }
        reachTheLastRowByScrollingActions("Replaced by", required.last())
        assertButtonsOnScreen()

        // A replacement is lost while the viewer decides.
        row = libraryRow().copy(
            audioInventory = AudioNames.keys.map {
                track(it, if (it == "de.1") CoreAudioFileState.Missing else CoreAudioFileState.Present)
            },
        )
        compose.onNodeWithText("can't be removed now.", substring = true).assertExists()
        assertRow("Replaced by", "de.1", AudioNames.getValue("de.1"), "Needs attention: its file is missing.")
        compose.onNodeWithText("Confirm removal").assertIsNotEnabled().performClick()
        compose.waitForIdle()
        assertEquals(emptyList<String>(), mutations.calls)

        row = libraryRow()
        compose.onNodeWithText("Confirm removal").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { mutations.calls.isNotEmpty() }
        assertEquals(listOf("replaced $old by ${required.joinToString()}"), mutations.calls)
    }

    @Test
    fun aReplacementRequirementThatChangesWhileItIsReviewedCannotBeConfirmed() {
        log.replace(replacement("pt.1", listOf("de.1", "ru.1")))
        showAudio(1f)
        compose.onNodeWithText("Remove ${AudioNames.getValue("pt.1")}").performClick()
        assertEquals(listOf("de.1", "ru.1"), listed("Replaced by"))

        compose.runOnUiThread { log.replace(replacement("pt.1", listOf("ja.1"))) }

        compose.onNodeWithText(RemovalListChanged).assertIsDisplayed()
        compose.onNodeWithText("Confirm removal").assertIsNotEnabled().performClick()
        compose.waitForIdle()
        assertEquals(emptyList<String>(), mutations.calls)
    }

    @Test
    fun subtitlesDownloadedByTheSameStepAreTheOnesListed() {
        val kept = SubtitleTrackNames.keys.take(2)
        val added = SubtitleTrackNames.keys.drop(2)
        row = libraryRow().copy(subtitleInventory = libraryRow().subtitleInventory.orEmpty().filter { it.trackId in kept })
        offerSubtitles(added)
        showSubtitles(1.3f)
        uncheck(SubtitleTrackNames.values)
        ask("Use these subtitles")

        assertEquals(kept, listed("To be removed"))
        assertEquals(added, listed("To be downloaded"))
        assertNothingCutShort(SubtitleTrackNames.values)
        compose.onNodeWithText("Confirm removal").performClick()

        compose.waitUntil(5_000) { mutations.calls.size == kept.size && downloads.addedSubtitles.size == added.size }
        assertEquals(kept.map { "subtitle $it" }, mutations.calls)
        assertEquals(added, downloads.addedSubtitles.map { it.second })
    }

    @Test
    fun cancelingASubtitleRemovalGivesFocusBackAndDeletesNothing() {
        showSubtitles(2f)
        uncheck(SubtitleTrackNames.values)

        ask("Use these subtitles")
        compose.onNodeWithText("Cancel removal").performClick()
        compose.onNodeWithText("Use these subtitles").assertIsFocused()

        ask("Use these subtitles")
        pressBack()
        compose.onNodeWithText("Use these subtitles").assertIsFocused()
        compose.waitForIdle()
        assertEquals(emptyList<String>(), mutations.calls)
    }

    @Test
    fun cancelingGivesFocusBackToTheRemoveButtonOfASubtitleRow() {
        val name = SubtitleTrackNames.getValue("de")
        row = libraryRow().copy(
            subtitleInventory = listOf(
                CoreSubtitleInventoryTrack("de", "de", name, fileState = CoreAudioFileState.Missing),
            ),
        )
        showSubtitles(1f)

        compose.onNodeWithContentDescription("Remove $name subtitles").performClick()
        compose.onNodeWithText("Cancel removal").performClick()

        compose.onNodeWithContentDescription("Remove $name subtitles").assertIsFocused()
        assertEquals(emptyList<String>(), mutations.calls)
    }

    private fun audioWarningIsWhole(fontScale: Float) {
        showAudio(fontScale)
        uncheck(AudioNames.values)
        ask("Use these languages")
        assertNothingCutShort(AudioNames.values)

        val shown = assertListIsWholeAndReachable(AudioNames)
        compose.onNodeWithText("Confirm removal").performClick()

        compose.waitUntil(5_000) { mutations.calls.size == shown.size }
        assertEquals(shown.map { "audio $it" }, mutations.calls)
    }

    private fun subtitleWarningIsWhole(fontScale: Float) {
        showSubtitles(fontScale)
        uncheck(SubtitleTrackNames.values)
        ask("Use these subtitles")
        assertNothingCutShort(SubtitleTrackNames.values)

        val shown = assertListIsWholeAndReachable(SubtitleTrackNames)
        compose.onNodeWithText("Confirm removal").performClick()

        compose.waitUntil(5_000) { mutations.calls.size == shown.size }
        assertEquals(shown.map { "subtitle $it" }, mutations.calls)
    }

    /** Every name is listed in order with its consequence, and the last can be scrolled to both ways. */
    private fun assertListIsWholeAndReachable(names: Map<String, String>): List<String> {
        val shown = listed("To be removed")
        assertEquals(names.keys.toList(), shown)
        val nodes = shown.map { rowNode("To be removed", it).fetchSemanticsNode() }
        nodes.zipWithNext().forEach { (above, below) ->
            assertTrue("rows out of reading order", above.positionInRoot.y < below.positionInRoot.y)
        }
        shown.forEach { assertRow("To be removed", it, names.getValue(it), "Deleted from this phone.") }
        val lines = names.values.sumOf { name -> layouts(name).sumOf { it.lineCount } }
        assertTrue("only $lines lines of names", lines > 8)

        assertButtonsOnScreen()
        // By sight, then again from the top by the actions a screen reader uses.
        rowNode("To be removed", shown.last()).performScrollTo()
        assertFullyInReview(rowNode("To be removed", shown.last()))
        assertButtonsOnScreen()
        rowNode("To be removed", shown.first()).performScrollTo()
        reachTheLastRowByScrollingActions("To be removed", shown.last())
        assertButtonsOnScreen()
        return shown
    }

    private fun reachTheLastRowByScrollingActions(section: String, trackId: String) {
        val review = compose.onNodeWithTag(RemovalReviewTag)
        var scrolls = 0
        while (!isFullyInReview(rowNode(section, trackId))) {
            assertTrue("the last row was not reached", scrolls++ < 50)
            review.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100f) }
            compose.waitForIdle()
        }
    }

    /** The track ids of the section's rows, in the order a screen reader meets them. */
    private fun listed(section: String): List<String> {
        val prefix = removalReviewRowTag(section, "")
        return compose.onNodeWithTag(RemovalReviewTag).fetchSemanticsNode().children
            .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
            .filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
    }

    private fun rowNode(section: String, trackId: String) = compose.onNodeWithTag(removalReviewRowTag(section, trackId))

    /** The row reads as one thing: the whole name, then what happens to it. */
    private fun assertRow(section: String, trackId: String, name: String, detail: String) {
        val read = rowNode(section, trackId).fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
        assertEquals(name, read.first())
        assertTrue("$name reads $read", read[1].startsWith(detail))
    }

    private fun assertFullyInReview(node: SemanticsNodeInteraction) {
        node.assertIsDisplayed()
        assertTrue("not fully shown", isFullyInReview(node))
    }

    private fun isFullyInReview(node: SemanticsNodeInteraction): Boolean {
        val found = node.fetchSemanticsNode()
        return found.boundsInRoot.height >= found.size.height - 1f
    }

    private fun assertButtonsOnScreen() {
        val screen = compose.onNodeWithTag(Screen).fetchSemanticsNode().boundsInRoot
        val review = compose.onNodeWithTag(RemovalReviewTag).fetchSemanticsNode().boundsInRoot
        listOf("Cancel removal", "Confirm removal").forEach { label ->
            val button = compose.onNodeWithText(label).assertIsDisplayed().assertHasClickAction()
                .assertHeightIsAtLeast(48.dp).fetchSemanticsNode()
            assertTrue("$label is clipped", button.boundsInRoot.height >= button.size.height - 1f)
            assertTrue("$label is off the screen", button.boundsInRoot.bottom <= screen.bottom + 1f)
            assertTrue("$label is not below the list", button.boundsInRoot.top >= review.bottom - 1f)
        }
    }

    private fun ask(action: String) {
        compose.onNodeWithText(action).performClick()
        compose.onNodeWithTag(RemovalReviewTag).assertExists()
    }

    private fun pressBack() {
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun uncheck(names: Collection<String>) {
        names.forEach { name ->
            val checkbox = isToggleable() and hasText(name)
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(checkbox)
            compose.onNode(checkbox).performClick()
        }
    }

    /** The layouts of every text that names [name]. */
    private fun layouts(name: String): List<TextLayoutResult> {
        val texts = compose.onAllNodes(hasText(name, substring = true), useUnmergedTree = true)
        return List(texts.fetchSemanticsNodes().size) { index ->
            val results = mutableListOf<TextLayoutResult>()
            texts[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            results.single()
        }
    }

    /** No text naming one of [names] has lines it does not show. */
    private fun assertNothingCutShort(names: Collection<String>) {
        compose.onNodeWithText("Confirm removal").assertExists()
        names.forEach { name ->
            val found = layouts(name)
            assertTrue("nothing names $name", found.isNotEmpty())
            found.forEach { layout ->
                val cut = layout.multiParagraph.didExceedMaxLines || layout.isLineEllipsized(layout.lineCount - 1)
                assertTrue(
                    "the text naming $name is cut short after ${layout.lineCount} lines: " +
                        layout.layoutInput.text.text.take(60) + "…",
                    !cut,
                )
            }
        }
    }

    private fun showAudio(fontScale: Float) = show(fontScale) {
        LibraryAudioPage(
            row = row,
            details = null,
            sourceGateway = null,
            downloadGateway = null,
            mutationGateway = { mutations },
            libraryRootPath = "/library",
            changes = remember { AudioLanguageChanges(log) },
            onBack = {},
        )
    }

    private fun showSubtitles(fontScale: Float) = show(fontScale) {
        LibrarySubtitlesPage(
            row = row,
            details = details,
            sourceGateway = source,
            downloadGateway = downloads,
            mutationGateway = { mutations },
            libraryRootPath = "/library",
            changes = remember { SubtitleChanges() },
            onBack = {},
        )
    }

    private fun show(fontScale: Float, page: @Composable () -> Unit) {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                Box(Modifier.requiredSize(320.dp, 640.dp).testTag(Screen)) {
                    OfflineYTPlayerTheme {
                        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { page() }
                    }
                }
            }
        }
    }

    private fun replacement(old: String, required: List<String>) =
        AudioReplacement("item", target(old), required.map(::target))

    private fun target(id: String) = AudioTarget(id, AudioNames.getValue(id))

    private fun offerSubtitles(ids: List<String>) {
        details = CoreLibraryDetails(
            "item", "fixture", "item", "https://fixture.invalid/watch/item", "Fixture video", 20_000, "720p",
            completed = true, playbackPositionMs = 0, totalBytes = 0, assets = emptyList(),
        )
        source = FakeSourceAnalysisGateway(
            CoreSourceAnalysis(
                sourceUrl = "https://fixture.invalid/watch/item",
                title = "Fixture video",
                durationMs = 20_000,
                thumbnailUrl = null,
                qualityLabel = "720p",
                estimatedBytes = null,
                subtitleOptions = ids.map {
                    CoreSourceSubtitleChoice(it, it, SubtitleTrackNames.getValue(it), "vtt", false)
                },
            ),
        )
    }

    /** Records what was asked to be deleted, and says it was. */
    private class RecordingRemovals : AppLibraryMutationGateway {
        val calls = CopyOnWriteArrayList<String>()

        override fun renameDisplayTitle(itemId: String, displayTitle: String) =
            CoreGatewayResult<String?>(displayTitle, null)

        override fun removeLibraryItem(libraryRoot: String, itemId: String, confirmed: Boolean) =
            CoreGatewayResult(false, null)

        override fun removeAudioLanguage(libraryRoot: String, itemId: String, trackId: String, confirmed: Boolean) =
            recorded("audio $trackId", true)

        override fun removeReplacedAudioLanguage(
            libraryRoot: String,
            itemId: String,
            trackId: String,
            replacementTrackIds: List<String>,
            confirmed: Boolean,
        ) = recorded("replaced $trackId by ${replacementTrackIds.joinToString()}", CoreReplacedAudioRemoval(true))

        override fun removeSubtitle(libraryRoot: String, itemId: String, trackId: String, confirmed: Boolean) =
            recorded("subtitle $trackId", true)

        private fun <T> recorded(call: String, value: T): CoreGatewayResult<T> {
            calls += call
            return CoreGatewayResult(value, null)
        }

        override fun close() = Unit
    }

    private class MemoryStorage : AudioChangeStorage {
        private var value: String? = null

        override fun read(): String? = value

        override fun write(value: String) {
            this.value = value
        }
    }

    private companion object {
        const val Screen = "small-screen"

        /** Track id to the name the source gave it. Each is within the 128 characters a name keeps. */
        val AudioNames = linkedMapOf(
            "pt.1" to "Português (Brasil), dublagem com audiodescrição para pessoas cegas ou com baixa visão",
            "de.1" to "Deutsch (Deutschland), synchronisierte Fassung mit Audiodeskription und Erläuterungen",
            "ru.1" to "Русский, дублированная дорожка с тифлокомментарием для незрячих и слабовидящих зрителей",
            "ja.1" to "日本語、視覚に障害のある方のための音声解説付き吹き替え版、監督と出演者による解説を含む特別収録版の音声トラック",
            "hi.1" to "हिन्दी, दृष्टिबाधित दर्शकों के लिए ऑडियो विवरण वाला डब किया हुआ संस्करण",
            "ar.1" to "العربية، النسخة المدبلجة مع الوصف الصوتي للمشاهدين المكفوفين وضعاف البصر",
            "es.1" to "Español (Latinoamérica), doblaje con audiodescripción y comentarios del director",
        )

        val SubtitleTrackNames = linkedMapOf(
            "pt" to "Português (Brasil), legendas para pessoas surdas ou com deficiência auditiva",
            "de" to "Deutsch (Deutschland), Untertitel für Gehörlose und Schwerhörige mit Geräuschangaben",
            "ru" to "Русский, субтитры для глухих и слабослышащих с описанием звуков и музыки",
            "ja" to "日本語、聴覚に障害のある方のためのバリアフリー字幕、効果音と音楽の説明を含む特別収録版の字幕トラック",
            "hi" to "हिन्दी, बधिर और कम सुनने वाले दर्शकों के लिए ध्वनि विवरण वाले उपशीर्षक",
            "es" to "Español (Latinoamérica), subtítulos para sordos con descripción de sonidos",
        )

        fun track(id: String, state: CoreAudioFileState) =
            CoreAudioInventoryTrack(id, id.substringBefore('.'), AudioNames.getValue(id), state, 1_000_000)

        fun libraryRow() = LibraryRowModel(
            id = "item",
            title = "Fixture video",
            detail = "720p",
            storedAudio = StoredAudioLanguages(originalLanguage = "en", originalDisplayName = "English"),
            audioInventory = AudioNames.keys.map { track(it, CoreAudioFileState.Present) },
            subtitleInventory = SubtitleTrackNames.map { (id, name) ->
                CoreSubtitleInventoryTrack(id, id, name, fileState = CoreAudioFileState.Present, sizeBytes = 2_000)
            },
        )
    }
}
