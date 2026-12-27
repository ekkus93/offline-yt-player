package com.ekkus.offlineytplayer.playback

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

class AudioTrackNamesTest {
    // The naming memory is process-wide; each test starts without one.
    @Before
    fun forgetNames() {
        AudioTrackNames.memory = InMemoryAudioNameMemory()
    }

    private val original = NamedAudioTrack(null, "es", "Spanish")

    private fun names(vararg tracks: NamedAudioTrack) = AudioTrackNames.names("video", tracks.toList(), Locale.ENGLISH)

    @Test
    fun uniqueNamesAreLeftAlone() {
        assertEquals(listOf("Spanish", "French"), names(original, NamedAudioTrack("fr.1", "fr", null)))
    }

    @Test
    fun aDubSharingTheOriginalsNameMarksBothAndTheyStayMarked() {
        val dub = NamedAudioTrack("es.5", "es", null)

        assertEquals(listOf("Spanish (original)", "Spanish (track es.5)"), names(original, dub))
        assertEquals(listOf("Spanish (original)"), names(original))
        assertEquals(listOf("Spanish (track es.5)"), names(dub))
    }

    @Test
    fun unnamedTracksAreCalledByTheirOwnIdWhereverTheyAreListed() {
        val unnamed = NamedAudioTrack("x.1", "und", "")

        assertEquals(listOf("Original", "Track x.1"), names(NamedAudioTrack(null, null, null), unnamed))
        assertEquals(listOf("Track x.1"), names(unnamed))
    }

    @Test
    fun anIdThatIsNotShortPlainTextNeverReachesTheScreen() {
        val id = "https://example.invalid/audio?token=PRIVATE"
        val labels = names(NamedAudioTrack(id, "es", "Spanish"), NamedAudioTrack("es.5", "es", "Spanish"))

        assertFalse(labels[0], "PRIVATE" in labels[0] || "http" in labels[0])
        assertEquals(labels, names(NamedAudioTrack(id, "es", "Spanish"), NamedAudioTrack("es.5", "es", "Spanish")))
    }
}
