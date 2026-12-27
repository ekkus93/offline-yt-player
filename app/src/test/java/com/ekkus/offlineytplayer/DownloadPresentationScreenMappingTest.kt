package com.ekkus.offlineytplayer

import com.ekkus.offlineytplayer.coregateway.CoreAudioLanguageDownload
import com.ekkus.offlineytplayer.coregateway.CoreDownloadSnapshot
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.ui.DownloadPresentationPolicy
import com.ekkus.offlineytplayer.ui.DownloadRowAction
import com.ekkus.offlineytplayer.ui.DownloadScreenPolicy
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
    fun aRowWithoutAStoredTitleDoesNotBlankTheList() {
        val failed = snapshot.copy(jobId = "repair:item", state = CoreDownloadState.FAILED)
        listOf(emptyMap(), mapOf("repair:item" to "   ")).forEach { untitled ->
            val state = CoreGatewayResult(value = listOf(snapshot, failed), error = null)
                .toDownloadsScreenState(untitled + ("job-1" to "Saved title"))

            state as DownloadsScreenState.Ready
            assertEquals(listOf("Saved title", "Untitled download"), state.rows.map { it.title })
            assertEquals(
                listOf(DownloadRowAction.Remove),
                DownloadScreenPolicy.legalActions(state.rows.last()),
            )
        }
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
    fun theFiveWaitingAndMovingStatesReadDifferently() {
        fun row(state: CoreDownloadState, bytes: Long, waitingLabel: String = DownloadWaitPolicy.WaitingToRetry) = (
            CoreGatewayResult(value = listOf(snapshot.copy(state = state, bytesDownloaded = bytes)), error = null)
                .toDownloadsScreenState(
                    mapOf("job-1" to "Video"),
                    // A speed sample left over from before the download stopped.
                    liveMetrics = mapOf("job-1" to DownloadLiveMetrics(bytesPerSecond = 2_000, etaSeconds = 30)),
                    waitingLabel = waitingLabel,
                ) as DownloadsScreenState.Ready
            ).rows.single()

        val queued = row(CoreDownloadState.QUEUED, 0)
        val starting = row(CoreDownloadState.DOWNLOADING, 0)
        val blocked = row(CoreDownloadState.QUEUED, 0, DownloadWaitPolicy.WaitingForWifi)
        val retrying = row(CoreDownloadState.RETRY_WAIT, 0)
        val moving = row(CoreDownloadState.DOWNLOADING, 25)

        assertEquals("Queued, 100 B", DownloadPresentationPolicy.statusLine(queued))
        assertNull("a queued row shows no percentage", queued.percent)
        assertEquals("0 B of 100 B, 30 s left", DownloadPresentationPolicy.statusLine(starting))
        assertEquals("Waiting for Wi-Fi, 0 B of 100 B", DownloadPresentationPolicy.statusLine(blocked))
        assertEquals("Waiting to retry, 0 B of 100 B", DownloadPresentationPolicy.statusLine(retrying))
        assertEquals("25 B of 100 B, 30 s left", DownloadPresentationPolicy.statusLine(moving))
        assertEquals(
            "2 downloading, 1 queued, 2 waiting",
            DownloadPresentationPolicy.summary(listOf(queued, starting, blocked, retrying, moving)),
        )
        val details = DownloadScreenPolicy.detail(queued)
        assertTrue(details, details.startsWith("Queued") && "/s " !in details && "left" !in details)
    }

    @Test
    fun aQueuedRowThatAlreadyHasBytesKeepsThem() {
        fun line(total: Long?, bytes: Long) = (
            CoreGatewayResult(
                value = listOf(snapshot.copy(state = CoreDownloadState.QUEUED, bytesDownloaded = bytes, totalBytes = total)),
                error = null,
            ).toDownloadsScreenState(mapOf("job-1" to "Video")) as DownloadsScreenState.Ready
            ).rows.single().let(DownloadPresentationPolicy::statusLine)

        assertEquals("Queued, 25 B of 100 B", line(100, 25))
        assertEquals("Queued, 25 B", line(null, 25))
        assertEquals("Queued", line(null, 0))

        val unsized = CoreGatewayResult(
            value = listOf(snapshot.copy(state = CoreDownloadState.QUEUED, bytesDownloaded = 0, totalBytes = null)),
            error = null,
        ).toDownloadsScreenState(mapOf("job-1" to "Video")) as DownloadsScreenState.Ready
        assertEquals(
            "Queued · Progress unknown · Speed unavailable · ETA unavailable",
            DownloadScreenPolicy.detail(unsized.rows.single()),
        )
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

    /** SelectionUnavailable, under the generated name and the core's (ADR 0008). */
    @Test
    fun aGoneSelectionSaysHowToChooseAgain() {
        listOf("SELECTION_UNAVAILABLE", "SelectionUnavailable").forEach { kind ->
            val error = CoreGatewayError(kind, "The source no longer offers the requested format", false)
            val video = snapshot.copy(state = CoreDownloadState.FAILED, lastError = error)
            val language = video.copy(
                jobId = "audio:fr:fr.4@job-1",
                audioLanguage = CoreAudioLanguageDownload("job-1", "fr", "fr.4"),
            )
            val state = CoreGatewayResult(value = listOf(video, language), error = null)
                .toDownloadsScreenState(mapOf("job-1" to "Film", "audio:fr:fr.4@job-1" to "Film"))

            state as DownloadsScreenState.Ready
            val (videoRow, languageRow) = state.rows
            // Retry would fail the same way, so the whole video is chosen again.
            assertEquals(
                listOf(DownloadRowAction.ChooseAgain, DownloadRowAction.Remove),
                DownloadScreenPolicy.legalActions(videoRow),
            )
            assertEquals(
                "Stopped: choose again to continue",
                DownloadPresentationPolicy.statusLine(videoRow),
            )
            // Retry on a language resolves it afresh, which chooses it again.
            assertEquals(
                listOf(DownloadRowAction.Retry, DownloadRowAction.Remove),
                DownloadScreenPolicy.legalActions(languageRow),
            )
            assertEquals(
                "French audio stopped: Retry gets the current version",
                DownloadPresentationPolicy.statusLine(languageRow),
            )
            state.rows.forEach {
                assertTrue(DownloadScreenPolicy.detail(it).endsWith("Reason: What you chose can't be matched now"))
            }
        }
    }
}
