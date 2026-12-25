package com.ekkus.offlineytplayer.coregateway

import com.ekkus.offlineytplayer.SupportedUrlPolicy
import java.io.Closeable
import java.util.concurrent.CancellationException

/**
 * App-owned source-analysis use case.
 *
 * This boundary keeps URL validation, source resolution state mapping, and superseded-request
 * handling outside Compose widgets. Production UI can drive the same gateway through this use case
 * while deterministic JVM tests exercise the non-runtime policy without an emulator or live provider.
 */
class SourceAnalysisUseCase(
    private val gateway: AppSourceAnalysisGateway,
) : Closeable {
    private var nextTicketId: Long = 1L
    private var activeTicket: SourceAnalysisTicket? = null

    @Synchronized
    fun begin(sourceUrl: String): SourceAnalysisState {
        val normalized = SupportedUrlPolicy.normalizeSupportedUrl(sourceUrl)
        if (normalized == null) {
            // An invalid replacement request must invalidate any older in-flight result.
            activeTicket = null
            return SourceAnalysisState.Unsupported(SupportedUrlPolicy.UnsupportedUrlMessage)
        }
        val ticket = SourceAnalysisTicket(nextTicketId++, normalized)
        activeTicket = ticket
        return SourceAnalysisState.Loading(ticket)
    }

    fun analyzeBlocking(sourceUrl: String): SourceAnalysisState {
        val loading = begin(sourceUrl)
        if (loading !is SourceAnalysisState.Loading) return loading
        return analyzeBlocking(loading.ticket)
    }

    fun analyzeBlocking(ticket: SourceAnalysisTicket): SourceAnalysisState {
        val result = try {
            gateway.analyze(ticket.normalizedUrl)
        } catch (cancelled: CancellationException) {
            // Preserve coroutine cancellation instead of converting it into a retryable
            // provider error. Superseding requests and UI disposal own ticket invalidation.
            throw cancelled
        } catch (_: Exception) {
            // Provider, binding, or transport failures may throw before returning an FFI
            // result. Preserve the UI state machine without exposing URLs/credentials.
            CoreGatewayResult<CoreSourceAnalysis>(
                value = null,
                error = CoreGatewayError(
                    kind = "SOURCE_ANALYSIS_UNAVAILABLE",
                    message = "Source analysis is unavailable.",
                    retryable = true,
                ),
            )
        }
        return complete(ticket, result)
    }

    @Synchronized
    fun complete(
        ticket: SourceAnalysisTicket,
        result: CoreGatewayResult<CoreSourceAnalysis>,
    ): SourceAnalysisState {
        if (activeTicket != ticket) return SourceAnalysisState.Superseded(ticket)
        activeTicket = null
        val error = result.error
        if (error != null) return classify(error)
        val analysis = result.value ?: return SourceAnalysisState.Failed(
            CoreGatewayError(
                kind = "EMPTY_SOURCE_ANALYSIS",
                message = "Source resolver returned no media.",
                retryable = false,
            ),
        )
        return SourceAnalysisState.Resolved(analysis)
    }

    @Synchronized
    fun cancelActive(): SourceAnalysisState {
        val ticket = activeTicket ?: return SourceAnalysisState.Idle
        activeTicket = null
        return SourceAnalysisState.Superseded(ticket)
    }

    override fun close() {
        gateway.close()
    }

    private fun classify(error: CoreGatewayError): SourceAnalysisState {
        // Provider/FFI diagnostics can contain signed URLs, authorization headers,
        // cookies or transport internals. Never publish their raw message to
        // Compose; preserve the machine-readable kind and retryability instead.
        val normalizedKind = error.kind.uppercase()
        return when {
            normalizedKind.contains("UNSUPPORTED") ->
                SourceAnalysisState.Unsupported("This source is not supported.")
            normalizedKind.contains("NETWORK") || normalizedKind.contains("TIMEOUT") ->
                SourceAnalysisState.NetworkFailure(error.copy(message = "Source network request failed. Try again."))
            // The source lists the media but offers no format the app can download (for
            // example a streaming-only provider response). Analyzing again cannot help.
            normalizedKind.contains("NO_COMPATIBLE_FORMAT") || normalizedKind.contains("NOCOMPATIBLEFORMAT") ->
                SourceAnalysisState.Failed(
                    error.copy(message = NO_DOWNLOADABLE_FORMAT_MESSAGE, retryable = false),
                )
            // YouTube answered, but said it will not serve this video to the app (removed, private,
            // region-restricted) or wants a sign-in. The core reports both as SourceChanged with
            // these fixed messages; retrying cannot help, and "metadata changed" would mislead.
            isSourceChanged(normalizedKind) && error.message.trim() == PROVIDER_NOT_PLAYABLE_CORE_MESSAGE ->
                SourceAnalysisState.Failed(error.copy(message = PROVIDER_NOT_PLAYABLE_MESSAGE, retryable = false))
            isSourceChanged(normalizedKind) && error.message.trim() == PROVIDER_SIGN_IN_CORE_MESSAGE ->
                SourceAnalysisState.Failed(error.copy(message = PROVIDER_SIGN_IN_MESSAGE, retryable = false))
            isSourceChanged(normalizedKind) || normalizedKind.contains("PARSER") ->
                SourceAnalysisState.SourceChanged(error.copy(message = "Source metadata changed or could not be parsed. Analyze again."))
            normalizedKind == "SOURCE_ANALYSIS_UNAVAILABLE" ->
                SourceAnalysisState.Failed(error.copy(message = "Source analysis is unavailable."))
            else ->
                SourceAnalysisState.Failed(error.copy(message = "Source analysis failed. Check the link and try again."))
        }
    }
}

private fun isSourceChanged(normalizedKind: String): Boolean =
    normalizedKind.contains("SOURCE_CHANGED") || normalizedKind.contains("SOURCECHANGE")

/**
 * Fixed messages the Rust core uses when YouTube's playability status is not OK
 * (`parse_player` in `core/src/youtube_source/parse.rs`). They cross the FFI unchanged, so the
 * app can tell these cases apart from a real change in the source's format.
 */
internal const val PROVIDER_NOT_PLAYABLE_CORE_MESSAGE = "YouTube did not make this media playable to this request"
internal const val PROVIDER_SIGN_IN_CORE_MESSAGE = "YouTube requires sign-in for this request"

internal const val PROVIDER_NOT_PLAYABLE_MESSAGE =
    "This video is unavailable. It may be private or removed. Try another link."
internal const val PROVIDER_SIGN_IN_MESSAGE =
    "YouTube requires you to sign in for this video, which the app can't do. Analyzing again won't help."

internal const val NO_DOWNLOADABLE_FORMAT_MESSAGE =
    "This link isn't available in a downloadable format right now. Analyzing again won't help."

data class SourceAnalysisTicket(
    val id: Long,
    val normalizedUrl: String,
)

sealed class SourceAnalysisState {
    object Idle : SourceAnalysisState()
    data class Loading(val ticket: SourceAnalysisTicket) : SourceAnalysisState()
    data class Resolved(val analysis: CoreSourceAnalysis) : SourceAnalysisState()
    data class Unsupported(val message: String) : SourceAnalysisState()
    data class NetworkFailure(val error: CoreGatewayError) : SourceAnalysisState()
    data class SourceChanged(val error: CoreGatewayError) : SourceAnalysisState()
    data class Failed(val error: CoreGatewayError) : SourceAnalysisState()
    data class Superseded(val ticket: SourceAnalysisTicket) : SourceAnalysisState()
}

/**
 * The largest size a source can state for one file and be believed. It is the core's
 * `max_asset_bytes`, so a file stated as larger could not be downloaded anyway.
 */
internal const val MaxPlausibleDownloadBytes = 64L * 1024 * 1024 * 1024

/** [bytes] when it can be one file's size; anything else is treated as not stated. */
internal fun plausibleDownloadBytes(bytes: Long?): Long? = bytes?.takeIf { it in 1..MaxPlausibleDownloadBytes }
