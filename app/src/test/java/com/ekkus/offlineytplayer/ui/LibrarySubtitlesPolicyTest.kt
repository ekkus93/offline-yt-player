package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreSourceSubtitleChoice
import com.ekkus.offlineytplayer.coregateway.CoreSubtitleInventoryTrack
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibrarySubtitlesPolicyTest {
    private fun saved(
        id: String,
        language: String = "en",
        state: CoreAudioFileState = CoreAudioFileState.Present,
        download: CoreDownloadState? = null,
        name: String? = null,
        auto: Boolean = false,
        error: String? = null,
    ) = CoreSubtitleInventoryTrack(
        id, language, name, auto, state, 40_000L, downloadState = download, downloadError = error,
    )

    private fun offered(id: String, language: String = "en", label: String? = null, auto: Boolean = false) =
        CoreSourceSubtitleChoice(id, language, label, "vtt", auto, 12_000L)

    private fun row(tracks: List<CoreSubtitleInventoryTrack>?) =
        LibraryRowModel(id = "item", title = "Title", detail = "720p", videoPath = "/v.mp4", subtitleInventory = tracks)

    private fun rows(row: LibraryRowModel, offers: List<CoreSourceSubtitleChoice> = emptyList()) =
        librarySubtitleRows(row, null, offers, Locale.US)

    private fun one(track: CoreSubtitleInventoryTrack) = rows(row(listOf(track))).single()

    @Test
    fun severalSavedTracksOfOneLanguageAreToldApart() {
        val rows = rows(
            row(listOf(saved("en.1"), saved("a.en", auto = true))),
            listOf(offered("en.1"), offered("en.2"), offered("fr.1", "fr"), offered("de.1", "de", "Deutsch", true)),
        )

        assertEquals(
            listOf("English", "English (auto)", "English (2)", "French", "Deutsch (auto)"),
            rows.map { it.name },
        )
        assertEquals(listOf("en.1", "a.en", "en.2", "fr.1", "de.1"), rows.map { it.trackId })
        assertEquals("40.0 KB", librarySubtitleDetail(rows.first()))
        assertEquals("12.0 KB", librarySubtitleDetail(rows.last()))
    }

    @Test
    fun aStoredFileThatCannotBeShownSaysWhyAndWhatCanBeDone() {
        val missing = one(saved("en.1", state = CoreAudioFileState.Missing))
        assertEquals("File is missing. Repair it or remove it.", librarySubtitleDetail(missing))
        assertEquals("Repair", subtitleRowFetchLabel(missing, null))
        assertEquals(true, subtitleRowRemovable(missing))
        assertEquals(
            "File is missing. The video no longer offers these subtitles, so they can only be removed.",
            librarySubtitleDetail(missing, offeredNow = false),
        )
        assertNull(subtitleRowFetchLabel(missing, false))

        val damaged = one(saved("en.1", state = CoreAudioFileState.Damaged))
        assertEquals("File is damaged. Repair it or remove it.", librarySubtitleDetail(damaged))

        val unsafe = one(saved("en.1", state = CoreAudioFileState.UnsafePath))
        assertNull(subtitleRowFetchLabel(unsafe, true))
        assertEquals(false, subtitleRowRemovable(unsafe))
    }

    @Test
    fun aDownloadUnderWayOrFailedIsNotACheckbox() {
        val running = one(saved("en.1", state = CoreAudioFileState.NotSaved, download = CoreDownloadState.DOWNLOADING))
        assertEquals(SubtitleRowStatus.Downloading, subtitleRowStatus(running))
        assertEquals("Downloading. See Downloads.", librarySubtitleDetail(running))

        val failed = one(
            saved("en.1", state = CoreAudioFileState.NotSaved, download = CoreDownloadState.FAILED, error = "Gone"),
        )
        assertEquals("Download failed: Gone", librarySubtitleDetail(failed))
        assertEquals("Retry", subtitleRowFetchLabel(failed, null))
    }

    @Test
    fun nothingIsOfferedWhileTheStoredTracksCannotBeRead() {
        assertEquals(emptyList<LibrarySubtitleRow>(), rows(row(null), listOf(offered("en.1"))))
        assertEquals(
            "Saved subtitles could not be checked. Try again later.",
            librarySubtitleNote(false, SubtitleOffer.Looking, emptyList()),
        )
    }

    @Test
    fun theNoteSaysWhatTheListDoesNot() {
        val stored = rows(row(listOf(saved("en.1"))))
        assertEquals(
            "This source offers no other subtitles.",
            librarySubtitleNote(true, SubtitleOffer.Found(listOf(offered("en.1"))), stored),
        )
        assertEquals(
            "No subtitles are saved with this video. This source offers none.",
            librarySubtitleNote(true, SubtitleOffer.Found(emptyList()), emptyList()),
        )
        assertEquals("Offline.", librarySubtitleNote(true, SubtitleOffer.Failed("Offline."), stored))
        val more = rows(row(listOf(saved("en.1"))), listOf(offered("fr.1", "fr")))
        assertNull(librarySubtitleNote(true, SubtitleOffer.Found(listOf(offered("fr.1", "fr"))), more))
    }

    @Test
    fun theTotalAndTheQuestionNameWhatWillHappen() {
        val rows = rows(row(listOf(saved("en.1"), saved("fr.1", "fr"))), listOf(offered("de.1", "de")))

        assertEquals("No subtitles chosen", librarySubtitleTotal(rows, emptySet()))
        assertEquals("2 subtitle tracks, 52.0 KB", librarySubtitleTotal(rows, setOf("en.1", "de.1")))
        assertEquals(
            "Remove English subtitles from this phone? The video stays.",
            librarySubtitleRemovalQuestion(rows.take(1)),
        )
        assertEquals(
            "Remove French subtitles from this phone? The video stays. German will be downloaded.",
            librarySubtitleRemovalQuestion(listOf(rows[1]), listOf(rows[2])),
        )
        assertEquals(
            "Remove English subtitles from this video? Its file is already missing.",
            librarySubtitleRemovalQuestion(listOf(one(saved("en.1", state = CoreAudioFileState.Missing)))),
        )
    }

    @Test
    fun videoDetailsNamesEveryStoredTrack() {
        val row = row(listOf(saved("en.1"), saved("fr.1", "fr", CoreAudioFileState.Missing)))

        assertEquals("English, French", librarySubtitleNames(row, Locale.US))
        assertEquals("None", librarySubtitleNames(row(emptyList()), Locale.US))
    }

    @Test
    fun aDownloadRowIsNamedForItsSubtitles() {
        val row = DownloadRowModel(
            id = "job", title = "Video", state = DownloadUiState.Active, percent = null, size = "",
            subtitleName = "English (auto)",
        )

        assertEquals("English (auto) subtitles", DownloadPresentationPolicy.languageName(row))
    }
}
