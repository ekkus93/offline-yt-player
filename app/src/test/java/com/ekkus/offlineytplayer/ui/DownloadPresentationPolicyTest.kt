package com.ekkus.offlineytplayer.ui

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
    ) = DownloadRowModel("id-${state.name}", "Title", state, percent, size, error, speedLabel = speed, etaLabel = eta)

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
        assertEquals("Connection lost. It will resume on Wi-Fi.", DownloadPresentationPolicy.friendlyError("Network lost"))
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
