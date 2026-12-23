package com.ekkus.offlineytplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class DetectedAudioLabelsTest {
    private fun labels(vararg tracks: DetectedAudioInfo, locale: Locale = Locale.ENGLISH) =
        LocalPlaybackPolicy.detectedAudioLabels(tracks.toList(), locale)

    @Test
    fun noTracksGiveNoLabelsSoTheControlStaysDisabled() {
        assertTrue(labels().isEmpty())
    }

    @Test
    fun aReadableLanguageNameIsPreferredOverTheContainersOwnLabel() {
        assertEquals(
            listOf("English", "French"),
            labels(DetectedAudioInfo("en", "SoundHandler"), DetectedAudioInfo("fr", "Piste 2")),
        )
    }

    @Test
    fun languageNamesFollowTheDeviceLocale() {
        assertEquals(
            listOf("Englisch", "Französisch"),
            labels(DetectedAudioInfo("en"), DetectedAudioInfo("fr"), locale = Locale.GERMAN),
        )
    }

    @Test
    fun unknownOrUndeterminedLanguagesFallBackToTheLabelThenToTheTrackNumber() {
        assertEquals(
            listOf("Director commentary", "Track 2", "Track 3", "Track 4"),
            labels(
                DetectedAudioInfo("und", "Director commentary"),
                DetectedAudioInfo(null, null),
                DetectedAudioInfo("  ", "   "),
                // Not a language tag Java can name: the raw code is not shown as a name.
                DetectedAudioInfo("zzzz", null),
            ),
        )
    }

    @Test
    fun repeatedLabelsAreNumberedSoEveryTrackIsDistinguishable() {
        assertEquals(
            listOf("English 1", "French", "English 2", "English 3"),
            labels(
                DetectedAudioInfo("en"),
                DetectedAudioInfo("fr"),
                DetectedAudioInfo("en"),
                DetectedAudioInfo("en"),
            ),
        )
    }

    @Test
    fun providerSuppliedLabelsAreRedactedLikeEveryOtherTrackLabel() {
        val visible = labels(DetectedAudioInfo(null, "Authorization: Bearer PRIVATE-TOKEN"), DetectedAudioInfo("fr"))
        assertTrue(visible.toString(), visible.none { it.contains("PRIVATE-TOKEN") })
        assertEquals("French", visible[1])
    }
}
