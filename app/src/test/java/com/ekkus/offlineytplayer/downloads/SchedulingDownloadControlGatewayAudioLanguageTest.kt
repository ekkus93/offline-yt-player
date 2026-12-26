package com.ekkus.offlineytplayer.downloads

import com.ekkus.offlineytplayer.coregateway.CoreAudioLanguageDownload
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreSubtitleDownload
import com.ekkus.offlineytplayer.coregateway.DownloadSelectionOptions
import com.ekkus.offlineytplayer.coregateway.FakeDownloadControlGateway
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

class SchedulingDownloadControlGatewayAudioLanguageTest {
    private val delegate = FakeDownloadControlGateway().apply {
        audioLanguageDownloads["failed-language"] = CoreAudioLanguageDownload("item", "fr", "fr.4")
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
    fun retryingAFailedLanguageRepairsItAndSchedulesTheReturnedDownload() {
        assertEquals(CoreGatewayResult(value = true, error = null), gateway.retry("failed-language"))

        // Adding refuses a language the video already records, so retry goes through repair.
        assertEquals(listOf(Triple("/library", "item", "fr.4")), delegate.repairedAudioLanguages)
        assertEquals(emptyList<Pair<String, String>>(), delegate.addedAudioLanguages)
        assertEquals(emptyList<String>(), delegate.retriedJobIds)
        assertEquals(listOf("language-job"), scheduled.map { it.queueItemId })
        assertEquals(DownloadNetworkPreference.WifiOnly, scheduled.single().networkPreference)
    }

    @Test
    fun otherDownloadsKeepPlainRetry() {
        gateway.retry("video")

        assertEquals(listOf("video"), delegate.retriedJobIds)
        assertEquals(emptyList<Pair<String, String>>(), delegate.addedAudioLanguages)
        assertEquals(listOf("video"), scheduled.map { it.queueItemId })
    }

    @Test
    fun aRefusedOrEmptyRepairSchedulesNothing() {
        val error = CoreGatewayError("NETWORK_UNAVAILABLE", "offline", true)
        delegate.repairAudioLanguageResult = CoreGatewayResult(value = null, error = error)
        assertEquals(CoreGatewayResult(value = false, error = error), gateway.retry("failed-language"))

        delegate.repairAudioLanguageResult = CoreGatewayResult(value = null, error = null)
        assertEquals(CoreGatewayResult(value = false, error = null), gateway.retry("failed-language"))

        assertEquals(emptyList<DownloadScheduleRequest>(), scheduled)
    }

    @Test
    fun aSchedulerRejectionOfALanguageIsReported() {
        accept = false

        assertEquals("scheduler_rejected", gateway.addAudioLanguage("item", "fr.4").error?.kind)
    }

    @Test
    fun aSchedulerRejectionOfARepairIsReported() {
        accept = false

        assertEquals("scheduler_rejected", gateway.repairAudioLanguage("/library", "item", "fr.4").error?.kind)
    }

    @Test
    fun extraLanguagesReachTheDelegateAndAreScheduledLikeAnyEnqueue() {
        val options = DownloadSelectionOptions("q", extraAudioTrackIds = listOf("fr.4"))

        gateway.enqueue("video", options)

        assertEquals(listOf(options), delegate.enqueuedSelections)
        assertEquals(listOf("video"), scheduled.map { it.queueItemId })
    }

    @Test
    fun subtitlesAreScheduledAndRetriedThroughRepair() {
        delegate.subtitleDownloads["failed-subtitles"] = CoreSubtitleDownload("item", "fr", "fr.vtt")

        gateway.addSubtitle("item", "fr.vtt")
        assertEquals(CoreGatewayResult(value = true, error = null), gateway.retry("failed-subtitles"))

        assertEquals(listOf("item" to "fr.vtt"), delegate.addedSubtitles)
        assertEquals(listOf(Triple("/library", "item", "fr.vtt")), delegate.repairedSubtitles)
        assertEquals(emptyList<String>(), delegate.retriedJobIds)
        assertEquals(listOf("subtitle-job", "subtitle-job"), scheduled.map { it.queueItemId })
        assertEquals(DownloadNetworkPreference.WifiOnly, scheduled.first().networkPreference)
    }
}
