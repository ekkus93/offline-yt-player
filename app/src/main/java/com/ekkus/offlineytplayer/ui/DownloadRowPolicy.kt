package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.downloads.DownloadConnectivity
import com.ekkus.offlineytplayer.downloads.DownloadNetworkDecision
import com.ekkus.offlineytplayer.downloads.DownloadNetworkPolicy
import com.ekkus.offlineytplayer.downloads.DownloadNetworkPreference

/** [ChooseAgain] opens a screen; the others act at once. */
internal enum class DownloadRowAction { Pause, Resume, Cancel, Retry, ChooseAgain, Remove }
internal enum class DownloadVisualState { Active, Paused, Failed, Completed }

internal data class DownloadProgressMetrics(
    val speedBytesPerSecond: Long? = null,
    val etaSeconds: Long? = null,
)

internal data class DownloadRowPresentation(
    val state: DownloadVisualState,
    val bytesDownloaded: Long,
    val totalBytes: Long?,
    val errorReason: String? = null,
    val speedBytesPerSecond: Long? = null,
    val etaSeconds: Long? = null,
) {
    val progressFraction: Double?
        get() = totalBytes?.takeIf { it > 0 }?.let { bytesDownloaded.coerceAtMost(it).toDouble() / it }

    val progressPercent: Int?
        get() = progressFraction?.let { (it * 100).toInt() }

    fun actions(): Set<DownloadRowAction> = when (state) {
        DownloadVisualState.Active -> setOf(DownloadRowAction.Pause, DownloadRowAction.Cancel)
        DownloadVisualState.Paused -> setOf(DownloadRowAction.Resume, DownloadRowAction.Cancel)
        DownloadVisualState.Failed -> setOf(DownloadRowAction.Retry, DownloadRowAction.Remove)
        DownloadVisualState.Completed -> emptySet()
    }

    fun humanReadableError(): String? = errorReason?.trim()?.takeIf { it.isNotEmpty() }

    fun trustworthySpeedBytesPerSecond(): Long? = speedBytesPerSecond?.takeIf { it > 0 }

    fun trustworthyEtaSeconds(): Long? = etaSeconds
        ?.takeIf { it >= 0 }
        ?.takeIf { totalBytes != null && bytesDownloaded <= totalBytes }

    fun trustworthySpeedAndEta(): Pair<Long, Long>? {
        val speed = trustworthySpeedBytesPerSecond() ?: return null
        val eta = trustworthyEtaSeconds() ?: return null
        return speed to eta
    }
}

internal object DownloadProgressPresentationMapper {
    fun fromProgress(
        state: DownloadVisualState,
        bytesDownloaded: Long,
        totalBytes: Long?,
        metrics: DownloadProgressMetrics = DownloadProgressMetrics(),
        errorReason: String? = null,
    ): DownloadRowPresentation = DownloadRowPresentation(
        state = state,
        bytesDownloaded = bytesDownloaded.coerceAtLeast(0),
        totalBytes = totalBytes?.takeIf { it > 0 },
        errorReason = errorReason,
        speedBytesPerSecond = metrics.speedBytesPerSecond?.takeIf { it > 0 },
        etaSeconds = metrics.etaSeconds?.takeIf { eta -> eta >= 0 && totalBytes != null },
    )
}

internal object DownloadRowControlBinding {
    fun invoke(
        action: DownloadRowAction,
        jobId: String,
        gateway: AppDownloadControlGateway,
    ): Boolean {
        val result = when (action) {
            DownloadRowAction.Pause -> gateway.pause(jobId)
            DownloadRowAction.Resume -> gateway.resume(jobId)
            DownloadRowAction.Cancel -> gateway.cancel(jobId)
            DownloadRowAction.Retry -> gateway.retry(jobId)
            DownloadRowAction.Remove -> gateway.remove(jobId)
            // Nothing is changed until the viewer has chosen.
            DownloadRowAction.ChooseAgain -> return false
        }
        // A successful FFI call can still report an illegal/no-op state transition.
        return result.error == null && result.value == true
    }
}

/**
 * Why a download that the core holds in RETRY_WAIT is not moving. On Android 14+ JobScheduler
 * stops the transfer job when the allowed network goes away and the core records RETRY_WAIT,
 * so without this the row kept saying it was downloading with frozen progress.
 * Unknown connectivity (null) never claims a network cause.
 */
internal object DownloadWaitPolicy {
    const val WaitingForWifi = "Waiting for Wi-Fi"
    const val WaitingForConnection = "Waiting for a connection"
    const val WaitingToRetry = "Waiting to retry"

    fun label(preference: DownloadNetworkPreference, connectivity: DownloadConnectivity?): String {
        if (connectivity == null) return WaitingToRetry
        return when (DownloadNetworkPolicy.decision(preference, connectivity)) {
            DownloadNetworkDecision.Allow -> WaitingToRetry
            DownloadNetworkDecision.PauseForConnectivity -> when (preference) {
                DownloadNetworkPreference.WifiOnly -> WaitingForWifi
                DownloadNetworkPreference.AnyNetwork -> WaitingForConnection
            }
        }
    }
}

/** Pure presentation rules for the Downloads screen (summary line, status text, friendly errors). */
internal object DownloadPresentationPolicy {
    private const val EtaUnavailable = "ETA unavailable"
    const val Queued = "Queued"
    private const val NoConnection = "Stopped: no connection"
    private const val NoStorage = "Stopped: not enough storage space"
    private const val ChooseAgain = "Stopped: choose again to continue"
    private const val ChooseFileAgain = "Stopped: Retry gets the current version"
    private const val ChoiceUnavailable = "What you chose can't be matched now"

    /** One-line queue summary, e.g. "2 downloading, 1 needs attention"; null when nothing to summarise. */
    fun summary(rows: List<DownloadRowModel>): String? {
        val downloading = rows.count { it.state == DownloadUiState.Active && it.waitingLabel == null && !it.queued }
        val queued = rows.count { it.state == DownloadUiState.Active && it.queued }
        val waiting = rows.count { it.state == DownloadUiState.Active && it.waitingLabel != null }
        val paused = rows.count { it.state == DownloadUiState.Paused }
        val failed = rows.count { it.state == DownloadUiState.Failed }
        val parts = buildList {
            if (downloading > 0) add("$downloading downloading")
            if (queued > 0) add("$queued queued")
            if (waiting > 0) add("$waiting waiting")
            if (paused > 0) add("$paused paused")
            if (failed > 0) add(if (failed == 1) "1 needs attention" else "$failed need attention")
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(", ")
    }

    /** "English audio" or "English subtitles" for one file added to a video, else null. */
    fun languageName(row: DownloadRowModel): String? =
        row.audioLanguage?.let { "${SourceMetadataPolicy.diagnostic(it.languageName)} audio" }
            ?: row.subtitleName?.let { "${SourceMetadataPolicy.diagnostic(it)} subtitles" }

    /** The video's title, followed by the language when the download is one language of it. */
    fun subject(row: DownloadRowModel): String =
        listOfNotNull(SourceMetadataPolicy.title(row.title), languageName(row)).joinToString(", ")

    /** Secondary status line shown under the title. Every dynamic field is redacted. */
    fun statusLine(row: DownloadRowModel): String {
        val size = SourceMetadataPolicy.diagnostic(row.size)
        val progressUnknown = if (row.percent == null) "Progress unknown" else null
        val language = languageName(row)
        return when (row.state) {
            DownloadUiState.Active -> if (row.queued) {
                listOfNotNull(Queued, language, size.takeIf { row.size.isNotEmpty() })
            } else if (row.waitingLabel != null) {
                // A stalled transfer has no current ETA; never show the last sample.
                listOfNotNull(SourceMetadataPolicy.diagnostic(row.waitingLabel), language, progressUnknown, size)
            } else listOfNotNull(language, progressUnknown, size, timeLeft(row))
            DownloadUiState.Paused -> listOfNotNull("Paused", language, progressUnknown, size)
            DownloadUiState.Failed -> rowFailure(row).let { reason ->
                listOf(if (language == null) reason else "$language ${reason.replaceFirstChar(Char::lowercaseChar)}")
            }
            DownloadUiState.Completed -> listOf(if (language == null) "In your library" else "$language, in your library")
            DownloadUiState.Canceled -> listOfNotNull("Canceled", language, progressUnknown, size)
        }.joinToString(", ")
    }

    /**
     * The core's SelectionUnavailable: what was chosen for this download can no longer be
     * fetched, or an older download does not say what that was (ADR 0008).
     */
    fun needsNewChoice(kind: String?): Boolean =
        kind?.replace("_", "")?.equals("selectionunavailable", ignoreCase = true) == true

    /** A whole video whose selected stream is gone keeps its saved files and asks for the rest. */
    fun offersChooseAgain(row: DownloadRowModel): Boolean =
        row.state == DownloadUiState.Failed && needsNewChoice(row.errorKind) && languageName(row) == null

    /** Retry resolves one added language or subtitle file afresh; a whole video is chosen again. */
    private fun rowFailure(row: DownloadRowModel): String =
        if (needsNewChoice(row.errorKind) && languageName(row) != null) {
            ChooseFileAgain
        } else {
            friendlyError(row.error, row.errorKind)
        }

    /** What the row's details say beyond its line. */
    fun failureReason(row: DownloadRowModel): String? =
        if (needsNewChoice(row.errorKind)) ChoiceUnavailable else row.error?.let { unrecognizedReason(it, row.errorKind) }

    /** The shorter line for 2.0x text: a moving download shows its percentage and time left. */
    fun compactStatusLine(row: DownloadRowModel): String {
        val percent = row.percent?.coerceIn(0, 100)
        if (row.state != DownloadUiState.Active || row.waitingLabel != null || percent == null) return statusLine(row)
        return listOfNotNull(languageName(row), "$percent%", timeLeft(row)).joinToString(", ")
    }

    private fun timeLeft(row: DownloadRowModel): String? =
        SourceMetadataPolicy.diagnostic(row.etaLabel).takeUnless { it == EtaUnavailable }

    /**
     * The row's line for a failure. It is named by the core's [kind] where that says enough, and
     * by the words of [raw] otherwise. Only recognized failures are named; any other reads as
     * the generic line, and [unrecognizedReason] keeps its text for the row's details.
     */
    fun friendlyError(raw: String?, kind: String? = null): String =
        recognizedKind(kind)
            ?: raw?.let { recognizedFailure(redactedReason(it)) }
            ?: "Stopped: something went wrong"

    /** The redacted text of a failure the row could not name; null when there is nothing to add. */
    fun unrecognizedReason(raw: String?, kind: String? = null): String? =
        raw?.takeIf { it.isNotBlank() && recognizedKind(kind) == null }
            ?.let(::redactedReason)?.takeIf { it.isNotEmpty() && recognizedFailure(it) == null }
            ?.let(::withoutAddresses)

    /**
     * The details show a reason nobody has read, so more goes than [redactedReason] takes: an
     * address keeps only its host, a file path on the phone goes, and so does a signature or
     * token written outside an address.
     */
    private fun withoutAddresses(redacted: String): String = redacted
        .replace(addressPath, "$1/[REDACTED]")
        .replace(filePath, "[REDACTED_PATH]")
        .replace(secretValue, "$1=[REDACTED]")

    private val wholeAddress = Regex("""(?i)(?<![\w/])(?:https?:)?//[^\s"'()<>]+""")
    private val addressPath = Regex("""(?i)((?<![\w/])(?:https?:)?//[^/\s?#"'()<>]+)[/?#][^\s"'()<>]*""")
    private val filePath = Regex("""(?<![\w./\]\-])(?:file:/{0,2})?/(?:[^/\s"'():]+/)+[^\s"'():,;]*""")
    private val secretValue =
        Regex("""(?i)\b([\w-]*(?:sig|signature|token|secret|password|api_?key))=(?!\[REDACTED)[^\s&;,"'()]+""")

    /** Takes the generated name ("NETWORK_TIMEOUT") or the core's ("NetworkTimeout"). */
    private fun recognizedKind(kind: String?): String? = when (kind?.replace("_", "")?.lowercase()) {
        "networkunavailable", "networktimeout" -> NoConnection
        "insufficientstorage" -> NoStorage
        "selectionunavailable" -> ChooseAgain
        else -> null
    }

    private fun redactedReason(raw: String) = SourceMetadataPolicy.diagnostic(raw).trim()

    private fun recognizedFailure(redacted: String): String? {
        // The words of an address or path say nothing: the app's own folder has "offline" in it.
        val lower = redacted.replace(wholeAddress, "").replace(filePath, "").lowercase()
        return when {
            "not enough" in lower && ("storage" in lower || "space" in lower) ||
                "no space left" in lower || "disk full" in lower -> NoStorage
            "network" in lower || "connection" in lower || "timed out" in lower || "timeout" in lower ||
                "unreachable" in lower || "offline" in lower || "unable to connect" in lower ||
                "could not be reached" in lower -> NoConnection
            else -> null
        }
    }
}
