package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.CoreSourceQualityChoice
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.settings.DefaultQualitySetting

internal data class ClipboardPasteDecision(
    val acceptedText: String?,
    val statusMessage: String,
)

internal data class ExecutableQualitySelection(val choiceId: String?, val readyForDownload: Boolean)

internal enum class DownloadSchedulerAvailability { Ready, Starting, Unavailable }

/** What the Add screen says when the core refuses a link that already has a download. */
internal data class ExistingDownloadNotice(val message: String, val isError: Boolean)

internal object AddWorkflowPolicy {
    const val SchedulerStartingMessage: String = "Getting ready… Your download starts in a moment."
    const val SchedulerUnavailableMessage: String = "Download scheduler is unavailable."
    const val AlreadyInLibraryMessage: String = "This video is already in your library."
    const val AlreadyInDownloadsMessage: String = "This video is already in Downloads."
    const val FailedEarlierMessage: String = "This download failed earlier. Retry it in Downloads."
    const val NeedsNewChoiceMessage: String = "Remove this download in Downloads, then add the video again."

    /**
     * The core's exact refusal messages (`ENQUEUE_*` in core/src/ffi_download_control.rs).
     * They used to surface as "Download was not queued." with no way forward.
     */
    fun existingDownloadNotice(coreMessage: String): ExistingDownloadNotice? = when (coreMessage) {
        "download is already in the library" -> ExistingDownloadNotice(AlreadyInLibraryMessage, isError = false)
        "download is already in downloads" -> ExistingDownloadNotice(AlreadyInDownloadsMessage, isError = false)
        "download failed earlier; retry it in downloads" -> ExistingDownloadNotice(FailedEarlierMessage, isError = true)
        "download needs a new choice; remove it in downloads first" ->
            ExistingDownloadNotice(NeedsNewChoiceMessage, isError = true)
        else -> null
    }

    /**
     * The scheduler is published only after startup reconciliation, seconds after the
     * resolver. A tap in between used to report it as unavailable (A54, 2026-12-14).
     */
    fun schedulerAvailability(gatewayReady: Boolean, starting: Boolean): DownloadSchedulerAvailability = when {
        gatewayReady -> DownloadSchedulerAvailability.Ready
        starting -> DownloadSchedulerAvailability.Starting
        else -> DownloadSchedulerAvailability.Unavailable
    }

    /**
     * Input/action readiness must never depend on resolver startup success.
     * A failed resolver must leave Analyze clickable so it can report the failure.
     */
    fun canAnalyze(url: String, analyzing: Boolean, scheduling: Boolean): Boolean =
        url.isNotBlank() && !analyzing && !scheduling

    /** Keep Download Setup readiness synchronized with the selected executable format. */
    fun selectedQuality(choiceIdsByLabel: Map<String, String?>, label: String): ExecutableQualitySelection {
        val choiceId = choiceIdsByLabel[label]
        return ExecutableQualitySelection(choiceId, !choiceId.isNullOrBlank())
    }

    const val MaxClipboardChars: Int = 4096
    const val MissingClipboardMessage: String = "Clipboard does not contain a video URL."
    const val PastedClipboardMessage: String = "Pasted clipboard text. Choose Analyze to validate it."

    fun boundedClipboardText(rawText: CharSequence?): ClipboardPasteDecision {
        val source = rawText ?: return ClipboardPasteDecision(null, MissingClipboardMessage)
        // Clipboard text is untrusted and may be arbitrarily large. Bound reads and
        // allocations before materializing it; never call toString on the full source.
        val limit = source.length.coerceAtMost(MaxClipboardChars)
        val bounded = buildString(limit) {
            for (index in 0 until limit) append(source[index])
        }
        if (bounded.isBlank()) return ClipboardPasteDecision(null, MissingClipboardMessage)
        return ClipboardPasteDecision(bounded, PastedClipboardMessage)
    }

    /** Preserve all executable choices, even when provider labels collide. */
    fun selectionKeys(labels: List<String>): List<String> {
        val reserved = labels.filter { it.isNotBlank() }.toSet()
        val used = mutableSetOf<String>()
        // Never rescan suffixes from 2 for every repeated provider label:
        // thousands of duplicate options must not become quadratic work.
        val nextSuffix = mutableMapOf<String, Int>()
        return labels.map { raw ->
            val base = raw.takeIf { it.isNotBlank() } ?: "Unnamed option"
            if (used.add(base)) base else {
                var suffix = nextSuffix[base] ?: 2
                var candidate: String
                do {
                    candidate = "$base ($suffix)"
                    suffix++
                } while (candidate in reserved || candidate in used)
                nextSuffix[base] = suffix
                used.add(candidate)
                candidate
            }
        }
    }

    fun qualityLabels(resolvedLabels: List<String>, fallbackLabel: String): List<String> =
        if (resolvedLabels.isEmpty()) listOf(fallbackLabel).filter { it.isNotBlank() }
        else selectionKeys(resolvedLabels)

    /**
     * The quality Add preselects: "Audio only" when Settings asks for it and the source offers
     * it, otherwise the choice the core marks as recommended. With no mark it is the quality the
     * analysis names ([fallback]), and failing that the first choice.
     */
    fun preferredQualityLabel(
        options: List<Pair<String, CoreSourceQualityChoice>>,
        configured: DefaultQualitySetting,
        fallback: String,
    ): String {
        val audioOnly = options.firstOrNull { it.second.audioOnly }
            .takeIf { configured == DefaultQualitySetting.AudioOnly }
        val chosen = audioOnly
            ?: options.firstOrNull { it.second.recommended }
            ?: options.firstOrNull { it.first.trim().equals(fallback.trim(), ignoreCase = true) }
            ?: options.firstOrNull()
        return chosen?.first ?: fallback
    }

    fun optionSummary(options: List<String>, fallback: String): String =
        options
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .takeIf { it.isNotEmpty() }
            ?.joinToString(" · ")
            ?: fallback

    /**
     * Sanitize only UI presentation: resolved provider labels are still kept verbatim
     * as selection-map keys so that multiple provider formats remain selectable.
     */
    fun displayLabel(value: String): String =
        SourceMetadataPolicy.qualityLabel(SourceMetadataPolicy.diagnostic(value))

    fun displaySummary(options: List<String>, fallback: String): String {
        val shown = options.take(8).map(::displayLabel)
        val more = if (options.size > 8) " · … ${options.size - 8} more" else ""
        return (optionSummary(shown, displayLabel(fallback)) + more)
            .take(SourceMetadataPolicy.MaxDiagnosticChars)
    }

    fun downloadSettingsSummary(wifiOnlyDownloads: Boolean, maxConcurrentDownloads: Int): String =
        "${if (wifiOnlyDownloads) "Wi-Fi only" else "Any network"} · $maxConcurrentDownloads concurrent"
}
