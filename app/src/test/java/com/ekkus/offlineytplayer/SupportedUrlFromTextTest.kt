package com.ekkus.offlineytplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Shared text (a Share sheet message) may carry zero, one or several links; only exactly one is usable. */
class SupportedUrlFromTextTest {
    private val canonical = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"

    @Test
    fun aShareMessageWithOneLinkYieldsThatLink() {
        assertEquals(canonical, SupportedUrlPolicy.singleSupportedUrlFromText("Watch this https://youtu.be/dQw4w9WgXcQ now"))
    }

    @Test
    fun surroundingPunctuationAndBracketsAreTrimmedFromTheLink() {
        assertEquals(canonical, SupportedUrlPolicy.singleSupportedUrlFromText("(https://youtu.be/dQw4w9WgXcQ)."))
        assertEquals(canonical, SupportedUrlPolicy.singleSupportedUrlFromText("<https://www.youtube.com/watch?v=dQw4w9WgXcQ>,"))
    }

    @Test
    fun theSameVideoInDifferentFormsCountsOnce() {
        val text = "https://youtu.be/dQw4w9WgXcQ and https://m.youtube.com/watch?v=dQw4w9WgXcQ"
        assertEquals(listOf(canonical), SupportedUrlPolicy.supportedUrlsFromText(text))
        assertEquals(canonical, SupportedUrlPolicy.singleSupportedUrlFromText(text))
    }

    @Test
    fun twoDifferentLinksAreAmbiguousSoNoneIsChosen() {
        val text = "https://youtu.be/dQw4w9WgXcQ https://example.com/clip.mp4"
        assertEquals(2, SupportedUrlPolicy.supportedUrlsFromText(text).size)
        assertNull(SupportedUrlPolicy.singleSupportedUrlFromText(text))
    }

    @Test
    fun textWithNoSupportedLinkYieldsNothing() {
        assertNull(SupportedUrlPolicy.singleSupportedUrlFromText(""))
        assertNull(SupportedUrlPolicy.singleSupportedUrlFromText("   \n\t "))
        assertNull(SupportedUrlPolicy.singleSupportedUrlFromText("no links here"))
        assertNull(SupportedUrlPolicy.singleSupportedUrlFromText("https://example.com/page.html"))
        assertNull(SupportedUrlPolicy.singleSupportedUrlFromText("https://user:pw@example.com/clip.mp4"))
        assertNull(SupportedUrlPolicy.singleSupportedUrlFromText("https://www.youtube.com/playlist?list=PL123"))
    }

    @Test
    fun aDirectMediaLinkInSharedTextIsKeptUnchanged() {
        assertEquals(
            "https://example.com/media/clip.MP4?token=1",
            SupportedUrlPolicy.singleSupportedUrlFromText("Here: https://example.com/media/clip.MP4?token=1"),
        )
    }
}
