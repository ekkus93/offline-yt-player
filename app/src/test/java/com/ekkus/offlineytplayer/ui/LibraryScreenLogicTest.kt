package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetailAsset
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetails
import com.ekkus.offlineytplayer.coregateway.CoreSourceAudioTrack
import com.ekkus.offlineytplayer.playback.AudioTrackKey
import com.ekkus.offlineytplayer.playback.AudioTrackNames
import com.ekkus.offlineytplayer.playback.InMemoryAudioNameMemory
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import com.ekkus.offlineytplayer.resilience.RecoveryUiAction
import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreAudioInventoryTrack
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LibraryScreenLogicTest {
    // The naming memory is process-wide; each test starts without one.
    @Before
    fun forgetNames() {
        AudioTrackNames.memory = InMemoryAudioNameMemory()
    }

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
    fun aStoredLanguageIsListedInEveryStateAndNeverOfferedAsNew() {
        fun track(id: String, state: CoreAudioFileState, download: CoreDownloadState? = null, error: String? = null) =
            CoreAudioInventoryTrack(id, "fr", "French $id", state, 1_000, "job-$id".takeIf { download != null }, download, error)
        val row = LibraryRowModel(
            id = "one",
            title = "Video",
            detail = "",
            audioInventory = listOf(
                track("missing", CoreAudioFileState.Missing),
                track("damaged", CoreAudioFileState.Damaged),
                track("locked", CoreAudioFileState.Inaccessible),
                track("linked", CoreAudioFileState.UnsafePath),
                track("queued", CoreAudioFileState.Missing, CoreDownloadState.QUEUED),
                track("failed", CoreAudioFileState.NotSaved, CoreDownloadState.FAILED, "No space left on device"),
                track("present", CoreAudioFileState.Present),
            ),
        )
        val offered = row.audioInventory!!.map { CoreSourceAudioTrack(it.trackId, "fr", it.displayName!!, false, null) }

        val rows = libraryAudioRows(row, null, offered).drop(1)

        assertEquals(
            listOf(
                AudioRowStatus.Missing, AudioRowStatus.Damaged, AudioRowStatus.Inaccessible, AudioRowStatus.Unsafe,
                AudioRowStatus.Downloading, AudioRowStatus.Failed, AudioRowStatus.Saved,
            ),
            rows.map(::audioRowStatus),
        )
        assertEquals(listOf("Repair", "Repair", null, null, null, "Retry", null), rows.map { audioRowFetchLabel(it, true) })
        assertEquals(listOf(true, true, false, false, false, false, false), rows.map(::audioRowRemovable))
        assertEquals(List(7) { null }, rows.map { audioRowFetchLabel(it, false) })
        assertEquals("File is missing. Repair it or remove it.", libraryAudioDetail(rows[0]))
        assertEquals(
            "File is damaged. The video no longer offers this language, so it can only be removed.",
            libraryAudioDetail(rows[1], offeredNow = false),
        )
        assertEquals("Waiting to download. See Downloads.", libraryAudioDetail(rows[4]))
        assertEquals("Download failed: not enough storage space. Free some space, then try again.", libraryAudioDetail(rows[5]))
        assertEquals(
            "Remove French missing from this video? Its file is already missing.",
            libraryAudioRemovalQuestion(listOf(rows[0])),
        )
        assertEquals("Remove French present from this phone? Frees 1.0 KB.", libraryAudioRemovalQuestion(listOf(rows[6])))
    }

    @Test
    fun nothingIsOfferedWhileTheStoredLanguagesCannotBeRead() {
        val row = LibraryRowModel(id = "one", title = "Video", detail = "", audioInventory = null)

        val rows = libraryAudioRows(row, null, listOf(CoreSourceAudioTrack("fr.1", "fr", "French", false, null)))

        assertEquals(listOf(AudioTrackKey.Original), rows.map { it.key })
    }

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
        assertEquals("3 languages, 117 MB of audio", libraryAudioTotal(rows, keys("en", "es")))
        assertEquals("1 language, 39.0 MB of audio", libraryAudioTotal(rows, keys()))
        assertNull(libraryAudioRemovalWarning(rows, keys("en", "es")))
        assertEquals("English is deleted from this phone.", libraryAudioRemovalWarning(rows, keys("es")))
    }

    private fun keys(vararg ids: String): Set<AudioTrackKey> = ids.mapTo(mutableSetOf()) { AudioTrackKey.Extra(it) }

    private fun withExtras(vararg extras: LocalExtraAudioTrack) = row("i").copy(
        storedAudio = StoredAudioLanguages(originalDisplayName = "Portuguese", extraTracks = extras.toList()),
    )

    private fun stored(trackId: String, name: String) = LocalExtraAudioTrack(trackId, "/data/$trackId.m4a", "es", name)

    private fun sized(assetId: String, bytes: Long) = CoreLibraryDetailAsset(assetId, "audio", "$bytes", bytes, null, false)

    @Test
    fun extrasWithTheIdsOfTheOriginalRowAndTheNoteHaveTheirOwnRows() {
        val row = withExtras(stored("original", "French"), stored("library-audio-note", "German"))
        val assets = listOf(sized("audio", 1_000), sized("audio:es:original", 2_000), sized("audio:es:library-audio-note", 3_000))
        val rows = libraryAudioRows(row, details(assets = assets), emptyList())

        assertEquals(
            listOf(AudioTrackKey.Original, AudioTrackKey.Extra("original"), AudioTrackKey.Extra("library-audio-note")),
            rows.map { it.key },
        )
        assertEquals(listOf("Portuguese", "French", "German"), rows.map { it.name })
        assertEquals(listOf(true, false, false), rows.map { it.original })
        assertEquals(listOf(1_000L, 2_000L, 3_000L), rows.map { it.bytes })
        // Unchecking the extra called "original" deletes it, and never the original.
        assertEquals("French is deleted from this phone.", libraryAudioRemovalWarning(rows, keys("library-audio-note")))
        assertEquals("French, German are deleted from this phone.", libraryAudioRemovalWarning(rows, keys()))
        assertEquals("2 languages, 4.0 KB of audio", libraryAudioTotal(rows, keys("library-audio-note")))
    }

    @Test
    fun tracksWithOneNameKeepTheirLabelsWhateverIsListedAndInWhatOrder() {
        val twins = listOf(
            CoreSourceAudioTrack("es.3", "es", "Spanish", false, null),
            CoreSourceAudioTrack("es.5", "es", "Spanish", false, null),
        )
        fun labels(rows: List<LibraryAudioRow>) = rows.drop(1).associate { it.key.trackId to it.name }
        val expected = mapOf("es.3" to "Spanish (track es.3)", "es.5" to "Spanish (track es.5)")

        assertEquals(expected, labels(libraryAudioRows(withExtras(), null, twins)))
        assertEquals(expected, labels(libraryAudioRows(withExtras(), null, twins.reversed())))
        // Sizes that change between analyses do not matter.
        assertEquals(expected, labels(libraryAudioRows(withExtras(), null, twins.map { it.copy(estimatedBytes = 5) })))
        // One stored, the other only offered.
        assertEquals(expected, labels(libraryAudioRows(withExtras(stored("es.5", "Spanish")), null, twins.reversed())))
        // Only one of them on the phone and the source out of reach.
        assertEquals(
            mapOf("es.5" to "Spanish (track es.5)"),
            labels(libraryAudioRows(withExtras(stored("es.5", "Spanish")), null, emptyList())),
        )
        val both = libraryAudioRows(withExtras(stored("es.5", "Spanish"), stored("es.3", "Spanish")), null, emptyList())
        assertEquals(expected, labels(both))
        assertEquals("Spanish (track es.3) is deleted from this phone.", libraryAudioRemovalWarning(both, keys("es.5")))
    }

    @Test
    fun theOriginalRowStatesItsLockAndItsSizeOrThatItIsUnknown() {
        val known = libraryAudioRows(withExtras(), details(assets = listOf(sized("audio", 39_000_000))), emptyList()).first()
        val unknown = libraryAudioRows(withExtras(), null, emptyList()).first()

        assertEquals("Original, always kept, 39.0 MB", libraryAudioDetail(known))
        assertEquals("Original, always kept, size unknown", libraryAudioDetail(unknown))
        assertEquals("1 language, 39.0 MB of audio", libraryAudioTotal(listOf(known), keys()))
        assertEquals("1 language, size unknown", libraryAudioTotal(listOf(unknown), keys()))
    }

    /** Offered sizes beside the source's default (webm) original and beside each container. */
    private val twoContainers = listOf(
        CoreSourceAudioTrack("fr", "fr", "French", false, 110_000_000, mapOf("m4a" to 90_000_000L, "webm" to 110_000_000L)),
        CoreSourceAudioTrack("de", "de", "German", false, 70_000_000, mapOf("m4a" to 70_000_000L, "webm" to 70_000_000L)),
        CoreSourceAudioTrack("es", "es", "Spanish", false, 60_000_000, mapOf("m4a" to null, "webm" to 60_000_000L)),
    )

    private fun originalFile(name: String) =
        details(assets = listOf(CoreLibraryDetailAsset("audio", "audio", name, 39_000_000, null, false)))

    @Test
    fun anOfferedLanguageStatesTheSizeBesideTheStoredOriginalsContainer() {
        fun offeredRows(details: CoreLibraryDetails?) =
            libraryAudioRows(withExtras(), details, twoContainers).drop(1).associateBy { it.name }

        val m4a = offeredRows(originalFile("items/i/audio.m4a"))
        assertEquals(90_000_000L, m4a.getValue("French").bytes)
        assertEquals(70_000_000L, m4a.getValue("German").bytes)
        assertNull(m4a.getValue("Spanish").bytes)
        assertEquals("Size unknown", libraryAudioDetail(m4a.getValue("Spanish")))

        val webm = offeredRows(originalFile("items/i/audio.webm"))
        assertEquals(110_000_000L, webm.getValue("French").bytes)
        assertEquals(60_000_000L, webm.getValue("Spanish").bytes)

        // Until the stored file is known, only a size no container changes is stated.
        val unread = offeredRows(null)
        assertNull(unread.getValue("French").bytes)
        assertEquals(70_000_000L, unread.getValue("German").bytes)
    }

    @Test
    fun theLibraryFooterAddsTheSizesTheRowsShowAndSaysWhenOneIsUnknown() {
        val rows = libraryAudioRows(withExtras(), originalFile("items/i/audio.m4a"), twoContainers)

        assertEquals("3 languages, 199 MB of audio", libraryAudioTotal(rows, keys("fr", "de")))
        assertEquals("3 languages, size unknown", libraryAudioTotal(rows, keys("fr", "es")))
        val huge = rows.map { it.copy(bytes = Long.MAX_VALUE) }
        assertEquals("2 languages, size unknown", libraryAudioTotal(huge, keys("fr")))
    }
}
