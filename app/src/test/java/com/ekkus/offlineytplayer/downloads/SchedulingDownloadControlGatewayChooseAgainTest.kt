package com.ekkus.offlineytplayer.downloads

import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.CoreDownloadChoices
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.FakeDownloadControlGateway
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

class SchedulingDownloadControlGatewayChooseAgainTest {
    private val roots = mutableListOf<String>()
    private var written = true
    private val delegate = object : AppDownloadControlGateway by FakeDownloadControlGateway() {
        override fun downloadChoices(libraryRoot: String, jobId: String): CoreGatewayResult<CoreDownloadChoices> {
            roots += libraryRoot
            return CoreGatewayResult(CoreDownloadChoices(revision = "r"), null)
        }

        override fun chooseAgain(
            libraryRoot: String,
            jobId: String,
            revision: String,
            selections: Map<String, String>,
        ): CoreGatewayResult<Boolean> {
            roots += libraryRoot
            return CoreGatewayResult(written, null)
        }
    }
    private val scheduled = mutableListOf<DownloadScheduleRequest>()
    private var accept = true
    private val gateway = SchedulingDownloadControlGateway(
        delegate = delegate,
        scheduler = object : DownloadExecutionScheduler {
            override fun schedule(request: DownloadScheduleRequest): DownloadScheduleResult {
                scheduled += request
                return DownloadScheduleResult(DownloadSchedulerKind.UserInitiatedDataTransferJob, accept)
            }
        },
        settingsSnapshot = { AppSettingsSnapshot(wifiOnlyDownloads = true) },
        libraryRoot = "/library",
    )

    @Test
    fun theChoicesAreReadAboutThisLibraryAndNothingIsScheduled() {
        assertEquals("r", gateway.downloadChoices("job").value?.revision)

        assertEquals(listOf("/library"), roots)
        assertEquals(emptyList<DownloadScheduleRequest>(), scheduled)
    }

    @Test
    fun anAppliedChoiceSchedulesTheDownload() {
        assertEquals(CoreGatewayResult(true, null), gateway.chooseAgain("job", "r", mapOf("audio" to "a")))

        assertEquals(listOf("/library"), roots)
        assertEquals(listOf("job"), scheduled.map { it.queueItemId })
        assertEquals(DownloadNetworkPreference.WifiOnly, scheduled.single().networkPreference)
    }

    @Test
    fun aStaleChoiceSchedulesNothing() {
        written = false

        assertEquals(CoreGatewayResult(false, null), gateway.chooseAgain("job", "r", emptyMap()))

        assertEquals(emptyList<DownloadScheduleRequest>(), scheduled)
    }

    @Test
    fun aSchedulerRejectionIsReported() {
        accept = false

        assertEquals("scheduler_rejected", gateway.chooseAgain("job", "r", emptyMap()).error?.kind)
    }
}
