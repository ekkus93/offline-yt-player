package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetailAsset
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetails
import com.ekkus.offlineytplayer.resilience.RecoveryUiAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryScreenLogicTest {
    private fun row(
        id: String,
        title: String = id,
        detail: String = "",
        completed: Boolean = true,
        videoPath: String? = "/data/$id.mp4",
        resume: Long = 0,
        duration: Long? = null,
    ) = LibraryRowModel(id, title, detail, completed, videoPath, resumePositionMs = resume, durationMs = duration)

    @Test
    fun continueWatchingPicksFirstPartlyWatchedPlayableItem() {
        val unwatched = row("a", resume = 0, duration = 100_000)
        val finished = row("b", resume = 100_000, duration = 100_000)
        val noVideo = row("c", videoPath = null, resume = 5_000, duration = 100_000)
        val incomplete = row("d", completed = false, resume = 5_000, duration = 100_000)
        val partly = row("e", resume = 5_000, duration = 100_000)
        val unknownDuration = row("f", resume = 5_000, duration = null)

        assertNull(emptyList<LibraryRowModel>().continueWatchingCandidate())
        assertNull(listOf(unwatched, finished, noVideo, incomplete).continueWatchingCandidate())
        assertSame(partly, listOf(unwatched, finished, noVideo, incomplete, partly, unknownDuration).continueWatchingCandidate())
        assertSame(unknownDuration, listOf(finished, unknownDuration).continueWatchingCandidate())
    }

    @Test
    fun watchedFractionIsNullWithoutProgressOrDurationAndClamped() {
        assertNull(row("a", resume = 0, duration = 1_000).watchedFraction())
        assertNull(row("b", resume = 500, duration = null).watchedFraction())
        assertNull(row("c", resume = 500, duration = 0).watchedFraction())
        assertEquals(0.25f, row("d", resume = 250, duration = 1_000).watchedFraction()!!, 0.0001f)
        assertEquals(1f, row("e", resume = 5_000, duration = 1_000).watchedFraction()!!, 0.0001f)
    }

    @Test
    fun libraryQueryMatchesTitleOrDetailCaseInsensitivelyAndIgnoresBlankQueries() {
        val item = row("a", title = "Rust Tutorial", detail = "1080p - Completed")
        assertTrue(item.matchesLibraryQuery(""))
        assertTrue(item.matchesLibraryQuery("   "))
        assertTrue(item.matchesLibraryQuery("rust"))
        assertTrue(item.matchesLibraryQuery("  TUTORIAL  "))
        assertTrue(item.matchesLibraryQuery("1080P"))
        assertFalse(item.matchesLibraryQuery("kotlin"))
    }

    @Test
    fun recoveryActionLabelsAreDistinctAndNonBlank() {
        val labels = RecoveryUiAction.entries.map { it.label() }
        assertEquals(RecoveryUiAction.entries.size, labels.toSet().size)
        assertTrue(labels.none { it.isBlank() })
        assertEquals("Reset local data", RecoveryUiAction.ResetLocalData.label())
        assertEquals("Upgrade app", RecoveryUiAction.UpgradeApplication.label())
    }

    private fun downloadRow(id: String, state: DownloadUiState) = DownloadRowModel(id, id, state, percent = null, size = "")

    @Test
    fun attentionCountOnlyCountsFailedRowsOfAReadyScreen() {
        val ready = DownloadsScreenState.Ready(
            listOf(
                downloadRow("a", DownloadUiState.Failed),
                downloadRow("b", DownloadUiState.Active),
                downloadRow("c", DownloadUiState.Failed),
                downloadRow("d", DownloadUiState.Canceled),
            ),
        )
        assertEquals(2, ready.attentionCount())
        assertEquals(0, DownloadsScreenState.Ready(emptyList()).attentionCount())
        assertEquals(0, DownloadsScreenState.Loading.attentionCount())
        assertEquals(0, DownloadsScreenState.Unavailable("x").attentionCount())
        assertEquals(0, DownloadsScreenState.Failed("x").attentionCount())
    }

    private fun details(durationMs: Long?, assets: Int, title: String = "Clip", quality: String = "720p") = CoreLibraryDetails(
        itemId = "i", provider = "youtube", mediaId = "m", canonicalUrl = null, displayTitle = title,
        durationMs = durationMs, qualityLabel = quality, completed = true, playbackPositionMs = 0, totalBytes = 42,
        assets = List(assets) { CoreLibraryDetailAsset("a$it", "video", "p$it", 1, null, false) },
    )

    @Test
    fun libraryDetailsSummaryHandlesUnknownNegativeDurationsAndPluralAssets() {
        assertEquals("Clip · 720p · 1:05 · 42 bytes · 1 asset", libraryDetailsSummary(details(65_000, 1)))
        assertEquals("Clip · 720p · 0:00 · 42 bytes · 0 assets", libraryDetailsSummary(details(-5_000, 0)))
        assertEquals("Clip · 720p · Unknown duration · 42 bytes · 2 assets", libraryDetailsSummary(details(null, 2)))
        assertEquals("Untitled video · Unknown quality · 0:01 · 42 bytes · 1 asset", libraryDetailsSummary(details(1_999, 1, title = " ", quality = "")))
    }
}
