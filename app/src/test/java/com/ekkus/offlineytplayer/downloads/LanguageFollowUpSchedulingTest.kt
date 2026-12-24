package com.ekkus.offlineytplayer.downloads

import com.ekkus.offlineytplayer.coregateway.CoreAudioLanguageDownload
import com.ekkus.offlineytplayer.coregateway.CoreDownloadSnapshot
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The download the worker creates by itself when a language fails (ADR 0008). */
class LanguageFollowUpSchedulingTest {
    private val followUpId = "audio:fr:fr.4@video"

    private fun snapshot(jobId: String, state: CoreDownloadState, retryAt: Long? = null) = CoreDownloadSnapshot(
        jobId, state, 0L, null, 0, retryAt, null,
        audioLanguage = if (jobId == followUpId) CoreAudioLanguageDownload("video", "fr", "fr.4") else null,
    )

    /** The parent completes and leaves [followUp] behind; running the follow-up gives [afterRun]. */
    private fun run(
        followUp: CoreDownloadState,
        afterRun: CoreDownloadState = followUp,
        stopped: Boolean = false,
    ): Pair<List<String>, Boolean> {
        var queue = listOf(snapshot("video", CoreDownloadState.QUEUED))
        val executed = mutableListOf<String>()
        val again = runUidtJobWork(
            queueItemId = "video",
            execute = { jobId ->
                executed += jobId
                queue = listOf(
                    snapshot("video", CoreDownloadState.COMPLETED),
                    snapshot(followUpId, if (jobId == followUpId) afterRun else followUp),
                )
            },
            queue = { queue },
            isStopped = { stopped },
        )
        return executed to again
    }

    @Test
    fun aWaitingFollowUpRunsInTheParentsJobAndKeepsItScheduledWhileItStillWaits() {
        assertEquals(listOf("video", followUpId) to true, run(CoreDownloadState.RETRY_WAIT))
    }

    @Test
    fun theJobEndsOnceTheFollowUpCompletesOrHasFailedForGood() {
        assertEquals(
            listOf("video", followUpId) to false,
            run(CoreDownloadState.RETRY_WAIT, afterRun = CoreDownloadState.COMPLETED),
        )
        assertEquals(listOf("video") to false, run(CoreDownloadState.FAILED))
    }

    @Test
    fun aStoppedJobDoesNotStartTheFollowUp() {
        assertEquals(listOf("video"), run(CoreDownloadState.RETRY_WAIT, stopped = true).first)
    }

    @Test
    fun anotherVideosFollowUpIsNotAdopted() {
        val queue = listOf(snapshot(followUpId, CoreDownloadState.RETRY_WAIT))

        assertEquals(emptyList<String>(), LanguageFollowUpPolicy.waitingJobIds("other", queue))
    }

    @Test
    fun foregroundServiceHandsOffToTheFollowUpAndWaitsForItsRetryTime() {
        val queue = listOf(
            snapshot("video", CoreDownloadState.COMPLETED),
            snapshot(followUpId, CoreDownloadState.RETRY_WAIT, retryAt = 2_000),
        )

        assertEquals(followUpId, ForegroundQueueHandoffPolicy.nextWaitingItem("video", queue, emptySet()))
        // Too early to claim: the service stays and relaunches when the retry time arrives.
        assertEquals(
            1_500L,
            ForegroundRetryWaitPolicy.relaunchDelayMs(
                state = CoreDownloadState.RETRY_WAIT,
                decision = DownloadNetworkDecision.Allow,
                retryAtEpochMs = 2_000,
                nowEpochMs = 1_000,
                claimed = false,
            ),
        )
    }

    @Test
    fun appStartAndReturnToForegroundRecoverTheFollowUpButNotAFailedOne() {
        // Boot only defers to app startup, which runs this same recovery.
        assertTrue(
            followUpId in WaitingDownloadRecovery.waitingJobIds(
                listOf(snapshot(followUpId, CoreDownloadState.RETRY_WAIT)),
            ),
        )
        assertFalse(
            followUpId in WaitingDownloadRecovery.waitingJobIds(
                listOf(snapshot(followUpId, CoreDownloadState.FAILED)),
            ),
        )
    }
}
