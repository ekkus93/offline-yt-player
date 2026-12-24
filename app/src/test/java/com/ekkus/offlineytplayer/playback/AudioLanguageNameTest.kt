package com.ekkus.offlineytplayer.playback

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioLanguageNameTest {
    @Test
    fun theStoredNameWinsOverTheDeviceLanguage() {
        assertEquals("French (dubbed)", storedAudioLanguageName("fr", "French (dubbed)", Locale.GERMANY))
    }

    @Test
    fun withoutAStoredNameTheLanguageIsNamedInTheDeviceLanguage() {
        assertEquals("French", storedAudioLanguageName(" fr ", " ", Locale.US))
        assertEquals("Französisch", storedAudioLanguageName("fr", null, Locale.GERMANY))
        assertEquals("q1_x", storedAudioLanguageName("q1_x", null, Locale.US))
    }

    @Test
    fun nothingStatedLeavesTheWordingToTheCaller() {
        assertNull(storedAudioLanguageName(null, null, Locale.US))
        assertNull(storedAudioLanguageName("und", "", Locale.US))
        assertNull(storedAudioLanguageName("  ", null, Locale.US))
    }
}
