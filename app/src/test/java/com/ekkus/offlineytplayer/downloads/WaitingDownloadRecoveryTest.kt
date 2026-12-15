package com.ekkus.offlineytplayer.downloads

import com.ekkus.offlineytplayer.coregateway.CoreDownloadSnapshot
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WaitingDownloadRecoveryTest {
    private fun snapshot(jobId: String, state: CoreDownloadState) =
        CoreDownloadSnapshot(jobId, state, 0L, null, 1, null, null)

    private class RecordingScheduler(private val failFor: Set<String> = emptySet()) : DownloadExecutionScheduler {
        val ensured = mutableListOf<DownloadScheduleRequest>()
        val scheduled = mutableListOf<DownloadScheduleRequest>()

        override fun schedule(request: DownloadScheduleRequest): DownloadScheduleResult {
            scheduled += request
            return DownloadScheduleResult(DownloadSchedulerKind.UserInitiatedDataTransferJob, accepted = true)
        }

        override fun ensureScheduled(request: DownloadScheduleRequest): DownloadScheduleResult {
            if (request.queueItemId in failFor) throw SecurityException("not visible")
            ensured += request
            return DownloadScheduleResult(DownloadSchedulerKind.UserInitiatedDataTransferJob, accepted = true)
        }
    }

    @Test
    fun onlyQueuedAndRetryWaitingDownloadsAreRecovered() {
        // API 29 emulator 2026-12-14: after the app was replaced, a RETRY_WAIT row stayed
        // "Waiting to retry" with no request reaching the server.
        val snapshots = CoreDownloadState.values().map { snapshot("job-${it.name}", it) }
        val scheduler = RecordingScheduler()

        val accepted = WaitingDownloadRecovery.ensureScheduled(
            snapshots,
            scheduler,
            DownloadNetworkPreference.WifiOnly,
        )

        assertEquals(2, accepted)
        assertEquals(listOf("job-QUEUED", "job-RETRY_WAIT"), scheduler.ensured.map { it.queueItemId })
        assertEquals(setOf(DownloadNetworkPreference.WifiOnly), scheduler.ensured.map { it.networkPreference }.toSet())
        // Recovery never replaces a job: replacing a running user-initiated job stops it.
        assertEquals(emptyList<DownloadScheduleRequest>(), scheduler.scheduled)
    }

    @Test
    fun aSchedulerFailureForOneDownloadDoesNotStopTheOthers() {
        val snapshots = listOf(
            snapshot("rejected", CoreDownloadState.QUEUED),
            snapshot("waiting", CoreDownloadState.RETRY_WAIT),
        )
        val scheduler = RecordingScheduler(failFor = setOf("rejected"))

        assertEquals(1, WaitingDownloadRecovery.ensureScheduled(snapshots, scheduler, DownloadNetworkPreference.AnyNetwork))
        assertEquals(listOf("waiting"), scheduler.ensured.map { it.queueItemId })
    }

    @Test
    fun existingJobLookupFindsOnlyThisItemsUserInitiatedJob() {
        val base = DownloadUserInitiatedJobService.JobIdBase
        val occupied = mapOf(
            base + 3 to "other",
            base + 7 to "mine",
            42 to "mine", // outside the download job range: some other component's job
        )
        assertEquals(base + 7, DownloadExecutionSchedulerPolicy.existingJobId("mine", occupied))
        assertNull(DownloadExecutionSchedulerPolicy.existingJobId("absent", occupied))
        assertNull(DownloadExecutionSchedulerPolicy.existingJobId("mine", mapOf(42 to "mine")))
    }
}
