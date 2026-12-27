package com.ekkus.offlineytplayer.downloads

import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.CoreDownloadChoices
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.DownloadSelectionOptions
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot

internal class SchedulingDownloadControlGateway(
    private val delegate: AppDownloadControlGateway,
    private val scheduler: DownloadExecutionScheduler,
    private val settingsSnapshot: () -> AppSettingsSnapshot,
    private val libraryRoot: String,
) : AppDownloadControlGateway {
    override fun enqueue(jobId: String): CoreGatewayResult<Boolean> = enqueue(jobId, null)

    override fun enqueue(jobId: String, choiceId: String?): CoreGatewayResult<Boolean> =
        scheduleAfterMutation(jobId, delegate.enqueue(jobId, choiceId))

    override fun enqueue(jobId: String, options: DownloadSelectionOptions): CoreGatewayResult<Boolean> =
        scheduleAfterMutation(jobId, delegate.enqueue(jobId, options))

    override fun schedule(jobId: String): CoreGatewayResult<Boolean> =
        scheduleAfterMutation(jobId, CoreGatewayResult(value = true, error = null))

    private fun scheduleAfterMutation(
        jobId: String,
        result: CoreGatewayResult<Boolean>,
    ): CoreGatewayResult<Boolean> {
        if (result.error != null || result.value != true) return result

        val settings = settingsSnapshot()
        val scheduleResult = try {
            scheduler.schedule(
                DownloadScheduleRequest(
                    queueItemId = jobId,
                    estimatedDownloadBytes = null,
                    networkPreference = if (settings.wifiOnlyDownloads) {
                        DownloadNetworkPreference.WifiOnly
                    } else {
                        DownloadNetworkPreference.AnyNetwork
                    },
                ),
            )
        } catch (_: RuntimeException) {
            null
        }
        if (scheduleResult?.accepted == true) return result

        return CoreGatewayResult(
            value = false,
            error = CoreGatewayError(
                kind = "scheduler_rejected",
                message = "Download state changed but Android runtime scheduling was rejected",
                retryable = true,
            ),
        )
    }

    override fun pause(jobId: String): CoreGatewayResult<Boolean> = delegate.pause(jobId)

    override fun resume(jobId: String): CoreGatewayResult<Boolean> {
        val result = delegate.resume(jobId)
        // A previous scheduler rejection may have left executable work Queued.
        // The Rust enqueue operation is idempotent for that durable state.
        val schedulable = if (result.error == null && result.value == false) {
            delegate.enqueue(jobId)
        } else {
            result
        }
        return scheduleAfterMutation(jobId, schedulable)
    }

    override fun cancel(jobId: String): CoreGatewayResult<Boolean> = delegate.cancel(jobId)

    override fun remove(jobId: String): CoreGatewayResult<Boolean> = delegate.removeDownload(libraryRoot, jobId)

    override fun downloadChoices(jobId: String): CoreGatewayResult<CoreDownloadChoices> =
        delegate.downloadChoices(libraryRoot, jobId)

    override fun chooseAgain(
        jobId: String,
        revision: String,
        selections: Map<String, String>,
    ): CoreGatewayResult<Boolean> =
        scheduleAfterMutation(jobId, delegate.chooseAgain(libraryRoot, jobId, revision, selections))

    override fun retry(jobId: String): CoreGatewayResult<Boolean> {
        // Plain retry reuses the old links, which may have expired; repairing the language
        // resolves fresh ones and replaces the failed download, also for a stored language
        // whose file is being fetched again (ADR 0008).
        delegate.subtitleDownload(jobId)?.let { subtitle ->
            val added = repairSubtitle(libraryRoot, subtitle.itemId, subtitle.trackId)
            return CoreGatewayResult(value = added.error == null && added.value != null, error = added.error)
        }
        val language = delegate.audioLanguageDownload(jobId)
            ?: return scheduleAfterMutation(jobId, delegate.retry(jobId))
        val added = repairAudioLanguage(libraryRoot, language.itemId, language.trackId)
        return CoreGatewayResult(value = added.error == null && added.value != null, error = added.error)
    }

    override fun audioLanguageDownload(jobId: String) = delegate.audioLanguageDownload(jobId)

    override fun addAudioLanguage(itemId: String, trackId: String): CoreGatewayResult<String> =
        scheduleLanguage(delegate.addAudioLanguage(itemId, trackId))

    override fun repairAudioLanguage(libraryRoot: String, itemId: String, trackId: String): CoreGatewayResult<String> =
        scheduleLanguage(delegate.repairAudioLanguage(libraryRoot, itemId, trackId))

    override fun subtitleDownload(jobId: String) = delegate.subtitleDownload(jobId)

    override fun addSubtitle(itemId: String, trackId: String): CoreGatewayResult<String> =
        scheduleLanguage(delegate.addSubtitle(itemId, trackId))

    override fun repairSubtitle(libraryRoot: String, itemId: String, trackId: String): CoreGatewayResult<String> =
        scheduleLanguage(delegate.repairSubtitle(libraryRoot, itemId, trackId))

    private fun scheduleLanguage(added: CoreGatewayResult<String>): CoreGatewayResult<String> {
        val jobId = added.value
        if (added.error != null || jobId == null) return added
        val scheduled = scheduleAfterMutation(jobId, CoreGatewayResult(value = true, error = null))
        return if (scheduled.error == null) added else CoreGatewayResult(value = null, error = scheduled.error)
    }

    override fun close() = delegate.close()
}
