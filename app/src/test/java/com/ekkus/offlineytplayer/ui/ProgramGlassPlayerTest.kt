package com.ekkus.offlineytplayer.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgramGlassPlayerTest {
    @Test
    fun detailLineListsQualityThenSize() {
        assertEquals("1080p, ${DisplayFormat.bytes(1_200_000_000L)}", playerDetailLine("1080p", 1_200_000_000L))
        assertEquals("720p", playerDetailLine("720p", 0L))
        assertEquals(DisplayFormat.bytes(5_000L), playerDetailLine(null, 5_000L))
        assertNull(playerDetailLine(" ", 0L))
    }

    @Test
    fun lengthLabelShowsTheDurationOrAPlaceholder() {
        assertEquals("42:10", playerLengthLabel(2_530_000L))
        assertEquals("-:--", playerLengthLabel(null))
        assertEquals("-:--", playerLengthLabel(0L))
    }

    @Test
    fun glowColorFavorsVividPixels() {
        val grey = 0xFF808080.toInt()
        val red = 0xFFFF0000.toInt()
        val color = requireNotNull(glowColorOf(intArrayOf(grey, grey, grey, red)))
        assertTrue("$color", color.red > 0.85f && color.green < 0.2f)
        assertNull(glowColorOf(IntArray(0)))
    }

    @Test
    fun glowStaysReadableUnderEachTheme() {
        assertTrue(readableGlow(Color.White, darkTheme = true).luminance() <= 0.2f)
        assertTrue(readableGlow(Color.Black, darkTheme = false).luminance() >= 0.2f)
        val rose = Color(0xFF96405C)
        assertEquals(rose, readableGlow(rose, darkTheme = true))
    }
}
