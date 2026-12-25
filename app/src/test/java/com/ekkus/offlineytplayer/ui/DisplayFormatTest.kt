package com.ekkus.offlineytplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayFormatTest {
    @Test
    fun formatsDecimalSizes() {
        assertEquals("0 B", DisplayFormat.bytes(0))
        assertEquals("0 B", DisplayFormat.bytes(-5))
        assertEquals("999 B", DisplayFormat.bytes(999))
        // Decimal units: 1.2 GiB is 1.3 GB.
        assertEquals("1.3 GB", DisplayFormat.bytes(1_288_490_188L))
        assertEquals("1.0 KB", DisplayFormat.bytes(1_000))
        assertEquals("1.5 KB", DisplayFormat.bytes(1_500))
        assertEquals("1.0 MB", DisplayFormat.bytes(999_960))
        assertEquals("1.0 MB", DisplayFormat.bytes(999_999))
        assertEquals("412 MB", DisplayFormat.bytes(412_000_000))
        assertEquals("1.0 GB", DisplayFormat.bytes(1_000_000_000))
        assertEquals("3.4 GB", DisplayFormat.bytes(3_400_000_000))
    }

    @Test
    fun setupBytesSpellsOutSmallValues() {
        assertEquals("999 bytes", DisplayFormat.setupBytes(999))
        assertEquals("1.0 KB", DisplayFormat.setupBytes(1_000))
        assertEquals("12.6 MB", DisplayFormat.setupBytes(12L * 1024L * 1024L))
    }

    @Test
    fun formatsDurations() {
        assertEquals("0:00", DisplayFormat.duration(-1_000))
        assertEquals("0:42", DisplayFormat.duration(42_000))
        assertEquals("42:10", DisplayFormat.duration(2_530_000))
        assertEquals("59:59", DisplayFormat.duration(3_599_999))
        assertEquals("1:00:00", DisplayFormat.duration(3_600_000))
        assertEquals("1:15:00", DisplayFormat.duration(4_500_000))
    }

    @Test
    fun speedCycleWrapsAround() {
        assertEquals(1f, DisplayFormat.nextSpeed(0.75f))
        assertEquals(1.25f, DisplayFormat.nextSpeed(1f))
        assertEquals(1.5f, DisplayFormat.nextSpeed(1.25f))
        assertEquals(2f, DisplayFormat.nextSpeed(1.5f))
        assertEquals(0.75f, DisplayFormat.nextSpeed(2f))
        assertEquals(0.75f, DisplayFormat.nextSpeed(3f))
    }
}
