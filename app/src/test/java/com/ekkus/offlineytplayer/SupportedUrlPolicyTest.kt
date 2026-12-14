package com.ekkus.offlineytplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SupportedUrlPolicyTest {
    @Test
    fun acceptsCoreSupportedYoutubeVideoFormsAsCanonicalUrls() {
        val canonical = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        assertEquals(
            canonical,
            SupportedUrlPolicy.normalizeSupportedUrl(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ&feature=share",
            ),
        )
        assertEquals(
            canonical,
            SupportedUrlPolicy.normalizeSupportedUrl("https://youtu.be/dQw4w9WgXcQ?t=43"),
        )
        assertEquals(
            canonical,
            SupportedUrlPolicy.normalizeSupportedUrl("http://m.youtube.com/watch?v=dQw4w9WgXcQ"),
        )
        assertEquals(
            canonical,
            SupportedUrlPolicy.normalizeSupportedUrl("https://music.youtube.com/watch?v=dQw4w9WgXcQ"),
        )
    }

    @Test
    fun recognizesReportedUserLinkWithAndWithoutTrackingParameters() {
        val canonical = "https://www.youtube.com/watch?v=AACwyjlk8ko"
        assertEquals(canonical, SupportedUrlPolicy.normalizeSupportedUrl("https://youtu.be/AACwyjlk8ko"))
        assertEquals(
            canonical,
            SupportedUrlPolicy.normalizeSupportedUrl("https://youtu.be/AACwyjlk8ko?is=8sN66gt7NLpTjRGc"),
        )
        assertEquals(
            canonical,
            SupportedUrlPolicy.normalizeSupportedUrl("https://youtu.be/AACwyjlk8ko?si=8sN66gt7NLpTjRGc"),
        )
    }

    @Test
    fun rejectsUnsupportedSchemesHostsAndYoutubePages() {
        val rejected = listOf(
            "file:///tmp/video.mp4",
            "ftp://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://example.com/watch?v=dQw4w9WgXcQ",
            "https://youtube.com.evil.example/watch?v=dQw4w9WgXcQ",
            "https://www.youtube.com./watch?v=dQw4w9WgXcQ",
            "https://www.youtube.com/playlist?list=PL123",
            "https://www.youtube.com/@example",
            "https://www.youtube.com/shorts/dQw4w9WgXcQ",
            "https://youtu.be/dQw4w9WgXcQ/extra",
            "https://www.youtube.com/watch?v=too-short",
            "https://user:pass@www.youtube.com/watch?v=dQw4w9WgXcQ",
        )
        rejected.forEach { input -> assertNull(input, SupportedUrlPolicy.normalizeSupportedUrl(input)) }
    }

    @Test
    fun acceptsDirectMediaLinksUnchangedForSupportedExtensions() {
        val accepted = listOf(
            "https://example.com/films/Night.mp4",
            "https://example.com/a/clip.M4V?token=abc#t=3",
            "http://192.168.1.20/media/talk.webm",
            "https://example.com/song.m4a",
            "https://example.com/podcast.MP3",
        )
        accepted.forEach { input -> assertEquals(input, SupportedUrlPolicy.normalizeSupportedUrl(input)) }
        assertEquals(
            "https://example.com/clip.mp4",
            SupportedUrlPolicy.normalizeSupportedUrl("  https://example.com/clip.mp4  "),
        )
    }

    @Test
    fun rejectsLinksThatAreNotSupportedMediaFiles() {
        val rejected = listOf(
            "https://example.com/video",
            "https://example.com/page.html",
            "https://example.com/movie.mkv",
            "https://example.com/folder.mp4/",
            "https://example.com/?file=clip.mp4",
            "ftp://example.com/clip.mp4",
            "https://user:pw@example.com/clip.mp4",
            // A YouTube host never takes the direct-link path.
            "https://www.youtube.com/clip.mp4",
        )
        rejected.forEach { input -> assertNull(input, SupportedUrlPolicy.normalizeSupportedUrl(input)) }
    }

    @Test
    fun directMediaExtensionsMatchTheCoreDirectLinkSource() {
        val core = java.io.File("../core/src/direct_link_source.rs").readText()
        val coreExtensions = Regex("extension: \"([a-z0-9]+)\"").findAll(core).map { it.groupValues[1] }.toSet()
        assertEquals(coreExtensions, SupportedUrlPolicy.DirectMediaExtensions)
    }

    @Test
    fun rejectsOversizedUrlsBeforeParsing() {
        val oversized = "https://www.youtube.com/watch?v=dQw4w9WgXcQ&pad=" + "x".repeat(4_096)
        assertNull(SupportedUrlPolicy.normalizeSupportedUrl(oversized))
    }

    @Test
    fun shareInputRequiresExactlyOneSupportedUrlAndReturnsCanonicalUrl() {
        val canonical = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        assertEquals(
            canonical,
            ShareInput.parse(
                "android.intent.action.SEND",
                "text/plain",
                "watch https://youtu.be/dQw4w9WgXcQ",
            ),
        )
        // A direct media link is a supported URL too (ADR 0007), passed through unchanged.
        assertEquals(
            "https://example.com/video.mp4",
            ShareInput.parse(
                "android.intent.action.SEND",
                "text/plain",
                "direct https://example.com/video.mp4",
            ),
        )
        assertNull(
            ShareInput.parse(
                "android.intent.action.SEND",
                "text/plain",
                "unsupported https://example.com/video.mkv",
            ),
        )
        assertNull(
            ShareInput.parse(
                "android.intent.action.SEND",
                "text/plain",
                "choose https://youtu.be/dQw4w9WgXcQ or https://youtu.be/abcdefghijk",
            ),
        )
    }

    @Test
    fun textExtractionDeduplicatesEquivalentCoreCanonicalForms() {
        assertEquals(
            listOf("https://www.youtube.com/watch?v=dQw4w9WgXcQ"),
            SupportedUrlPolicy.supportedUrlsFromText(
                "<https://youtu.be/dQw4w9WgXcQ>, https://www.youtube.com/watch?v=dQw4w9WgXcQ&feature=share",
            ),
        )
    }
}
