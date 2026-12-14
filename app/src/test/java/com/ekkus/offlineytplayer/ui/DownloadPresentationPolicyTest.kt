package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.downloads.DownloadConnectivity
import com.ekkus.offlineytplayer.downloads.DownloadNetworkPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadPresentationPolicyTest {
    private fun row(
        state: DownloadUiState,
        percent: Int? = 40,
        size: String = "40 / 100 MB",
        speed: String = "Speed unavailable",
        eta: String = "ETA unavailable",
        error: String? = null,
        waiting: String? = null,
    ) = DownloadRowModel(
        "id-${state.name}", "Title", state, percent, size, error,
        speedLabel = speed, etaLabel = eta, waitingLabel = waiting,
    )

    @Test
    fun waitingRowsAreCountedApartFromDownloadingOnes() {
        assertEquals(
            "1 downloading · 1 waiting",
            DownloadPresentationPolicy.summary(
                listOf(row(DownloadUiState.Active), row(DownloadUiState.Active, waiting = "Waiting for Wi-Fi")),
            ),
        )
    }

    @Test
    fun waitingStatusLineReplacesStaleSpeedAndEta() {
        // A54 2026-12-14: after Wi-Fi loss the row kept its last speed and read as downloading.
        assertEquals(
            "Waiting for Wi-Fi · 40 / 100 MB",
            DownloadPresentationPolicy.statusLine(
                row(DownloadUiState.Active, speed = "514 KB/s", eta = "10 min left", waiting = "Waiting for Wi-Fi"),
            ),
        )
        assertEquals(
            "Waiting to retry · Progress unknown · 2048 bytes",
            DownloadPresentationPolicy.statusLine(
                row(DownloadUiState.Active, percent = null, size = "2048 bytes", waiting = "Waiting to retry"),
            ),
        )
    }

    @Test
    fun waitLabelNamesTheMissingNetworkOnlyWhenPolicyBlocksIt() {
        val wifiOnly = DownloadNetworkPreference.WifiOnly
        val any = DownloadNetworkPreference.AnyNetwork
        assertEquals("Waiting for Wi-Fi", DownloadWaitPolicy.label(wifiOnly, DownloadConnectivity.Metered))
        assertEquals("Waiting for Wi-Fi", DownloadWaitPolicy.label(wifiOnly, DownloadConnectivity.None))
        assertEquals("Waiting for Wi-Fi", DownloadWaitPolicy.label(wifiOnly, DownloadConnectivity.UnmeteredNonWifi))
        assertEquals("Waiting for a connection", DownloadWaitPolicy.label(any, DownloadConnectivity.None))
        // The allowed network is up, so the wait is a server or transfer retry.
        assertEquals("Waiting to retry", DownloadWaitPolicy.label(wifiOnly, DownloadConnectivity.Unmetered))
        assertEquals("Waiting to retry", DownloadWaitPolicy.label(any, DownloadConnectivity.Metered))
        // Unknown connectivity never blames the network.
        assertEquals("Waiting to retry", DownloadWaitPolicy.label(wifiOnly, null))
    }

    @Test
    fun aFailedConnectionDoesNotPromiseAnAutomaticResume() {
        // FAILED is terminal: no coordinator resumes it, so only the user's Retry can.
        val message = DownloadPresentationPolicy.friendlyError("Network response body read failed")
        assertEquals("Connection lost. Tap Retry.", message)
        assertFalse(message.contains("resume", ignoreCase = true))
    }

    @Test
    fun summaryListsOnlyNonZeroPartsAndHidesWhenEmpty() {
        assertNull(DownloadPresentationPolicy.summary(emptyList()))
        assertNull(DownloadPresentationPolicy.summary(listOf(row(DownloadUiState.Completed), row(DownloadUiState.Canceled))))
        assertEquals(
            "1 downloading · 1 paused · 1 needs attention",
            DownloadPresentationPolicy.summary(
                listOf(row(DownloadUiState.Active), row(DownloadUiState.Paused), row(DownloadUiState.Failed), row(DownloadUiState.Completed)),
            ),
        )
        assertEquals(
            "2 need attention",
            DownloadPresentationPolicy.summary(listOf(row(DownloadUiState.Failed), row(DownloadUiState.Failed))),
        )
    }

    @Test
    fun statusLineOmitsUnavailableSpeedAndEta() {
        assertEquals("40 / 100 MB", DownloadPresentationPolicy.statusLine(row(DownloadUiState.Active)))
        assertEquals(
            "40 / 100 MB · 2.4 MB/s · ETA 24s",
            DownloadPresentationPolicy.statusLine(row(DownloadUiState.Active, speed = "2.4 MB/s", eta = "ETA 24s")),
        )
        assertEquals(
            "Progress unknown · 2048 bytes",
            DownloadPresentationPolicy.statusLine(row(DownloadUiState.Active, percent = null, size = "2048 bytes")),
        )
        assertEquals("Paused · 40 / 100 MB", DownloadPresentationPolicy.statusLine(row(DownloadUiState.Paused)))
        assertEquals("Stopped at 37%", DownloadPresentationPolicy.statusLine(row(DownloadUiState.Failed, percent = 37)))
        assertEquals("Download failed", DownloadPresentationPolicy.statusLine(row(DownloadUiState.Failed, percent = null)))
        assertEquals("Saved to your library", DownloadPresentationPolicy.statusLine(row(DownloadUiState.Completed)))
        assertEquals("Canceled · 40 / 100 MB", DownloadPresentationPolicy.statusLine(row(DownloadUiState.Canceled)))
    }

    @Test
    fun friendlyErrorMapsKnownKindsAndRedactsFallback() {
        assertEquals("Not enough storage space.", DownloadPresentationPolicy.friendlyError("Not enough free storage for this download"))
        assertEquals("Connection lost. Tap Retry.", DownloadPresentationPolicy.friendlyError("Network lost"))
        assertEquals("Something went wrong.", DownloadPresentationPolicy.friendlyError("  "))
        assertEquals("Something went wrong.", DownloadPresentationPolicy.friendlyError(null))
        assertEquals("Error: Disk write failure", DownloadPresentationPolicy.friendlyError("Disk write failure"))
        val fallback = DownloadPresentationPolicy.friendlyError("Authorization: Bearer SECRET_TOKEN_123")
        assertFalse(fallback, fallback.contains("SECRET_TOKEN_123"))
    }

    @Test
    fun attentionCountCountsFailedRowsOnlyWhenReady() {
        val ready = DownloadsScreenState.Ready(
            listOf(row(DownloadUiState.Failed), row(DownloadUiState.Failed), row(DownloadUiState.Active), row(DownloadUiState.Canceled)),
        )
        assertEquals(2, ready.attentionCount())
        assertEquals(0, DownloadsScreenState.Loading.attentionCount())
        assertEquals(0, DownloadsScreenState.Failed("x").attentionCount())
    }
}
