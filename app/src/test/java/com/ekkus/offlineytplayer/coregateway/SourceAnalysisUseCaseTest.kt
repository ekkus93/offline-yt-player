package com.ekkus.offlineytplayer.coregateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException

class SourceAnalysisUseCaseTest {
    @Test
    fun unsupportedInputFailsBeforeCallingGateway() {
        val gateway = RecordingSourceGateway()
        val useCase = SourceAnalysisUseCase(gateway)

        val state = useCase.analyzeBlocking("not a supported source")

        assertTrue(state is SourceAnalysisState.Unsupported)
        assertEquals(emptyList<String>(), gateway.requests)
    }

    @Test
    fun unsupportedReplacementInvalidatesEarlierInFlightResolution() {
        val useCase = SourceAnalysisUseCase(RecordingSourceGateway())
        val earlier = useCase.begin(supportedWatchUrl()) as SourceAnalysisState.Loading

        assertTrue(useCase.begin("unsupported replacement") is SourceAnalysisState.Unsupported)
        val stale = useCase.complete(
            earlier.ticket,
            CoreGatewayResult(value = analysis(title = "stale"), error = null),
        )

        assertTrue(stale is SourceAnalysisState.Superseded)
    }

    @Test
    fun resolvedSourceUsesGatewayResultAndPreservesCuratedChoices() {
        val gateway = RecordingSourceGateway(
            result = CoreGatewayResult(value = analysis(title = "Resolved fixture"), error = null),
        )
        val useCase = SourceAnalysisUseCase(gateway)

        val state = useCase.analyzeBlocking(supportedWatchUrl())

        assertTrue(state is SourceAnalysisState.Resolved)
        val resolved = state as SourceAnalysisState.Resolved
        assertEquals("Resolved fixture", resolved.analysis.title)
        assertEquals(listOf("720p", "Audio only"), resolved.analysis.qualityOptions.map { it.label })
        assertEquals(1, gateway.requests.size)
    }

    @Test
    fun sourceErrorsMapToActionableUseCaseStates() {
        assertTrue(analyzeError("NETWORK_FAILURE") is SourceAnalysisState.NetworkFailure)
        assertTrue(analyzeError("SOURCE_CHANGED") is SourceAnalysisState.SourceChanged)
        assertTrue(analyzeError("UNSUPPORTED_SOURCE") is SourceAnalysisState.Unsupported)
        assertTrue(analyzeError("UNKNOWN_FAILURE") is SourceAnalysisState.Failed)
    }

    @Test
    fun noDownloadableFormatIsAFinalFailureThatDoesNotSuggestAnalyzingAgain() {
        val state = analyzeError("NO_COMPATIBLE_FORMAT")

        assertTrue(state is SourceAnalysisState.Failed)
        val failed = state as SourceAnalysisState.Failed
        assertEquals(NO_DOWNLOADABLE_FORMAT_MESSAGE, failed.error.message)
        assertEquals("NO_COMPATIBLE_FORMAT", failed.error.kind)
        assertTrue(!failed.error.retryable)
        assertTrue(!failed.error.message.contains("Analyze again"))
    }

    private fun analyzeErrorWithMessage(kind: String, message: String): SourceAnalysisState =
        SourceAnalysisUseCase(
            RecordingSourceGateway(
                result = CoreGatewayResult(value = null, error = CoreGatewayError(kind, message, retryable = true)),
            ),
        ).analyzeBlocking(supportedWatchUrl())

    @Test
    fun aVideoYoutubeWillNotServeIsAFinalFailureNotASourceChange() {
        // Seen live on 2026-12-23: the "Me at the zoo" video returned playabilityStatus ERROR.
        listOf("SourceChanged", "SOURCE_CHANGED").forEach { kind ->
            val state = analyzeErrorWithMessage(kind, PROVIDER_NOT_PLAYABLE_CORE_MESSAGE)
            assertTrue(kind, state is SourceAnalysisState.Failed)
            val error = (state as SourceAnalysisState.Failed).error
            assertEquals(PROVIDER_NOT_PLAYABLE_MESSAGE, error.message)
            assertTrue(!error.retryable)
            assertTrue(!error.message.contains("Analyze again"))
            assertEquals(kind, error.kind)
        }
    }

    @Test
    fun anUnavailableVideoReadsAsTheDesignWordsIt() {
        val state = analyzeErrorWithMessage("SourceChanged", PROVIDER_NOT_PLAYABLE_CORE_MESSAGE)
        assertEquals(
            "This video is unavailable. It may be private or removed. Try another link.",
            (state as SourceAnalysisState.Failed).error.message,
        )
        val other = analyzeErrorWithMessage("UNKNOWN_FAILURE", PROVIDER_NOT_PLAYABLE_CORE_MESSAGE)
        assertEquals(
            "Source analysis failed. Check the link and try again.",
            (other as SourceAnalysisState.Failed).error.message,
        )
    }

    @Test
    fun aSignInRequirementIsAFinalFailureWithItsOwnMessage() {
        val state = analyzeErrorWithMessage("SourceChanged", "  $PROVIDER_SIGN_IN_CORE_MESSAGE  ")
        assertTrue(state is SourceAnalysisState.Failed)
        val error = (state as SourceAnalysisState.Failed).error
        assertEquals(PROVIDER_SIGN_IN_MESSAGE, error.message)
        assertTrue(!error.retryable)
    }

    @Test
    fun otherSourceChangedMessagesStillSuggestAnalyzingAgain() {
        listOf(
            "YouTube returned an unrecognized playability status",
            "YouTube video details were absent",
            "",
            "$PROVIDER_NOT_PLAYABLE_CORE_MESSAGE, plus extra private detail",
        ).forEach { message ->
            val state = analyzeErrorWithMessage("SourceChanged", message)
            assertTrue(message, state is SourceAnalysisState.SourceChanged)
            assertEquals(
                "Source metadata changed or could not be parsed. Analyze again.",
                (state as SourceAnalysisState.SourceChanged).error.message,
            )
        }
    }

    @Test
    fun theProviderMessagesAreOnlyAppliedToSourceChangedErrors() {
        // The same text under another kind must not be reinterpreted.
        val state = analyzeErrorWithMessage("NETWORK_FAILURE", PROVIDER_NOT_PLAYABLE_CORE_MESSAGE)
        assertTrue(state is SourceAnalysisState.NetworkFailure)
    }

    @Test
    fun providerErrorsNeverExposeSecretsInPresentationState() {
        val leaked = "Authorization: Bearer PRIVATE-TOKEN; Cookie: session=PRIVATE-COOKIE; " +
            "https://cdn.example.invalid/video?signature=PRIVATE-SIGNATURE"
        val kinds = listOf(
            "UNSUPPORTED_SOURCE", "NETWORK_TIMEOUT", "SOURCE_CHANGED", "PARSER_ERROR",
            "NO_COMPATIBLE_FORMAT", "UNKNOWN_FAILURE",
        )
        kinds.forEach { kind ->
            val state = SourceAnalysisUseCase(
                RecordingSourceGateway(
                    result = CoreGatewayResult(
                        value = null,
                        error = CoreGatewayError(kind, leaked, retryable = true),
                    ),
                ),
            ).analyzeBlocking(supportedWatchUrl())
            val visible = when (state) {
                is SourceAnalysisState.Unsupported -> state.message
                is SourceAnalysisState.NetworkFailure -> state.error.message
                is SourceAnalysisState.SourceChanged -> state.error.message
                is SourceAnalysisState.Failed -> state.error.message
                else -> error("Expected a failed source-analysis state for $kind")
            }
            assertTrue(visible.isNotBlank())
            assertTrue(!visible.contains("PRIVATE-"))
            assertTrue(!visible.contains("Authorization:"))
            assertTrue(!visible.contains("Cookie:"))
            if (state is SourceAnalysisState.NetworkFailure) {
                assertEquals(kind, state.error.kind)
                assertTrue(state.error.retryable)
            }
        }
    }

    @Test
    fun thrownSourceGatewayDoesNotCrashAndDoesNotRevealPrivateDiagnostics() {
        val gateway = object : AppSourceAnalysisGateway {
            override fun analyze(sourceUrl: String): CoreGatewayResult<CoreSourceAnalysis> {
                throw IllegalStateException("private signed source URL and credentials")
            }
            override fun close() = Unit
        }
        val state = SourceAnalysisUseCase(gateway).analyzeBlocking(supportedWatchUrl())
        assertTrue(state is SourceAnalysisState.Failed)
        val error = (state as SourceAnalysisState.Failed).error
        assertEquals("SOURCE_ANALYSIS_UNAVAILABLE", error.kind)
        assertEquals("Source analysis is unavailable.", error.message)
        assertTrue(error.retryable)
    }

    @Test
    fun gatewayCancellationPropagatesRatherThanBecomingRetryableSourceFailure() {
        val gateway = object : AppSourceAnalysisGateway {
            override fun analyze(sourceUrl: String): CoreGatewayResult<CoreSourceAnalysis> {
                throw CancellationException("cancelled analysis")
            }
            override fun close() = Unit
        }
        val useCase = SourceAnalysisUseCase(gateway)
        val loading = useCase.begin(supportedWatchUrl()) as SourceAnalysisState.Loading
        var cancellationObserved = false
        try {
            useCase.analyzeBlocking(loading.ticket)
        } catch (_: CancellationException) {
            cancellationObserved = true
        }
        assertTrue("Cancellation must not be turned into a provider failure", cancellationObserved)
        assertTrue(useCase.cancelActive() is SourceAnalysisState.Superseded)
    }

    @Test
    fun supersededRequestCannotPublishStaleResolution() {
        val useCase = SourceAnalysisUseCase(RecordingSourceGateway())
        val first = useCase.begin(supportedWatchUrl()) as SourceAnalysisState.Loading
        val second = useCase.begin(supportedShortUrl()) as SourceAnalysisState.Loading

        val stale = useCase.complete(first.ticket, CoreGatewayResult(value = analysis(title = "stale"), error = null))
        val current = useCase.complete(second.ticket, CoreGatewayResult(value = analysis(title = "current"), error = null))

        assertTrue(stale is SourceAnalysisState.Superseded)
        assertTrue(current is SourceAnalysisState.Resolved)
        assertEquals("current", (current as SourceAnalysisState.Resolved).analysis.title)
    }

    private fun analyzeError(kind: String): SourceAnalysisState {
        val useCase = SourceAnalysisUseCase(
            RecordingSourceGateway(
                result = CoreGatewayResult(
                    value = null,
                    error = CoreGatewayError(kind = kind, message = kind.lowercase(), retryable = false),
                ),
            ),
        )
        return useCase.analyzeBlocking(supportedWatchUrl())
    }

    private fun supportedWatchUrl(): String = "https://" + "www.youtube.com/watch?v=dQw4w9WgXcQ"

    private fun supportedShortUrl(): String = "https://" + "youtu.be/dQw4w9WgXcQ"

    private fun analysis(title: String): CoreSourceAnalysis = CoreSourceAnalysis(
        sourceUrl = supportedWatchUrl(),
        title = title,
        durationMs = 61_000,
        thumbnailUrl = null,
        qualityLabel = "720p",
        estimatedBytes = 1_000_000,
        qualityOptions = listOf(
            CoreSourceQualityChoice("720p", 1_000_000),
            CoreSourceQualityChoice("Audio only", 100_000),
        ),
    )

    private class RecordingSourceGateway(
        private val result: CoreGatewayResult<CoreSourceAnalysis> = CoreGatewayResult(
            value = CoreSourceAnalysis(
                sourceUrl = "fixture-source",
                title = "default",
                durationMs = 61_000,
                thumbnailUrl = null,
                qualityLabel = "720p",
                estimatedBytes = 1_000_000,
                qualityOptions = listOf(CoreSourceQualityChoice("720p", 1_000_000)),
            ),
            error = null,
        ),
    ) : AppSourceAnalysisGateway {
        val requests = mutableListOf<String>()

        override fun analyze(sourceUrl: String): CoreGatewayResult<CoreSourceAnalysis> {
            requests += sourceUrl
            return result
        }

        override fun close() = Unit
    }
}
