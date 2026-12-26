package com.ekkus.offlineytplayer.downloads

import com.ekkus.offlineytplayer.coregateway.CoreDownloadSnapshot
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState

/**
 * Killing or updating the app cancels its scheduled jobs and stops its foreground service,
 * and nothing else wakes durable work that was QUEUED or RETRY_WAIT: the row sat in
 * "Waiting to retry" until the user paused and resumed it (API 29 emulator, 2026-12-14).
 * Each time the app comes to the foreground, make sure such work has a scheduler entry.
 */
internal object WaitingDownloadRecovery {
    fun waitingJobIds(snapshots: List<CoreDownloadSnapshot>): List<String> =
        snapshots
            .filter { it.state == CoreDownloadState.QUEUED || it.state == CoreDownloadState.RETRY_WAIT }
            .map { it.jobId }

    /** Returns how many waiting downloads the scheduler accepted. Never throws. */
    fun ensureScheduled(
        snapshots: List<CoreDownloadSnapshot>,
        scheduler: DownloadExecutionScheduler,
        networkPreference: DownloadNetworkPreference,
    ): Int = waitingJobIds(snapshots).count { jobId ->
        runCatching {
            scheduler.ensureScheduled(
                DownloadScheduleRequest(queueItemId = jobId, networkPreference = networkPreference),
            ).accepted
        }.getOrDefault(false)
    }
}

/**
 * A language that fails while its video succeeds becomes a download the app never
 * enqueued, created by the worker itself and waiting to retry.
 */
internal object LanguageFollowUpPolicy {
    fun waitingJobIds(itemId: String, snapshots: List<CoreDownloadSnapshot>): List<String> =
        WaitingDownloadRecovery.waitingJobIds(snapshots.filter { it.audioLanguage?.itemId == itemId || it.subtitles?.itemId == itemId })
}
