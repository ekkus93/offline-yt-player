package com.ekkus.offlineytplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryThumbnailSupportTest {
    private fun row(id: String, bytes: Long?) = LibraryRowModel(id, id, "", totalBytes = bytes)

    @Test
    fun headerShowsSizeOnlyWhenEveryRowHasBytes() {
        assertEquals("2 videos · 3.4 GB", libraryCountLabel(listOf(row("a", 1_400_000_000), row("b", 2_000_000_000))))
        assertEquals("1 video · 412 MB", libraryCountLabel(listOf(row("a", 412_000_000))))
        assertEquals("2 videos", libraryCountLabel(listOf(row("a", 5), row("b", null))))
        assertEquals("0 videos", libraryCountLabel(emptyList()))
    }
}
