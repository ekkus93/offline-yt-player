package com.ekkus.offlineytplayer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreSourceAnalysis
import com.ekkus.offlineytplayer.coregateway.CoreSourceQualityChoice
import com.ekkus.offlineytplayer.coregateway.DownloadSelectionOptions
import com.ekkus.offlineytplayer.coregateway.FakeDownloadControlGateway
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A54 2026-12-14: a Download tap in the seconds before startup published the scheduler
 * reported "Download scheduler is unavailable." although a second tap worked.
 */
@RunWith(AndroidJUnit4::class)
class DownloadSchedulerStartupInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val url = "https://youtu.be/dQw4w9WgXcQ"
    private val title = "Startup scheduler fixture"

    private val source = object : AppSourceAnalysisGateway {
        override fun analyze(sourceUrl: String) = CoreGatewayResult(
            CoreSourceAnalysis(
                sourceUrl = url, title = title,
                durationMs = 42_000L, thumbnailUrl = null,
                qualityLabel = "720p", estimatedBytes = 1024L,
                qualityOptions = listOf(CoreSourceQualityChoice("720p", 1024L, "video-720")),
            ), null,
        )
        override fun close() = Unit
    }

    private var gateway by mutableStateOf<AppDownloadControlGateway?>(null)
    private var starting by mutableStateOf(true)

    private fun showSetupAndTapDownload() {
        compose.setContent {
            OfflineYTPlayerApp(
                initialSharedUrl = url, sourceAnalysisGateway = source,
                downloadControlGateway = gateway, downloadSchedulerStarting = starting,
                onLibraryQueryChanged = {}, onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithText(title).assertIsDisplayed() }.isSuccess
        }
        compose.onNodeWithText("Download").performClick()
    }

    @Test
    fun aTapDuringStartupWaitsAndSchedulesOnceTheSchedulerArrives() {
        val enqueued = CopyOnWriteArrayList<String>()
        val controls = object : AppDownloadControlGateway by FakeDownloadControlGateway() {
            override fun enqueue(jobId: String, options: DownloadSelectionOptions): CoreGatewayResult<Boolean> {
                enqueued += "$jobId|${options.qualityChoiceId}"
                return CoreGatewayResult(true, null)
            }
        }

        showSetupAndTapDownload()

        compose.onNodeWithText(AddWorkflowPolicy.SchedulerStartingMessage).assertIsDisplayed()
        compose.onNodeWithText("Download").assertIsNotEnabled()
        compose.onNodeWithText(AddWorkflowPolicy.SchedulerUnavailableMessage).assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<String>(), enqueued) }

        compose.runOnIdle {
            gateway = controls
            starting = false
        }
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithText("Download scheduled", substring = true).assertIsDisplayed() }.isSuccess
        }
        compose.runOnIdle { assertEquals(listOf("$url|video-720"), enqueued) }
    }

    @Test
    fun aTapDuringStartupSurvivesLeavingAndReturningToAdd() {
        // Review 2026-12-14: leaving Add dropped the pending tap but kept "Getting ready…",
        // so nothing was ever scheduled.
        val enqueued = CopyOnWriteArrayList<String>()
        val controls = object : AppDownloadControlGateway by FakeDownloadControlGateway() {
            override fun enqueue(jobId: String, options: DownloadSelectionOptions): CoreGatewayResult<Boolean> {
                enqueued += jobId
                return CoreGatewayResult(true, null)
            }
        }

        showSetupAndTapDownload()
        compose.onNodeWithText(AddWorkflowPolicy.SchedulerStartingMessage).assertIsDisplayed()
        compose.onNodeWithText("Downloads").performClick()
        compose.onNodeWithText(AddWorkflowPolicy.SchedulerStartingMessage).assertDoesNotExist()
        compose.onNodeWithText("Add").performClick()
        compose.onNodeWithText(AddWorkflowPolicy.SchedulerStartingMessage).assertIsDisplayed()
        compose.onNodeWithText("Download").assertIsNotEnabled()

        compose.runOnIdle {
            gateway = controls
            starting = false
        }
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithText("Download scheduled", substring = true).assertIsDisplayed() }.isSuccess
        }
        compose.runOnIdle { assertEquals(listOf(url), enqueued) }
    }

    @Test
    fun startupFinishingWithoutASchedulerReportsItUnavailable() {
        showSetupAndTapDownload()
        compose.onNodeWithText(AddWorkflowPolicy.SchedulerStartingMessage).assertIsDisplayed()

        compose.runOnIdle { starting = false }

        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithText(AddWorkflowPolicy.SchedulerUnavailableMessage).assertIsDisplayed() }.isSuccess
        }
        compose.onNodeWithText(AddWorkflowPolicy.SchedulerStartingMessage).assertDoesNotExist()
    }
}
