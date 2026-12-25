package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.plausibleDownloadBytes
import java.util.Locale

/** The wording of the Add screen and its subpages, kept apart from layout so it can be tested. */
internal object AddPresentation {
    /** "42:10" as "42 min", "1:02:03" as "1 h 2 min", under a minute as "42 sec". */
    fun durationText(label: String): String {
        val parts = label.split(":").map { it.toIntOrNull() ?: return label }
        return when (parts.size) {
            2 -> if (parts[0] > 0) "${parts[0]} min" else "${parts[1]} sec"
            3 -> "${parts[0]} h ${parts[1]} min"
            else -> label
        }
    }

    /** For example "About 1.2 GB, on Wi-Fi only". */
    fun sizeLine(estimatedSizeLabel: String, wifiOnly: Boolean): String {
        val size = approximateSize(estimatedSizeLabel)
        return "$size, ${if (wifiOnly) "on Wi-Fi only" else "on any network"}"
    }

    fun approximateSize(estimatedSizeLabel: String): String =
        if (estimatedSizeLabel == "Size unavailable") estimatedSizeLabel else "About $estimatedSizeLabel"

    /** The short form of a quality for a narrow segment. */
    fun qualityShortLabel(displayLabel: String): String =
        if (displayLabel.equals("Best compatible", ignoreCase = true)) "Best" else displayLabel

    fun subtitleValue(setup: DownloadSetupState): String {
        val selected = setup.selectedSubtitleTrackId ?: return "None"
        return setup.subtitleTrackIdsByLabel.entries.firstOrNull { it.value == selected }
            ?.let { AddWorkflowPolicy.displayLabel(it.key) }
            ?: "On"
    }

    /** The names of the languages that would be downloaded, original first. */
    fun audioNames(choice: AudioLanguageChoice): List<String> =
        choice.tracks.filter(choice::isChecked).map(choice::name)

    fun audioValue(choice: AudioLanguageChoice): String = audioNames(choice).joinToString(", ")

    /**
     * What an Audio languages row shows when the whole list does not fit on its line: the first
     * name (the original's) and how many more, for example "Korean + 2 more".
     */
    fun audioShortValue(names: List<String>): String =
        if (names.size < 2) names.firstOrNull().orEmpty() else "${names.first()} + ${names.size - 1} more"

    /** A language's name in itself, or null when that adds nothing to [shownName]. */
    fun nativeLanguageName(code: String, shownName: String): String? {
        val locale = Locale.forLanguageTag(code)
        if (locale.language.isEmpty()) return null
        val name = locale.getDisplayName(locale)
            .replaceFirstChar { it.titlecase(locale) }
        return name.takeUnless {
            it.isBlank() || it.equals(code, ignoreCase = true) || it.equals(shownName, ignoreCase = true)
        }
    }

    /** The second line of a language row. [insideVideo]: the selected quality's video holds the audio. */
    fun audioTrackDetail(track: SetupAudioTrack, insideVideo: Boolean = false): String {
        val stated = plausibleDownloadBytes(track.estimatedBytes)?.let(DisplayFormat::setupBytes)
        if (track.isOriginal) {
            val original = if (insideVideo) "inside the video" else stated ?: "size unavailable"
            return "Original, always kept, $original"
        }
        val size = stated ?: "Size unavailable"
        return listOfNotNull(nativeLanguageName(track.language, track.displayName), size).joinToString(", ")
    }

    /** For example "2 languages, 78 MB of audio": the original and the chosen languages. */
    fun audioFooter(choice: AudioLanguageChoice): String {
        val count = if (choice.languageCount == 1) "1 language" else "${choice.languageCount} languages"
        val sizes = choice.tracks.filter(choice::isChecked).map { plausibleDownloadBytes(it.estimatedBytes) }
        val total = if (sizes.any { it == null }) null else sizes.sumOf { it ?: 0L }
        return if (total == null) "$count, size unavailable" else "$count, ${DisplayFormat.setupBytes(total)} of audio"
    }

    /** The line under the subtitle choices; null while none is chosen. */
    fun subtitleNote(setup: DownloadSetupState, trackId: String?): String? {
        if (trackId == null) return null
        val size = setup.subtitleBytes(trackId) ?: return "Subtitle size unavailable."
        return "Subtitles add about ${DisplayFormat.setupBytes(size)}."
    }

    fun subtitleConfirmLabel(label: String?): String =
        if (label == null) "Use no subtitles" else "Use ${AddWorkflowPolicy.displayLabel(label)} subtitles"

    /**
     * The glow color for a thumbnail: its average color, brightened so that a dark frame
     * still shows. [pixels] are ARGB values; null when there is nothing to average.
     */
    fun glowArgb(pixels: IntArray): Int? {
        if (pixels.isEmpty()) return null
        var red = 0L
        var green = 0L
        var blue = 0L
        pixels.forEach {
            red += (it shr 16) and 0xFF
            green += (it shr 8) and 0xFF
            blue += it and 0xFF
        }
        val strongest = maxOf(red, green, blue)
        if (strongest == 0L) return null
        val target = 194.0 * pixels.size
        fun channel(total: Long) = (total * target / strongest / pixels.size).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (channel(red) shl 16) or (channel(green) shl 8) or channel(blue)
    }
}
