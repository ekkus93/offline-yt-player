package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A row's details can be put away, leave with their row, and never crowd out the list. */
@RunWith(AndroidJUnit4::class)
class DownloadsDetailsMessageInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    private val failed = DownloadRowModel(
        id = "failed",
        title = "Broken video",
        state = DownloadUiState.Failed,
        percent = 0,
        size = "0 B of 269 KB",
        error = "Download server returned HTTP 404 Not Found",
    )
    private val paused = DownloadRowModel("paused", "Paused video", DownloadUiState.Paused, 50, "1 MB of 2 MB")

    private fun show(rows: List<DownloadRowModel> = listOf(failed, paused), fontScale: Float = 1f) {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                OfflineYTPlayerTheme {
                    Box(Modifier.requiredSize(320.dp, 560.dp)) { DownloadsScreen(DownloadsScreenState.Ready(rows)) }
                }
            }
        }
    }

    private val message get() = compose.onNodeWithText("HTTP 404 Not Found", substring = true)

    private fun openDetails() {
        compose.onNodeWithText("Broken video").performClick()
        message.assertIsDisplayed()
    }

    @Test
    fun dismissPutsTheDetailsAway() {
        show()
        openDetails()
        compose.onNodeWithContentDescription("Dismiss").performClick()
        message.assertDoesNotExist()
    }

    @Test
    fun tappingTheRowAgainPutsTheDetailsAway() {
        show()
        openDetails()
        compose.onNodeWithText("Broken video").performClick()
        message.assertDoesNotExist()
    }

    @Test
    fun aFilterThatHidesTheRowPutsTheDetailsAway() {
        show()
        openDetails()
        compose.onNodeWithText("Paused").performClick()
        message.assertDoesNotExist()
    }

    @Test
    fun aLongReasonLeavesRoomForTheList() = longReason(1f)

    @Test
    fun aLongReasonLeavesRoomForTheListAtLargeText() = longReason(1.3f)

    private fun longReason(fontScale: Float) {
        show(listOf(failed.copy(error = "Download server returned " + "a very long reason ".repeat(60))), fontScale)
        compose.onNodeWithText("Broken video").performClick()
        compose.onNodeWithContentDescription("Dismiss").assertIsDisplayed()
        // The failed row's two buttons are still on screen under the message.
        val box = compose.onNodeWithText("Retry").assertIsDisplayed().fetchSemanticsNode()
        assertTrue("Retry is clipped", box.boundsInRoot.height >= box.size.height)
    }
}
