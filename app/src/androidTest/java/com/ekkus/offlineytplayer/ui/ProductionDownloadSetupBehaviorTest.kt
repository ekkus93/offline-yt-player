package com.ekkus.offlineytplayer.ui

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.unit.dp
import com.ekkus.offlineytplayer.coregateway.CoreSourceAudioTrack
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsEnabled
import org.junit.Rule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.DownloadSelectionOptions
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreSourceAnalysis
import com.ekkus.offlineytplayer.coregateway.CoreSourceAudioChoice
import com.ekkus.offlineytplayer.coregateway.CoreSourceSubtitleChoice
import com.ekkus.offlineytplayer.coregateway.CoreSourceQualityChoice
import com.ekkus.offlineytplayer.coregateway.FakeDownloadControlGateway
import org.junit.Assert.assertEquals
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Test

class ProductionDownloadSetupBehaviorTest {
    @get:Rule
    val compose = createComposeRule()


    @Test
    fun add_analyze_setup_and_download_use_gateway_boundaries() {
        val source = FakeSourceAnalysisGateway()
        val controls = FakeDownloadControlGateway()
        compose.setContent {
            OfflineYTPlayerApp(
                initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ",
                sourceAnalysisGateway = source,
                downloadControlGateway = controls,
            
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }

        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            runCatching {
                compose.onNodeWithText("Fixture source").assertIsDisplayed()
            }.isSuccess
        }

        // SupportedUrlPolicy canonicalizes share/short links before analysis.
        compose.runOnIdle {
            assertEquals(listOf("https://www.youtube.com/watch?v=dQw4w9WgXcQ"), source.analyzedUrls)
        }
        compose.onNodeWithText("Download").assertIsEnabled()
        compose.onNodeWithText("Fixture source").assertIsDisplayed()
        compose.onNodeWithText("About 12.6 MB plus subtitles, on Wi-Fi only").assertIsDisplayed()
        compose.onNodeWithText("Audio only").performClick()
        compose.onNodeWithText("About 2.1 MB plus subtitles, on Wi-Fi only").assertIsDisplayed()
        compose.onNodeWithText("Subtitles").performClick()
        compose.onNodeWithText("No subtitles").performClick()
        compose.onNodeWithText("Subtitle size unavailable.").assertDoesNotExist()
        compose.onNodeWithText("Use no subtitles").performClick()
        compose.onNodeWithText("About 2.1 MB, on Wi-Fi only").assertIsDisplayed()
        compose.onNodeWithText("Subtitles").performClick()
        compose.onNodeWithText("English").performClick()
        compose.onNodeWithText("Subtitle size unavailable.").assertIsDisplayed()
        compose.onNodeWithText("Use English subtitles").assertIsDisplayed().performClick()
        compose.onNodeWithText("About 2.1 MB plus subtitles, on Wi-Fi only").assertIsDisplayed()
        compose.onNodeWithText("Download").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { controls.enqueuedJobIds.isNotEmpty() }
        compose.runOnIdle {
            assertEquals(listOf("https://youtu.be/dQw4w9WgXcQ"), controls.enqueuedJobIds)
            assertEquals(listOf("audio-only"), controls.enqueuedChoiceIds)
            assertEquals(listOf("subtitle-en"), controls.enqueuedSelections.map { it.subtitleTrackId })
        }
    }

    @Test
    fun downloadSetupDoesNotRenderSignedResolvedSourceUrlsOrIdentityTokens() {
        val marker = "RMD1802_SETUP_PRIVATE_MARKER"
        val source = FakeSourceAnalysisGateway(
            analysis = CoreSourceAnalysis(
                sourceUrl = "https://youtu.be/dQw4w9WgXcQ?token=$marker",
                title = "Sensitive source",
                durationMs = 4_000L,
                thumbnailUrl = null,
                qualityLabel = "720p",
                estimatedBytes = 10L,
                qualityOptions = listOf(CoreSourceQualityChoice("720p", 10L, "video-720p")),
                sourceProvider = "fixture",
                sourceMediaId = "https://example.test/id?token=$marker",
            ),
        )
        compose.setContent {
            OfflineYTPlayerApp(
                initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ",
                sourceAnalysisGateway = source,
                downloadControlGateway = FakeDownloadControlGateway(),
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            runCatching { compose.onNodeWithText("Sensitive source").assertIsDisplayed() }.isSuccess
        }
        // Source identity is no longer drawn on the Add screen; it belongs to Diagnostics.
        compose.onNodeWithText("Canonical URL", substring = true).assertDoesNotExist()
        compose.onNodeWithText(marker, substring = true).assertDoesNotExist()
    }

    @Test
    fun downloadSetupAndAdvancedOptionsRedactProviderLabelsWithoutChangingSelectionIds() {
        val marker = "RMD1802_PRIVATE_FORMAT_LABEL"
        val quality = "720p https://example.test/quality?token=$marker"
        val audio = "Audio https://example.test/audio?token=$marker"
        val subtitle = "English https://example.test/subtitle?token=$marker"
        val container = "mp4 https://example.test/container?token=$marker"
        val source = FakeSourceAnalysisGateway(
            analysis = CoreSourceAnalysis(
                sourceUrl = "https://youtu.be/dQw4w9WgXcQ",
                title = "Sensitive provider options",
                durationMs = 42_000L,

                thumbnailUrl = null,
                qualityLabel = quality,
                estimatedBytes = 10L,
                qualityOptions = listOf(
                    CoreSourceQualityChoice(quality, 10L, "private-quality-id", separateAudio = true),
                ),
                subtitleOptions = listOf(
                    CoreSourceSubtitleChoice(
                        trackId = "private-subtitle-id",
                        language = "en",
                        label = subtitle,
                        format = "vtt",
                        autoGenerated = false,
                    ),
                ),
                audioOptions = listOf(
                    CoreSourceAudioChoice("private-audio-id", audio, "m4a", 128_000),
                    CoreSourceAudioChoice("other-audio-id", "Ordinary audio", "m4a", 160_000),
                ),
                containerOptions = listOf(container),
            ),
        )
        val controls = FakeDownloadControlGateway()
        compose.setContent {
            OfflineYTPlayerApp(
                initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ",
                sourceAnalysisGateway = source,
                downloadControlGateway = controls,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("Sensitive provider options").assertIsDisplayed() }.isSuccess
        }
        // The quality choice renders as a segment on the Add screen.
        compose.onNodeWithText("720p https://example.test/quality?REDACTED")
            .assertExists()
        compose.onNodeWithText(marker, substring = true).assertDoesNotExist()
        compose.onNodeWithText("Subtitles").performClick()
        compose.onNodeWithText("English https://example.test/subtitle?REDACTED")
            .assertExists()
        compose.onNodeWithText(marker, substring = true).assertDoesNotExist()
        // The confirm action is fixed: reachable without scrolling.
        compose.onNodeWithText("Use English https://example.test/subtitle?REDACTED subtitles")
            .assertIsDisplayed().performClick()
        compose.onNodeWithText("Download").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { controls.enqueuedChoiceIds.isNotEmpty() }
        compose.runOnIdle {
            assertEquals(listOf("private-quality-id"), controls.enqueuedChoiceIds)
        }
        compose.onNodeWithText(marker, substring = true).assertDoesNotExist()
    }

    @Test
    fun audioLanguagesKeepTheOriginalAndOnlyAConfirmedChoiceIsDownloaded() {
        val controls = FakeDownloadControlGateway()
        val source = FakeSourceAnalysisGateway(
            analysis = CoreSourceAnalysis(
                sourceUrl = "https://youtu.be/dQw4w9WgXcQ",
                title = "Dubbed fixture",
                durationMs = 42_000L,
                thumbnailUrl = null,
                qualityLabel = "720p",
                estimatedBytes = 10_000_000L,
                qualityOptions = listOf(
                    CoreSourceQualityChoice("720p", 10_000_000L, "video-720p", separateAudio = true),
                ),
                audioTracks = listOf(
                    CoreSourceAudioTrack("pt", "pt", "Portuguese", isOriginal = true, estimatedBytes = 2_000_000L),
                    CoreSourceAudioTrack("es", "es", "Spanish", isOriginal = false, estimatedBytes = 3_000_000L),
                ),
            ),
        )
        compose.setContent {
            OfflineYTPlayerApp(
                initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ",
                sourceAnalysisGateway = source,
                downloadControlGateway = controls,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("Dubbed fixture").assertIsDisplayed() }.isSuccess
        }

        // Back leaves the previous selection.
        compose.onNodeWithText("Audio languages").performClick()
        // One node: the name, why it is locked, its size and that it is selected.
        compose.onNodeWithText("Portuguese").assertIsOn().assertIsNotEnabled().assertHeightIsAtLeast(48.dp)
            .assert(hasText("Original, always kept, 2.0 MB"))
        compose.onNodeWithText("Spanish").assertIsOff().performClick()
        compose.onNodeWithText("2 languages, 5.0 MB of audio").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back to Add a video").performClick()
        compose.onNodeWithText("Portuguese").assertIsDisplayed()

        compose.onNodeWithText("Audio languages").performClick()
        compose.onNodeWithText("1 language, 2.0 MB of audio").assertIsDisplayed()
        compose.onNodeWithText("Spanish").performClick()
        compose.onNodeWithText("Use these languages").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Audio languages, Portuguese, Spanish").assertIsDisplayed()
        compose.onNodeWithText("Download").performClick()
        compose.waitUntil(5_000) { controls.enqueuedSelections.isNotEmpty() }
        compose.runOnIdle {
            assertEquals(listOf("es"), controls.enqueuedSelections.single().extraAudioTrackIds)
        }
    }

    /** Two dubs named alike, with no sizes: each is chosen on its own, whatever the source's order. */
    @Test
    fun languagesWithOneNameAreToldApartAndChosenOnTheirOwn() {
        val controls = FakeDownloadControlGateway()
        val original = CoreSourceAudioTrack("pt", "pt", "Portuguese", isOriginal = true, estimatedBytes = null)
        val spanish = listOf("es.3", "es.5").map { CoreSourceAudioTrack(it, "es", "Spanish", false, null) }
        val source = FakeSourceAnalysisGateway(
            analysis = CoreSourceAnalysis(
                sourceUrl = "https://youtu.be/dQw4w9WgXcQ",
                title = "Twin fixture",
                durationMs = 42_000L,
                thumbnailUrl = null,
                qualityLabel = "720p",
                estimatedBytes = 10_000_000L,
                qualityOptions = listOf(
                    CoreSourceQualityChoice("720p", 10_000_000L, "video-720p", separateAudio = true),
                ),
                audioTracks = listOf(original) + spanish.reversed(),
            ),
        )
        compose.setContent {
            OfflineYTPlayerApp(
                initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ",
                sourceAnalysisGateway = source,
                downloadControlGateway = controls,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("Twin fixture").assertIsDisplayed() }.isSuccess
        }

        compose.onNodeWithText("Audio languages").performClick()
        compose.onNodeWithText("Portuguese").assert(hasText("Original, always kept, size unavailable"))
        compose.onNodeWithText("Spanish (track es.3)").assertIsOff().performClick()
        compose.onNodeWithText("Spanish (track es.3)").assertIsOn()
        compose.onNodeWithText("Spanish (track es.5)").assertIsOff()
        compose.onNodeWithText("2 languages, size unavailable").assertIsDisplayed()
        compose.onNodeWithText("Use these languages").performClick()
        compose.onNodeWithContentDescription("Audio languages, Portuguese, Spanish (track es.3)").assertIsDisplayed()
        compose.onNodeWithText("Download").performClick()
        compose.waitUntil(5_000) { controls.enqueuedSelections.isNotEmpty() }
        compose.runOnIdle {
            assertEquals(listOf("es.3"), controls.enqueuedSelections.single().extraAudioTrackIds)
        }
    }

    @Test
    fun statedSubtitleSizesAreShownAndCountedOneAtATime() {
        fun subtitle(id: String, label: String, bytes: Long) =
            CoreSourceSubtitleChoice(id, id, label, "vtt", autoGenerated = false, estimatedBytes = bytes)
        val source = FakeSourceAnalysisGateway(
            analysis = CoreSourceAnalysis(
                sourceUrl = "https://youtu.be/dQw4w9WgXcQ",
                title = "Subtitle sizes fixture",
                durationMs = 42_000L,
                thumbnailUrl = null,
                qualityLabel = "720p",
                estimatedBytes = 10_000_000L,
                qualityOptions = listOf(CoreSourceQualityChoice("720p", 10_000_000L, "video-720p")),
                subtitleOptions = listOf(subtitle("en", "English", 40_000L), subtitle("fr", "French", 1_400_000L)),
            ),
        )
        compose.setContent {
            OfflineYTPlayerApp(
                initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ",
                sourceAnalysisGateway = source,
                downloadControlGateway = FakeDownloadControlGateway(),
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("Subtitle sizes fixture").assertIsDisplayed() }.isSuccess
        }
        compose.onNodeWithText("About 10.0 MB, on Wi-Fi only").assertIsDisplayed()

        compose.onNodeWithText("Subtitles").performClick()
        compose.onNodeWithText("Subtitles add about 40.0 KB.").assertIsDisplayed()
        compose.onNodeWithText("French").performClick()
        compose.onNodeWithText("Subtitles add about 1.4 MB.").assertIsDisplayed()
        compose.onNodeWithText("Use French subtitles").performClick()
        compose.onNodeWithText("About 11.4 MB, on Wi-Fi only").assertIsDisplayed()
    }

    @Test
    fun qualitiesThatDoNotFitTheRowAreChosenOnTheQualityPage() {
        val controls = FakeDownloadControlGateway()
        val labels = listOf("2160p", "1440p", "1080p", "720p", "480p")
        val source = FakeSourceAnalysisGateway(
            analysis = CoreSourceAnalysis(
                sourceUrl = "https://youtu.be/dQw4w9WgXcQ",
                title = "Many qualities fixture",
                durationMs = 42_000L,
                thumbnailUrl = null,
                qualityLabel = "2160p",
                estimatedBytes = 10L,
                qualityOptions = labels.map { CoreSourceQualityChoice(it, 10L, "video-$it") },
            ),
        )
        compose.setContent {
            OfflineYTPlayerApp(
                initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ",
                sourceAnalysisGateway = source,
                downloadControlGateway = controls,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("Many qualities fixture").assertIsDisplayed() }.isSuccess
        }
        compose.onNodeWithText("480p").assertDoesNotExist()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("480p").performClick()
        compose.onNodeWithText("Use 480p").assertIsDisplayed().performClick()
        compose.onNodeWithText("480p").assertIsSelected()
        compose.onNodeWithText("Download").performClick()
        compose.waitUntil(5_000) { controls.enqueuedChoiceIds.isNotEmpty() }
        compose.runOnIdle { assertEquals(listOf("video-480p"), controls.enqueuedChoiceIds) }
    }

    @Test
    fun sourceWithNoExecutableQualityDoesNotOfferEnabledDownload() {
        val controls = FakeDownloadControlGateway()
        val source = FakeSourceAnalysisGateway(
            analysis = CoreSourceAnalysis(
                sourceUrl = "https://youtu.be/dQw4w9WgXcQ",
                title = "No compatible format fixture",
                durationMs = 4_000L,
                thumbnailUrl = null,
                qualityLabel = "No compatible format",
                estimatedBytes = null,
                qualityOptions = emptyList(),
            ),
        )
        compose.setContent {
            OfflineYTPlayerApp(
                initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ",
                sourceAnalysisGateway = source,
                downloadControlGateway = controls,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            runCatching { compose.onNodeWithText("No compatible format fixture").assertIsDisplayed() }.isSuccess
        }
        compose.onNodeWithText("No compatible format").assertIsDisplayed()
        compose.onNodeWithText("Download").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(emptyList<String>(), controls.enqueuedJobIds) }
    }

    @Test
    fun downloadSetupGatewayFailureCannotExposeProviderCredentials() {
        val secret = "RMD1802_ENQUEUE_PRIVATE_TOKEN"
        val called = AtomicBoolean(false)
        val controls = object : AppDownloadControlGateway by FakeDownloadControlGateway() {
            override fun enqueue(jobId: String, options: DownloadSelectionOptions): CoreGatewayResult<Boolean> {
                called.set(true)
                return CoreGatewayResult(
                    value = false,
                    error = CoreGatewayError(
                        kind = "fixture_failure",
                        message = "Authorization: Bearer $secret",
                        retryable = false,
                    ),
                )
            }
        }
        compose.setContent {
            OfflineYTPlayerApp(
                initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ",
                sourceAnalysisGateway = FakeSourceAnalysisGateway(),
                downloadControlGateway = controls,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            runCatching { compose.onNodeWithText("Fixture source").assertIsDisplayed() }.isSuccess
        }
        compose.onNodeWithText("Download").performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            called.get() && runCatching {
                compose.onNodeWithText("Authorization: [REDACTED]").assertIsDisplayed()
            }.isSuccess
        }
        compose.onNodeWithText(secret, substring = true).assertDoesNotExist()
    }
}
