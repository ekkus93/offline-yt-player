package com.ekkus.offlineytplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryThumbnailSupportTest {
    private fun row(id: String, bytes: Long?) = LibraryRowModel(id, id, "", totalBytes = bytes)

    @Test
    fun formatsDecimalSizes() {
        assertEquals("0 B", formatLibraryBytes(0))
        assertEquals("999 B", formatLibraryBytes(999))
        assertEquals("1.5 KB", formatLibraryBytes(1_500))
        assertEquals("412 MB", formatLibraryBytes(412_000_000))
        assertEquals("3.4 GB", formatLibraryBytes(3_400_000_000))
        assertEquals("1.0 MB", formatLibraryBytes(999_960))
    }

    @Test
    fun headerShowsSizeOnlyWhenEveryRowHasBytes() {
        assertEquals("2 videos · 3.4 GB", libraryCountLabel(listOf(row("a", 1_400_000_000), row("b", 2_000_000_000))))
        assertEquals("1 video · 412 MB", libraryCountLabel(listOf(row("a", 412_000_000))))
        assertEquals("2 videos", libraryCountLabel(listOf(row("a", 5), row("b", null))))
        assertEquals("0 videos", libraryCountLabel(emptyList()))
    }
}
