package com.ekkus.offlineytplayer.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.coregateway.CoreDownloadSnapshot
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.toDownloadsScreenState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A queued download says so on screen instead of looking like a transfer at 0 B. */
@RunWith(AndroidJUnit4::class)
class DownloadsQueuedRowInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aQueuedRowSaysItIsQueuedAndCanStillBePausedOrCanceled() {
        val queued = CoreDownloadSnapshot(
            jobId = "job",
            state = CoreDownloadState.QUEUED,
            bytesDownloaded = 0,
            totalBytes = 5_000_000,
            attempt = 0,
            retryAtEpochMs = null,
            lastError = null,
        )
        val state = CoreGatewayResult(value = listOf(queued), error = null)
            .toDownloadsScreenState(mapOf("job" to "Next video"))
        compose.setContent { OfflineYTPlayerTheme { DownloadsScreen(state = state) } }

        compose.onNodeWithText("1 queued").assertIsDisplayed()
        compose.onNodeWithText("Queued, 5.0 MB").assertIsDisplayed()
        compose.onNodeWithText("0%").assertDoesNotExist()
        compose.onNodeWithContentDescription("Pause").assertIsDisplayed()
        compose.onNodeWithContentDescription("Cancel").assertIsDisplayed()
    }
}
