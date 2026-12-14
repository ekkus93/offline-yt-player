package com.ekkus.offlineytplayer

import java.net.URI

/**
 * Android-side entry point for the same production source-recognition contract
 * enforced by the Rust core's source registry: YouTube video URLs and direct
 * media links (ADR 0007).
 *
 * YouTube URLs are canonicalized exactly as the core recognizer does:
 * `https://www.youtube.com/watch?v=<11-character-id>`. A direct link (an
 * http(s) URL whose path ends in a supported media extension, matching the
 * core's DirectLinkSource) is passed through unchanged. Share/Add inputs may
 * only enter the production analysis pipeline after this fail-closed check, so
 * unsupported schemes, hosts, oversized inputs, credentials, and non-video
 * pages are rejected before they can be presented as resolvable media.
 */
internal object SupportedUrlPolicy {
    const val MaxUrlLength = 4_096

    /** Shown when typed or shared text is not a supported link. */
    const val UnsupportedUrlMessage = "Enter a YouTube or media file link"

    /** Must match `SUPPORTED_TYPES` in the core's `direct_link_source.rs`. */
    val DirectMediaExtensions = setOf("mp4", "m4v", "webm", "m4a", "mp3")

    private const val CanonicalYouTubePrefix = "https://www.youtube.com/watch?v="

    private val YouTubeWatchHosts = setOf(
        "youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "music.youtube.com",
    )

    fun normalizeSupportedUrl(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty() || trimmed.length > MaxUrlLength) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.userInfo != null) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "youtu.be" && host !in YouTubeWatchHosts) {
            return if (isDirectMediaPath(uri.rawPath)) trimmed else null
        }
        val videoId = when (host) {
            "youtu.be" -> shortVideoId(uri)
            else -> watchVideoId(uri)
        } ?: return null
        return if (isValidVideoId(videoId)) "$CanonicalYouTubePrefix$videoId" else null
    }

    /** The last path segment ends in a supported media extension (query/fragment ignored). */
    private fun isDirectMediaPath(rawPath: String?): Boolean {
        val last = rawPath?.substringAfterLast('/')?.lowercase() ?: return false
        val extension = last.substringAfterLast('.', missingDelimiterValue = "")
        return last.contains('.') && extension in DirectMediaExtensions
    }

    fun supportedUrlsFromText(text: String): List<String> =
        text.trim()
            .split(Regex("\\s+"))
            .mapNotNull { token -> normalizeSupportedUrl(token.trimSharePunctuation()) }
            .distinct()

    fun singleSupportedUrlFromText(text: String): String? = supportedUrlsFromText(text).singleOrNull()

    private fun shortVideoId(uri: URI): String? {
        val segments = uri.path
            ?.split('/')
            ?.filter { it.isNotEmpty() }
            ?: return null
        return segments.singleOrNull()
    }

    private fun watchVideoId(uri: URI): String? {
        if (uri.path != "/watch") return null
        return uri.query
            ?.split('&')
            ?.firstNotNullOfOrNull { pair ->
                val key = pair.substringBefore('=', missingDelimiterValue = pair)
                val value = pair.substringAfter('=', missingDelimiterValue = "")
                if (key == "v" && value.isNotBlank()) value else null
            }
    }

    private fun isValidVideoId(id: String): Boolean =
        id.length == 11 && id.all { char -> char.isLetterOrDigit() || char == '-' || char == '_' }

    private fun String.trimSharePunctuation(): String =
        trim { char -> char in setOf('<', '>', '"', '\'', '(', ')', '[', ']', '{', '}', ',', '.') }
}
