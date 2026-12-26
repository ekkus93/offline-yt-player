package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSeekPolicyTest {
    @Test
    fun formatsClockWithAndWithoutHours() {
        assertEquals("0:00", PlayerSeekPolicy.formatClock(-5L))
        assertEquals("0:09", PlayerSeekPolicy.formatClock(9_999L))
        assertEquals("7:12", PlayerSeekPolicy.formatClock(432_000L))
        assertEquals("59:59", PlayerSeekPolicy.formatClock(3_599_000L))
        assertEquals("1:00:00", PlayerSeekPolicy.formatClock(3_600_000L))
        assertEquals("2:03:04", PlayerSeekPolicy.formatClock(7_384_000L))
    }

    @Test
    fun remainingTimeIsNegativeAndClamped() {
        assertEquals("-35:00", PlayerSeekPolicy.remainingLabel(432_000L, 2_532_000L))
        assertEquals("-0:00", PlayerSeekPolicy.remainingLabel(9_000_000L, 2_532_000L))
        assertEquals("-10:00", PlayerSeekPolicy.remainingLabel(-1L, 600_000L))
        assertEquals("-:--", PlayerSeekPolicy.remainingLabel(1_000L, null))
        assertEquals("-:--", PlayerSeekPolicy.remainingLabel(1_000L, 0L))
    }

    @Test
    fun sliderMappingRoundTripsAndClamps() {
        assertTrue(PlayerSeekPolicy.isSeekable(60_000L))
        assertFalse(PlayerSeekPolicy.isSeekable(null))
        assertFalse(PlayerSeekPolicy.isSeekable(0L))
        assertEquals(30_000f, PlayerSeekPolicy.sliderValue(30_000L, 60_000L))
        assertEquals(60_000f, PlayerSeekPolicy.sliderValue(90_000L, 60_000L))
        assertEquals(0f, PlayerSeekPolicy.sliderValue(-3L, 60_000L))
        assertEquals(0f, PlayerSeekPolicy.sliderValue(5_000L, null))
        assertEquals(1f, PlayerSeekPolicy.sliderRangeEnd(null))
        assertEquals(60_000f, PlayerSeekPolicy.sliderRangeEnd(60_000L))
        assertEquals(12_345L, PlayerSeekPolicy.seekTargetMs(12_345.6f, 60_000L))
        assertEquals(60_000L, PlayerSeekPolicy.seekTargetMs(99_999f, 60_000L))
        assertEquals(0L, PlayerSeekPolicy.seekTargetMs(-4f, 60_000L))
        assertEquals(0L, PlayerSeekPolicy.seekTargetMs(5f, null))
    }

    @Test
    fun theShownPositionNeverPassesTheLength() {
        assertEquals(20_000L, PlayerSeekPolicy.shownPositionMs(24_100, 20_000))
        assertEquals(12_000L, PlayerSeekPolicy.shownPositionMs(12_000, 20_000))
        assertEquals(24_100L, PlayerSeekPolicy.shownPositionMs(24_100, null))
        assertEquals(0L, PlayerSeekPolicy.shownPositionMs(-5, 20_000))
    }

    @Test
    fun spokenProgressIsReadable() {
        assertEquals(
            "7 minutes 12 seconds of 42 minutes 10 seconds",
            PlayerSeekPolicy.spokenProgress(432_000L, 2_530_000L),
        )
        assertEquals("1 hour 0 minutes 1 second of 2 hours 0 minutes 0 seconds", PlayerSeekPolicy.spokenProgress(3_601_000L, 7_200_000L))
        assertEquals("0 seconds", PlayerSeekPolicy.spokenProgress(0L, null))
    }

    @Test
    fun speedLabelKeepsExistingFormat() {
        assertEquals("1.0×", PlayerSeekPolicy.speedLabel(1.0f))
        assertEquals("1.25×", PlayerSeekPolicy.speedLabel(1.25f))
    }

    @Test
    fun bytesOnDeviceCountTheVideoAndEveryStoredLanguageOnce() {
        val lengths = mapOf("/v" to 1_000L, "/ko" to 40L, "/en" to 48L, "/fr" to 30L)
        val asset = LocalPlaybackAsset(
            videoPath = "/v",
            audioPath = "/ko",
            title = "Harbor Sunrise",
            storedAudio = StoredAudioLanguages(
                extraTracks = listOf(
                    LocalExtraAudioTrack("en.4", "/en", "en"),
                    LocalExtraAudioTrack("fr.4", "/fr", "fr"),
                ),
            ),
        )

        assertEquals(1_118L, PlayerSeekPolicy.mediaBytesOnDevice(asset) { lengths.getValue(it) })
        assertEquals(
            1_078L,
            PlayerSeekPolicy.mediaBytesOnDevice(asset.copy(audioPath = "/en")) { lengths.getValue(it) },
        )
        assertEquals(1_000L, PlayerSeekPolicy.mediaBytesOnDevice(LocalPlaybackAsset("/v", title = "t")) { lengths.getValue(it) })
    }
}
