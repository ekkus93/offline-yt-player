package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.LocalSubtitleTrack
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryThumbnailSupportTest {
    private fun row(id: String, bytes: Long? = null) = LibraryRowModel(id, id, "720p · detail", totalBytes = bytes)

    private fun playable(bytes: Long? = 1_200_000_000, languages: StoredAudioLanguages = StoredAudioLanguages()) =
        row("v", bytes).copy(
            videoPath = "/data/v.mp4",
            audioPath = "/data/v.m4a",
            durationMs = 42 * 60_000L,
            resumePositionMs = 7 * 60_000L + 12_000L,
            storedAudio = languages,
        )

    private val twoLanguages = StoredAudioLanguages(
        originalLanguage = "pt",
        originalDisplayName = "Portuguese",
        extraTracks = listOf(LocalExtraAudioTrack("en", "/data/en.m4a", "en", "English")),
    )

    @Test
    fun headerCountsVideosOrSearchMatches() {
        assertEquals("2 videos on this phone", libraryCountLabel(listOf(row("a"), row("b"))))
        assertEquals("1 video on this phone", libraryCountLabel(listOf(row("a"))))
        assertEquals("1 matching video", libraryCountLabel(listOf(row("a")), searching = true))
        assertEquals("2 matching videos", libraryCountLabel(listOf(row("a"), row("b")), searching = true))
    }

    @Test
    fun lengthsAreMinutesFromOneMinuteUp() {
        assertEquals("42 sec", libraryLength(42_000))
        assertEquals("18 min", libraryLength(18 * 60_000L + 4_000))
        assertEquals("63 min", libraryLength(62 * 60_000L + 40_000))
        assertEquals("Continue, 35 min left", libraryContinueLabel(playable()))
        assertEquals("Continue at 7:12", libraryContinueLabel(playable().copy(durationMs = null)))
    }

    @Test
    fun factsListLanguagesOnlyWhenTheyAreKnown() {
        assertEquals("Portuguese, English, 1.2 GB", libraryMetaLine(playable(languages = twoLanguages), featured = true))
        assertEquals("Portuguese, English, 42 min, 1.2 GB", libraryMetaLine(playable(languages = twoLanguages), featured = false))
        assertEquals("1.2 GB", libraryMetaLine(playable(), featured = true))
        assertEquals("42 min, 1.2 GB", libraryMetaLine(playable(), featured = false))
    }

    @Test
    fun anItemThatCannotPlayOrHasNoFactsKeepsItsDescription() {
        assertEquals("720p · detail", libraryMetaLine(row("a", 5), featured = false))
        assertEquals("720p · detail", libraryMetaLine(playable(bytes = null).copy(durationMs = null), featured = false))
    }

    @Test
    fun removeWarningNamesWhatIsDeleted() {
        assertEquals(
            "The video is deleted from this phone, freeing 1.2 GB. This cannot be undone.",
            libraryRemoveWarning(playable()),
        )
        val full = playable(languages = twoLanguages)
            .copy(subtitleTracks = listOf(LocalSubtitleTrack("/data/s.vtt", "en", "en", "text/vtt")))
        assertEquals(
            "The video, its 2 audio languages and its subtitles are deleted from this phone, freeing 1.2 GB. This cannot be undone.",
            libraryRemoveWarning(full),
        )
    }
}
