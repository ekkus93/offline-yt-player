package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetailAsset
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetails
import com.ekkus.offlineytplayer.coregateway.CoreSourceAudioTrack
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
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

    @Test
    fun theFeaturedVideoIsTheOneToContinueElseTheFirstThatPlays() {
        val unplayable = row("a", videoPath = null)
        val fresh = row("b")
        val partly = row("c", resume = 5_000, duration = 100_000)
        assertNull(listOf(unplayable).featuredCandidate())
        assertSame(fresh, listOf(unplayable, fresh).featuredCandidate())
        assertSame(partly, listOf(unplayable, fresh, partly).featuredCandidate())
    }

    private fun details(provider: String = "youtube", assets: List<CoreLibraryDetailAsset> = emptyList()) = CoreLibraryDetails(
        itemId = "i", provider = provider, mediaId = "m", canonicalUrl = null, displayTitle = "Clip",
        durationMs = 42 * 60_000L, qualityLabel = "1080p", completed = true, playbackPositionMs = 0, totalBytes = 1_200_000_000,
        assets = assets,
    )

    @Test
    fun detailsFactsLeaveOutQualityAndSourceUntilTheRepositoryAnswers() {
        val item = row("i", duration = 42 * 60_000L)
        assertEquals(listOf("Length" to "42 min"), libraryFacts(item, null))
        assertEquals(
            listOf("Length" to "42 min", "Quality" to "1080p", "Size on this phone" to "1.2 GB", "From" to "YouTube"),
            libraryFacts(item, details()),
        )
    }

    private val withLanguages = row("i").copy(
        storedAudio = StoredAudioLanguages(
            originalDisplayName = "Portuguese",
            extraTracks = listOf(LocalExtraAudioTrack("en", "/data/en.m4a", "en", "English")),
        ),
    )

    private val offered = listOf(
        CoreSourceAudioTrack("pt", "pt", "Portuguese", true, null),
        CoreSourceAudioTrack("en", "en", "English", false, 39_000_000),
        CoreSourceAudioTrack("es", "es", "Spanish", false, 39_000_000),
    )

    @Test
    fun audioRowsKeepTheOriginalThenStoredThenOfferedLanguages() {
        val asset = CoreLibraryDetailAsset("audio:en:en", "audio", "en.m4a", 39_000_000, null, false)
        val original = CoreLibraryDetailAsset("audio", "audio", "audio.m4a", 39_000_000, null, false)
        val rows = libraryAudioRows(withLanguages, details(assets = listOf(original, asset)), offered)
        assertEquals(listOf("Portuguese", "English", "Spanish"), rows.map { it.name })
        assertEquals(listOf(true, true, false), rows.map { it.stored })
        assertTrue(rows.first().original)
        assertEquals("3 languages, 117 MB of audio", libraryAudioTotal(rows, setOf("en", "es")))
        assertEquals("1 language, 39.0 MB of audio", libraryAudioTotal(rows, emptySet()))
        assertNull(libraryAudioRemovalWarning(rows, setOf("en", "es")))
        assertEquals("English is deleted from this phone.", libraryAudioRemovalWarning(rows, setOf("es")))
    }
}
