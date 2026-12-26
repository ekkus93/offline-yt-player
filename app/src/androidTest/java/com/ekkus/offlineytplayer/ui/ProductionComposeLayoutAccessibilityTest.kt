package com.ekkus.offlineytplayer.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsActions
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreSourceAnalysis
import com.ekkus.offlineytplayer.coregateway.CoreSourceQualityChoice
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import com.ekkus.offlineytplayer.settings.AppearanceSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import androidx.compose.ui.test.isSelected

class ProductionComposeLayoutAccessibilityTest {
    @get:Rule
    val compose = createComposeRule()

    private val lightSettings = AppSettingsSnapshot(appearance = AppearanceSetting.Light)

    @Test
    fun compact_app_shell_keeps_every_primary_destination_reachable() {
        setQualificationContent {
            OfflineYTPlayerApp(
                libraryState = LibraryScreenState.Ready(emptyList()),
                settingsSnapshot = lightSettings,
            
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }

        listOf(
            "Open offline library",
            "Open downloads",
            "Add a video",
            "Open settings",
        ).forEach { description ->
            compose.onNodeWithContentDescription(description, useUnmergedTree = true).assertExists()
        }
    }

    @Test
    fun compact_library_keeps_fixed_primary_actions_visible_without_horizontal_scroll() = assertLibraryActionsVisible(1.0f)

    @Test
    fun compact_add_and_resolved_setup_keep_primary_actions_reachable() {
        setQualificationContent {
            OfflineYTPlayerApp(
                initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ",
                sourceAnalysisGateway = LayoutSourceAnalysisGateway(),
                settingsSnapshot = lightSettings,
            
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }

        assertInsideRoot(compose.onNodeWithText("Paste"))
        assertInsideRoot(compose.onNodeWithText("Analyze"))
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("Fixture layout source").assertIsDisplayed() }.isSuccess
        }
        assertInsideRoot(compose.onNodeWithText("720p"))
        assertInsideRoot(compose.onNodeWithText("Download"))
    }

    @Test
    fun large_text_add_keeps_the_paste_label_on_one_line() {
        setQualificationContent(fontScale = 1.3f) {
            OfflineYTPlayerApp(
                initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ",
                sourceAnalysisGateway = LayoutSourceAnalysisGateway(),
                settingsSnapshot = lightSettings,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }

        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Paste", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1, layouts.single().lineCount)
        assertInsideRoot(compose.onNodeWithText("Analyze"))
    }

    @Test
    fun compact_downloads_keep_filters_and_row_actions_reachable() {
        setQualificationContent {
            DownloadsScreen(
                state = DownloadsScreenState.Ready(
                    listOf(
                        DownloadRowModel(
                            id = "active",
                            title = "Compact active download",
                            state = DownloadUiState.Active,
                            percent = 25,
                            size = "25 / 100 MB",
                        ),
                    ),
                ),
            )
        }

        // The selected filter carries the selected state, not bracketed text.
        assertInsideRoot(compose.onNode(hasText("All") and isSelected()))
        assertInsideRoot(compose.onNodeWithText("Paused"))
        assertInsideRoot(compose.onNodeWithText("Completed"))
        assertInsideRoot(compose.onNodeWithContentDescription("Pause"))
        assertInsideRoot(compose.onNodeWithContentDescription("Cancel"))
        // Details is the card's own click action.
        assertInsideRoot(compose.onNode(SemanticsMatcher("opens Details") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Details" }))
    }

    @Test
    fun largest_text_downloads_choose_the_filter_from_the_showing_row() {
        setQualificationContent(fontScale = 2.0f) {
            DownloadsScreen(
                state = DownloadsScreenState.Ready(
                    listOf(DownloadRowModel("active", "Large active download", DownloadUiState.Active, 25, "25 / 100 MB")),
                ),
            )
        }

        compose.onNodeWithText("All, 1 download").assertIsDisplayed()
        compose.onNodeWithText("Completed").assertDoesNotExist()
        assertInsideRoot(compose.onNodeWithContentDescription("Pause"))
        assertInsideRoot(compose.onNodeWithContentDescription("Cancel"))
        compose.onNodeWithText("Showing").performClick()
        compose.onNodeWithText("Completed").performClick()
        compose.onNodeWithText("Completed, 0 downloads").assertIsDisplayed()
        compose.onNodeWithText("No downloads match the Completed filter").assertIsDisplayed()
    }

    @Test
    fun compact_settings_hub_keeps_categories_reachable_in_logical_order() {
        setQualificationContent {
            OfflineYTPlayerApp(settingsSnapshot = lightSettings,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Settings").performClick()

        val playback = compose.onNodeWithText("Playback")
        val storage = compose.onNodeWithText("Storage")
        val appearance = compose.onNodeWithText("Appearance")
        val about = compose.onNodeWithText("About")
        listOf(playback, storage, appearance, about).forEach(::assertInsideRoot)

        val tops = listOf(playback, storage, appearance, about).map {
            it.fetchSemanticsNode().boundsInRoot.top
        }
        assertTrue("Settings traversal order must follow visual top-to-bottom order: $tops", tops.zipWithNext().all { it.first < it.second })
    }

    @Test
    fun compact_player_keeps_transport_and_secondary_controls_reachable() {
        setQualificationContent {
            PortraitPlayerScreen(
                asset = LocalPlaybackAsset(
                    videoPath = "/data/local/tmp/layout-video.mp4",
                    title = "Compact player",
                ),
                settings = lightSettings,
                onUpdateSettings = {},
                onBack = {},
            )
        }

        listOf("Back", "Fullscreen", "-10s", "Play/Pause", "+10s", "Speed 1.0×", "Subtitles", "Audio").forEach { label ->
            assertInsideRoot(compose.onNodeWithContentDescription(label))
        }
    }

    @Test
    fun player_buttons_are_at_least_48dp_and_the_three_choices_are_buttons() {
        setQualificationContent { CompactPlayer() }

        listOf("-10s", "Play/Pause", "+10s", "Speed 1.0×", "Subtitles", "Audio").forEach { label ->
            compose.onNodeWithContentDescription(label)
                .assertWidthIsAtLeast(MidnightTransit.MinimumTouchTarget)
                .assertHeightIsAtLeast(MidnightTransit.MinimumTouchTarget)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
        }
    }

    @Test
    fun large_text_stacks_the_player_choices_and_keeps_every_control_on_screen() = assertStackedPlayerChoices(1.30f)

    @Test
    fun largest_text_stacks_the_player_choices_and_keeps_every_control_on_screen() = assertStackedPlayerChoices(2.0f)

    private fun assertStackedPlayerChoices(fontScale: Float) {
        setQualificationContent(fontScale = fontScale) { CompactPlayer() }

        listOf("Back", "Fullscreen", "-10s", "Play/Pause", "+10s").forEach { assertInsideRoot(compose.onNodeWithContentDescription(it)) }
        val rows = listOf("Speed 1.0×", "Subtitles", "Audio").map { label ->
            val node = compose.onNodeWithContentDescription(label)
            assertInsideRoot(node)
            node.assertHeightIsAtLeast(MidnightTransit.MinimumTouchTarget)
            node.fetchSemanticsNode().boundsInRoot
        }
        assertTrue("choices must be three full-width rows: $rows", rows.zipWithNext().all { (a, b) -> a.bottom <= b.top && a.left == b.left && a.right == b.right })
    }

    @Composable
    private fun CompactPlayer() {
        PortraitPlayerScreen(
            asset = LocalPlaybackAsset(videoPath = "/data/local/tmp/layout-video.mp4", title = "Compact player"),
            settings = lightSettings,
            onUpdateSettings = {},
            onBack = {},
        )
    }

    @Test
    fun large_text_keeps_library_primary_actions_visible() = assertLibraryActionsVisible(1.30f)

    // The empty Library offers "Add video"; search and the layout switch need videos.
    private fun assertLibraryActionsVisible(fontScale: Float) {
        val state = mutableStateOf<LibraryScreenState>(LibraryScreenState.Ready(emptyList()))
        setQualificationContent(fontScale = fontScale) {
            LibraryScreen(
                onAdd = {},
                onPlay = {},
                state = state.value,
                settings = lightSettings,
                onUpdateSettings = {},
                onQueryChanged = {},
            )
        }
        assertInsideRoot(compose.onNodeWithText("Add video"))
        compose.runOnIdle { state.value = LibraryScreenState.Ready(listOf(LibraryRowModel("one", "One video", "720p"))) }
        assertInsideRoot(compose.onNodeWithContentDescription("Search your library"))
        assertInsideRoot(compose.onNodeWithContentDescription("Show as list"))
        assertMinimumTouchTarget(compose.onNodeWithContentDescription("Search your library"))
        assertMinimumTouchTarget(compose.onNodeWithContentDescription("Show as list"))
    }

    @Test
    fun largest_text_navigation_names_only_the_current_destination() {
        setQualificationContent(fontScale = 2.0f) {
            OfflineYTPlayerApp(
                libraryState = LibraryScreenState.Ready(emptyList()),
                settingsSnapshot = lightSettings,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        listOf("Downloads", "Add", "Settings").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        listOf("Open offline library", "Open downloads", "Add a video", "Open settings").forEach { description ->
            assertInsideRoot(compose.onNodeWithContentDescription(description, useUnmergedTree = true))
        }
        assertInsideRoot(compose.onNodeWithText("Add video"))
        compose.onNodeWithContentDescription("Open downloads").performClick()
        compose.onNodeWithContentDescription("Open downloads").assert(hasText("Downloads"))
        compose.onNodeWithText("Library").assertDoesNotExist()
    }

    @Test
    fun large_text_keeps_settings_primary_actions_visible() {
        setQualificationContent(fontScale = 1.30f) {
            OfflineYTPlayerApp(settingsSnapshot = lightSettings,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Settings").performClick()
        listOf("Playback", "Storage", "Appearance", "About").forEach { label ->
            assertInsideRoot(compose.onNodeWithText(label))
        }
    }

    @Test
    fun large_font_settings_hub_keeps_last_category_reachable_by_scrolling() {
        // The category hub also needs a scroll owner; weighted buttons in a
        // fixed Column can push the final category off a compact viewport.
        setQualificationContent(fontScale = 2.0f) {
            SettingsHub(
                padding = PaddingValues(),
                onOpen = {},
            )
        }
        val about = compose.onNodeWithText("About")
        about.performScrollTo()
        about.assertIsDisplayed()
        assertInsideRoot(about)
    }

    @Test
    fun large_font_download_settings_keep_last_action_reachable_by_scrolling() {
        // The fixed settings page previously had no vertical scroll container;
        // large accessibility text could push its final actionable row offscreen.
        setQualificationContent(fontScale = 2.0f) {
            SettingsPage(
                padding = PaddingValues(),
                section = SettingsSection.Downloads,
                settings = lightSettings,
                onUpdateSettings = {},
                onBack = {},
            )
        }

        val subtitles = compose.onNodeWithText("Preferred language")
        subtitles.performScrollTo()
        subtitles.assertIsDisplayed()
        assertInsideRoot(subtitles)
    }

    @Test
    fun system_back_from_settings_detail_returns_to_hub() {
        lateinit var dispatcher: OnBackPressedDispatcher
        compose.setContent {
            dispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            OfflineYTPlayerApp(
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Settings").performClick()
        // The shell also contains a Downloads navigation tab; select the Settings
        // category button by semantic role rather than matching both nodes.
        compose.onNode(hasText("Downloads") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        compose.onNodeWithText("Default quality").assertIsDisplayed()

        compose.runOnIdle { dispatcher.onBackPressed() }

        compose.onNodeWithText("Network, quality and concurrency").assertIsDisplayed()
        compose.onNodeWithText("Playback").assertIsDisplayed()
        compose.onNodeWithText("Default quality").assertDoesNotExist()
    }

    @Test
    fun navigation_and_actionable_controls_expose_talkback_semantics_and_minimum_touch_targets() {
        setQualificationContent {
            OfflineYTPlayerApp(
                libraryState = LibraryScreenState.Ready(emptyList()),
                settingsSnapshot = lightSettings,
            
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }

        listOf(
            "Open offline library",
            "Open downloads",
            "Add a video",
            "Open settings",
        ).forEach { description ->
            compose.onNodeWithContentDescription(description, useUnmergedTree = true).assertExists()
        }
        assertMinimumTouchTarget(compose.onNodeWithText("Add video"))
        listOf("Library", "Downloads", "Add", "Settings").forEach { label ->
            assertMinimumTouchTarget(compose.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)))
        }
    }

    @Test
    fun failed_download_state_is_expressed_textually_not_by_color_alone() {
        setQualificationContent {
            DownloadsScreen(
                state = DownloadsScreenState.Ready(
                    listOf(
                        DownloadRowModel(
                            id = "failed",
                            title = "Failed fixture",
                            state = DownloadUiState.Failed,
                            percent = 37,
                            size = "37 / 100 MB",
                            error = "Fixture failure",
                            stateLabel = "Failed",
                            speedLabel = "Speed unavailable",
                            etaLabel = "ETA unavailable",
                        ),
                    ),
                ),
            )
        }

        compose.onNodeWithText("Stopped: something went wrong").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertIsDisplayed()
    }

    @Test
    fun long_library_uses_designed_vertical_collection_scrolling() {
        setQualificationContent {
            LibraryScreen(
                onAdd = {},
                onPlay = {},
                state = LibraryScreenState.Ready(
                    (0..19).map { index ->
                        LibraryRowModel(
                            id = "fixture-$index",
                            title = "Fixture $index",
                            detail = "720p · 0:42",
                            completed = false,
                        )
                    },
                ),
                settings = lightSettings,
            
                onUpdateSettings = {},
                onQueryChanged = {},
            )
        }

        compose.onAllNodes(hasScrollAction())[0].performScrollToIndex(19)
        compose.onNodeWithText("Fixture 19").assertIsDisplayed()
        assertInsideRoot(compose.onNodeWithText("Fixture 19"))
    }

    private fun setQualificationContent(
        fontScale: Float = 1.0f,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            val deviceDensity = LocalDensity.current.density
            CompositionLocalProvider(
                LocalDensity provides Density(density = deviceDensity, fontScale = fontScale),
            ) {
                OfflineYTPlayerTheme(AppearanceSetting.Light) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        content()
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun assertInsideRoot(interaction: SemanticsNodeInteraction) {
        interaction.assertIsDisplayed()
        val root = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val bounds = interaction.fetchSemanticsNode().boundsInRoot
        val epsilon = 0.5f
        assertTrue("Control starts outside root: root=$root bounds=$bounds", bounds.left >= root.left - epsilon)
        assertTrue("Control ends outside root: root=$root bounds=$bounds", bounds.right <= root.right + epsilon)
        assertTrue("Control starts above root: root=$root bounds=$bounds", bounds.top >= root.top - epsilon)
        assertTrue("Control ends below root: root=$root bounds=$bounds", bounds.bottom <= root.bottom + epsilon)
    }

    private fun assertMinimumTouchTarget(interaction: SemanticsNodeInteraction) {
        val bounds = interaction.fetchSemanticsNode().boundsInRoot
        assertTrue("Touch target must be at least 48dp high: $bounds", bounds.height >= 48f)
        assertTrue("Touch target must be at least 48dp wide: $bounds", bounds.width >= 48f)
    }
}

private class LayoutSourceAnalysisGateway(
    private val analysis: CoreSourceAnalysis = CoreSourceAnalysis(
        sourceUrl = "https://youtu.be/dQw4w9WgXcQ",
        title = "Fixture layout source",
        durationMs = 42_000,
        thumbnailUrl = "https://example.test/layout-thumb.jpg",
        qualityLabel = "720p",
        estimatedBytes = 12L * 1024L * 1024L,
        qualityOptions = listOf(
            CoreSourceQualityChoice("720p", 12L * 1024L * 1024L),
            CoreSourceQualityChoice("Audio only", 2L * 1024L * 1024L),
        ),
    ),
) : AppSourceAnalysisGateway {
    override fun analyze(sourceUrl: String): CoreGatewayResult<CoreSourceAnalysis> =
        CoreGatewayResult(value = analysis, error = null)

    override fun close() = Unit
}
