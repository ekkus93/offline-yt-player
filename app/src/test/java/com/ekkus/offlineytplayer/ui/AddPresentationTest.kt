package com.ekkus.offlineytplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AddPresentationTest {
    @Test
    fun durationsAreSpelledInMinutes() {
        assertEquals("42 min", AddPresentation.durationText("42:10"))
        assertEquals("42 sec", AddPresentation.durationText("0:42"))
        assertEquals("1 h 2 min", AddPresentation.durationText("1:02:03"))
        assertEquals(UnknownDurationLabel, AddPresentation.durationText(UnknownDurationLabel))
    }

    @Test
    fun theSizeLineNamesTheNetworkRule() {
        assertEquals("About 1.2 GB, on Wi-Fi only", AddPresentation.sizeLine("1.2 GB", wifiOnly = true))
        assertEquals("Size unavailable, on any network", AddPresentation.sizeLine("Size unavailable", wifiOnly = false))
    }

    @Test
    fun onlyTheLongPreferredQualityIsShortened() {
        assertEquals("Best", AddPresentation.qualityShortLabel("Best compatible"))
        assertEquals("Audio only", AddPresentation.qualityShortLabel("Audio only"))
    }

    @Test
    fun aLanguageRowShowsItsOwnNameOnlyWhenItDiffers() {
        assertEquals("Español", AddPresentation.nativeLanguageName("es", "Spanish"))
        assertNull(AddPresentation.nativeLanguageName("en", "English"))
        assertNull(AddPresentation.nativeLanguageName("", "Unknown"))
    }

    @Test
    fun theLanguageRowsAndFooterCountTheOriginal() {
        val choice = AudioLanguageChoice(
            tracks = listOf(
                SetupAudioTrack("pt", "pt", "Portuguese", isOriginal = true, estimatedBytes = 39_000_000L),
                SetupAudioTrack("es", "es", "Spanish", isOriginal = false, estimatedBytes = 39_000_000L),
                SetupAudioTrack("de", "de", "German", isOriginal = false, estimatedBytes = null),
            ),
            selectedTrackIds = listOf("es"),
            unavailableReason = null,
        )
        assertEquals("Original, always kept, 39.0 MB", AddPresentation.audioTrackDetail(choice.tracks[0]))
        assertEquals(
            "Original, always kept, size unavailable",
            AddPresentation.audioTrackDetail(choice.tracks[0].copy(estimatedBytes = null)),
        )
        assertEquals(
            "Original, always kept, inside the video",
            AddPresentation.audioTrackDetail(choice.tracks[0], insideVideo = true),
        )
        assertEquals("Español, 39.0 MB", AddPresentation.audioTrackDetail(choice.tracks[1]))
        assertEquals("Deutsch, Size unavailable", AddPresentation.audioTrackDetail(choice.tracks[2]))
        assertEquals("Portuguese, Spanish", AddPresentation.audioValue(choice))
        assertEquals("2 languages, 78.0 MB of audio", AddPresentation.audioFooter(choice))
        assertEquals(
            "2 languages, size unavailable",
            AddPresentation.audioFooter(choice.copy(selectedTrackIds = listOf("de"))),
        )
    }

    @Test
    fun theGlowIsTheAverageColorBrightened() {
        assertEquals(0xFFC26100.toInt(), AddPresentation.glowArgb(intArrayOf(0xFF200000.toInt(), 0xFF202000.toInt())))
        assertNull(AddPresentation.glowArgb(intArrayOf()))
        assertNull(AddPresentation.glowArgb(intArrayOf(0xFF000000.toInt())))
    }

    @Test
    fun aShortenedAudioRowNamesTheOriginalAndCountsTheRest() {
        assertEquals("Korean + 2 more", AddPresentation.audioShortValue(listOf("Korean", "Spanish", "French")))
        assertEquals("Korean + 1 more", AddPresentation.audioShortValue(listOf("Korean", "Spanish")))
        assertEquals("Korean", AddPresentation.audioShortValue(listOf("Korean")))
    }
}
