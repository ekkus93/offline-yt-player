package com.ekkus.offlineytplayer.downloads

import com.ekkus.offlineytplayer.coregateway.CoreDownloadSnapshot
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which durable rows need a scheduler entry when the app returns to the foreground. */
class WaitingDownloadIdsTest {
    private fun snapshot(id: String, state: CoreDownloadState) = CoreDownloadSnapshot(
        jobId = id,
        state = state,
        bytesDownloaded = 0,
        totalBytes = null,
        attempt = 0,
        retryAtEpochMs = null,
        lastError = null,
    )

    @Test
    fun onlyQueuedAndRetryWaitRowsAreWaitingAndOrderIsKept() {
        val rows = CoreDownloadState.values().mapIndexed { index, state -> snapshot("job-$index-${state.name}", state) }
        assertEquals(
            listOf("job-0-QUEUED", "job-4-RETRY_WAIT"),
            WaitingDownloadRecovery.waitingJobIds(rows),
        )
    }

    @Test
    fun activePausedFinishedAndFailedRowsAreNeverRescheduled() {
        val rows = listOf(
            CoreDownloadState.RESOLVING, CoreDownloadState.DOWNLOADING, CoreDownloadState.PAUSED,
            CoreDownloadState.FAILED, CoreDownloadState.VERIFYING, CoreDownloadState.COMPLETED, CoreDownloadState.CANCELED,
        ).map { snapshot("j-${it.name}", it) }
        assertEquals(emptyList<String>(), WaitingDownloadRecovery.waitingJobIds(rows))
        assertEquals(emptyList<String>(), WaitingDownloadRecovery.waitingJobIds(emptyList()))
    }
}
