package com.ekkus.offlineytplayer.ui

import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.settings.AppSettingsMutation
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import com.ekkus.offlineytplayer.settings.AppearanceSetting
import com.ekkus.offlineytplayer.settings.LibraryLayoutSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every Settings page on a 320 x 640 dp screen at 1.3x text: its last control can be brought fully
 * on screen and used. Whether a page had to scroll for that is logged under [Tag], not asserted.
 */
@RunWith(AndroidJUnit4::class)
class SettingsLargeTextReachInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    private var settings by mutableStateOf(AppSettingsSnapshot())

    @Test
    fun theSettingsListReachesAbout() {
        open()

        val about = reach("hub", compose.onNodeWithText("About"))
        about.performClick()
        compose.onNodeWithText("Source revision").assertExists()
    }

    @Test
    fun downloadSettingsReachTheLastSubtitleChoice() {
        open("Downloads")

        reach("Downloads", compose.onNodeWithText("Preferred language")).performClick()
        compose.onNodeWithText("Preferred language").assertIsSelected()
        assertEquals("Preferred language", settings.subtitleDefault)
    }

    @Test
    fun playbackSettingsReachTheFastestSpeed() {
        open("Playback")

        reach("Playback", compose.onNodeWithText("2.0×")).performClick()
        compose.onNodeWithText("2.0×").assertIsSelected()
        assertEquals(2.0f, settings.playbackSpeed, 0.0f)
    }

    @Test
    fun appearanceSettingsReachTheLastLibraryLayout() {
        open("Appearance")
        val last = LibraryLayoutSetting.entries.last()

        reach("Appearance", compose.onNodeWithText(last.name)).performClick()
        compose.onNodeWithText(last.name).assertIsSelected()
        assertEquals(last, settings.libraryLayout)
    }

    @Test
    fun storageSettingsReachTheLastSizeAndBothCleanupButtons() {
        open("Storage")
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasText("Library database")).fetchSemanticsNodes().isNotEmpty()
        }

        reach("Storage sizes", compose.onNodeWithText("Library database"))
        assertFullyOnScreen(compose.onNodeWithText("Clear cache")).assertIsEnabled()
        assertFullyOnScreen(compose.onNodeWithText("Clean incomplete")).assertIsEnabled().performClick()
        compose.onNodeWithText("Clean incomplete downloads?").assertExists()
    }

    @Test
    fun aboutReachesItsLastFactAndTheDiagnosticsRow() {
        open("About")

        reach("About facts", compose.onNodeWithText("Support and source"))
        reach("About diagnostics row", compose.onNodeWithText("Diagnostics")).performClick()
        compose.onNodeWithText("Export diagnostics").assertExists()
    }

    @Test
    fun diagnosticsReachTheLastVideoAndKeepExportOnScreen() {
        open("About")
        // At this text size the row is fixed above the facts.
        compose.onNodeWithText("Diagnostics").performClick()

        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(Videos - 1)
        val last = assertFullyOnScreen(compose.onNodeWithText("Fixture video $Videos"))
        assertFullyOnScreen(compose.onNodeWithText("Export diagnostics")).assertIsEnabled()
        last.performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText("Details unavailable.")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
    }

    /** Scrolls [control] into view when its page can, then requires all of it to be visible. */
    private fun reach(page: String, control: SemanticsNodeInteraction): SemanticsNodeInteraction {
        compose.waitForIdle()
        val before = isFullyOnScreen(control)
        var scrollable = false
        var node = control.fetchSemanticsNode().parent
        while (node != null) {
            if (node.config.getOrNull(SemanticsActions.ScrollBy) != null) {
                val range = node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
                if (range != null && range.maxValue() > 0f) scrollable = true
            }
            node = node.parent
        }
        Log.i(Tag, "$page: fullyVisibleBeforeScrolling=$before pageScrolls=$scrollable")
        if (scrollable) control.performScrollTo()
        return assertFullyOnScreen(control)
    }

    private fun assertFullyOnScreen(control: SemanticsNodeInteraction): SemanticsNodeInteraction {
        compose.waitForIdle()
        control.assertIsDisplayed()
        assertTrue(
            "not fully on screen: ${control.fetchSemanticsNode().boundsInRoot} of ${control.fetchSemanticsNode().size}",
            isFullyOnScreen(control),
        )
        return control
    }

    /** Clipping by a scroll viewport or by the screen's edge shrinks a node's bounds. */
    private fun isFullyOnScreen(control: SemanticsNodeInteraction): Boolean {
        val node = control.fetchSemanticsNode()
        val screen = compose.onNodeWithTag(Screen).fetchSemanticsNode().boundsInRoot
        val bounds = node.boundsInRoot
        return bounds.height >= node.size.height - 1f && bounds.width >= node.size.width - 1f &&
            bounds.top >= screen.top - 1f && bounds.bottom <= screen.bottom + 1f
    }

    private fun open(section: String? = null) {
        val rows = (1..Videos).map { LibraryRowModel("fixture-$it", "Fixture video $it", "720p") }
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1.3f)) {
                Box(Modifier.requiredSize(320.dp, 640.dp).testTag(Screen)) {
                    OfflineYTPlayerApp(
                        libraryState = LibraryScreenState.Ready(rows),
                        onLibraryQueryChanged = {},
                        settingsSnapshot = settings,
                        onUpdateSettings = { mutation -> settings = AppSettingsMutation(settings).apply(mutation).build() },
                    )
                }
            }
        }
        compose.onNodeWithText("Settings").performClick()
        if (section != null) {
            // The bottom navigation also has a "Downloads", so match the row with its summary too.
            val summary = settingsSectionSummary(SettingsSection.valueOf(section))
            compose.onNode(hasText(section) and hasText(summary)).performScrollTo().performClick()
        }
        compose.waitForIdle()
    }

    private companion object {
        const val Tag = "SettingsReach"
        const val Screen = "small-screen"
        const val Videos = 20
    }
}
