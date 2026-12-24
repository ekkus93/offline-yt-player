package com.ekkus.offlineytplayer

import com.ekkus.offlineytplayer.coregateway.CoreAudioLanguageDownload
import com.ekkus.offlineytplayer.coregateway.CoreDownloadSnapshot
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.ui.DownloadWaitPolicy
import com.ekkus.offlineytplayer.ui.DownloadsScreenState
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadPresentationScreenMappingTest {
    private val snapshot = CoreDownloadSnapshot(
        jobId = "job-1",
        state = CoreDownloadState.DOWNLOADING,
        bytesDownloaded = 25,
        totalBytes = 100,
        attempt = 1,
        retryAtEpochMs = null,
        lastError = null,
    )

    @Test
    fun missingPresentationTitleFailsClosed() {
        val state = CoreGatewayResult(value = listOf(snapshot), error = null)
            .toDownloadsScreenState(emptyMap())

        assertEquals(
            DownloadsScreenState.Failed("Download presentation metadata is unavailable."),
            state,
        )
    }

    @Test
    fun blankPresentationTitleFailsClosed() {
        val state = CoreGatewayResult(value = listOf(snapshot), error = null)
            .toDownloadsScreenState(mapOf("job-1" to "   "))

        assertTrue(state is DownloadsScreenState.Failed)
    }

    @Test
    fun persistedPresentationTitleIsUsedWithoutFabrication() {
        val state = CoreGatewayResult(value = listOf(snapshot), error = null)
            .toDownloadsScreenState(mapOf("job-1" to "Saved title"))

        state as DownloadsScreenState.Ready
        assertEquals("Saved title", state.rows.single().title)
    }

    @Test
    fun onlyRetryWaitRowsCarryTheWaitingLabel() {
        val waiting = snapshot.copy(jobId = "job-2", state = CoreDownloadState.RETRY_WAIT)
        val state = CoreGatewayResult(value = listOf(snapshot, waiting), error = null)
            .toDownloadsScreenState(
                mapOf("job-1" to "Moving", "job-2" to "Stalled"),
                waitingLabel = "Waiting for Wi-Fi",
            )

        state as DownloadsScreenState.Ready
        assertNull(state.rows.single { it.id == "job-1" }.waitingLabel)
        assertEquals("Waiting for Wi-Fi", state.rows.single { it.id == "job-2" }.waitingLabel)
    }

    @Test
    fun aQueuedRowShowsOnlyANetworkWaitingLabel() {
        val queued = snapshot.copy(state = CoreDownloadState.QUEUED)
        fun labelFor(waitingLabel: String) = (
            CoreGatewayResult(value = listOf(queued), error = null)
                .toDownloadsScreenState(mapOf("job-1" to "Queued"), waitingLabel = waitingLabel)
                as DownloadsScreenState.Ready
            ).rows.single().waitingLabel

        assertEquals("Waiting for Wi-Fi", labelFor(DownloadWaitPolicy.WaitingForWifi))
        assertEquals("Waiting for a connection", labelFor(DownloadWaitPolicy.WaitingForConnection))
        // Network allowed (or unknown): it is about to start, not retrying.
        assertNull(labelFor(DownloadWaitPolicy.WaitingToRetry))
    }

    @Test
    fun retryWaitDefaultsToANetworkNeutralLabel() {
        val state = CoreGatewayResult(
            value = listOf(snapshot.copy(state = CoreDownloadState.RETRY_WAIT)),
            error = null,
        ).toDownloadsScreenState(mapOf("job-1" to "Stalled"))

        state as DownloadsScreenState.Ready
        assertEquals("Waiting to retry", state.rows.single().waitingLabel)
    }

    @Test
    fun aLanguageDownloadRowCarriesItsLanguageAndAnOrdinaryRowDoesNot() {
        val language = snapshot.copy(
            jobId = "audio:fr:fr.4@item",
            audioLanguage = CoreAudioLanguageDownload("item", "fr", "fr.4"),
        )

        // The row names the language in the device's language, so fix it for the assertion.
        val deviceLocale = Locale.getDefault()
        val state = try {
            Locale.setDefault(Locale.US)
            CoreGatewayResult(value = listOf(snapshot, language), error = null)
                .toDownloadsScreenState(mapOf("job-1" to "Video", language.jobId to "Video"))
        } finally {
            Locale.setDefault(deviceLocale)
        }

        val rows = (state as DownloadsScreenState.Ready).rows
        assertNull(rows[0].audioLanguage)
        assertEquals("Audio: French", rows[1].audioLanguage?.label)
        assertEquals("Video", rows[1].title)
    }
}
