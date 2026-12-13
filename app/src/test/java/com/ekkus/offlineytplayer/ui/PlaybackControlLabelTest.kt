package com.ekkus.offlineytplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackControlLabelTest {
    private val labels = listOf("English", "French")

    @Test
    fun subtitleLabelReflectsSelectionOffAndMissingTracks() {
        assertEquals("Subtitles", subtitleControlLabel(emptyList(), 0))
        assertEquals("Subtitles", subtitleControlLabel(emptyList(), -1))
        assertEquals("Subtitles: English", subtitleControlLabel(labels, 0))
        assertEquals("Subtitles: French", subtitleControlLabel(labels, 1))
        assertEquals("Subtitles: Off", subtitleControlLabel(labels, -1))
        assertEquals("Subtitles: Off", subtitleControlLabel(labels, 2))
    }

    @Test
    fun audioLabelReflectsSelectionAndFallsBackToPlainAudio() {
        assertEquals("Audio", audioControlLabel(emptyList(), 0))
        assertEquals("Audio: English", audioControlLabel(labels, 0))
        assertEquals("Audio: French", audioControlLabel(labels, 1))
        assertEquals("Audio", audioControlLabel(labels, -1))
        assertEquals("Audio", audioControlLabel(labels, 5))
    }
}
