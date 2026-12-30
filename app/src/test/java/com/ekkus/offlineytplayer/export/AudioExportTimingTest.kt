package com.ekkus.offlineytplayer.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioExportTimingTest {
    @Test
    fun durationsFormatAsMinutesAndSeconds() {
        assertEquals("0:00", formatDuration(0))
        assertEquals("0:05", formatDuration(5_000))
        assertEquals("0:09", formatDuration(9_999))
        assertEquals("1:05", formatDuration(65_000))
        assertEquals("59:59", formatDuration(3_599_000))
    }

    @Test
    fun durationsPastAnHourCarryHours() {
        assertEquals("1:00:00", formatDuration(3_600_000))
        assertEquals("1:02:03", formatDuration(3_723_000))
    }

    @Test
    fun negativeDurationsReadAsZero() {
        assertEquals("0:00", formatDuration(-5_000))
    }

    @Test
    fun remainingTimeIsProjectedLinearly() {
        assertEquals(30_000L, estimateRemainingMs(30_000, 0.5f))
        assertEquals(10_000L, estimateRemainingMs(30_000, 0.75f))
        assertEquals(90_000L, estimateRemainingMs(30_000, 0.25f))
        assertEquals(0L, estimateRemainingMs(10_000, 1f))
    }

    @Test
    fun noProjectionBeforeTheFractionIsMeaningful() {
        assertNull(estimateRemainingMs(30_000, null))
        assertNull(estimateRemainingMs(30_000, 0f))
        assertNull(estimateRemainingMs(30_000, 0.01f))
    }
}
