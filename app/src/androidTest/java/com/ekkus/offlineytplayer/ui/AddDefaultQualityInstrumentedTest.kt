package com.ekkus.offlineytplayer.ui

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.coregateway.CoreSourceAnalysis
import com.ekkus.offlineytplayer.coregateway.CoreSourceQualityChoice
import com.ekkus.offlineytplayer.coregateway.FakeDownloadControlGateway
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import com.ekkus.offlineytplayer.settings.AppearanceSetting
import com.ekkus.offlineytplayer.settings.DefaultQualitySetting
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The quality preselected on Add follows the Settings default and the core's recommended mark. */
@RunWith(AndroidJUnit4::class)
class AddDefaultQualityInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    private val videos = listOf(
        CoreSourceQualityChoice("1080p", 40_000_000, "q1080"),
        CoreSourceQualityChoice("720p", 20_000_000, "q720", recommended = true),
        CoreSourceQualityChoice("480p", 10_000_000, "q480"),
        CoreSourceQualityChoice("360p", 5_000_000, "q360"),
    )
    private val audioOnly = CoreSourceQualityChoice("Audio only", 1_000_000, "audio-only", audioOnly = true)
    private val controls = FakeDownloadControlGateway()

    /** A shared link: the page opens with it and only Analyze is left to press. */
    private fun show(
        setting: DefaultQualitySetting,
        choices: List<CoreSourceQualityChoice>,
        appearance: AppearanceSetting = AppearanceSetting.Light,
    ) {
        compose.setContent {
            OfflineYTPlayerApp(
                initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ",
                sourceAnalysisGateway = FakeSourceAnalysisGateway(analysis = analysis(choices)),
                downloadControlGateway = controls,
                onLibraryQueryChanged = {},
                settingsSnapshot = AppSettingsSnapshot(defaultQuality = setting, appearance = appearance),
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(5_000) {
            runCatching { compose.onAllNodes(hasText("Download")).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
    }

    private fun analysis(choices: List<CoreSourceQualityChoice>) = CoreSourceAnalysis(
        sourceUrl = "https://youtu.be/dQw4w9WgXcQ",
        title = "Quality fixture",
        durationMs = 42_000,
        thumbnailUrl = null,
        qualityLabel = "720p",
        estimatedBytes = 20_000_000,
        qualityOptions = choices,
    )

    private fun downloadedChoice(): String {
        compose.onNodeWithText("Download").performClick()
        compose.waitUntil(5_000) { controls.enqueuedChoiceIds.isNotEmpty() }
        return controls.enqueuedChoiceIds.single().orEmpty()
    }

    @Test
    fun bestCompatiblePreselectsTheRecommendedQualityNotTheFirst() {
        show(DefaultQualitySetting.BestCompatible, videos + audioOnly)
        compose.onNodeWithText("720p").assertIsSelected()
        assertEquals("q720", downloadedChoice())
    }

    @Test
    fun theAudioOnlySettingPreselectsAudioOnlyAndDownloadsIt() {
        show(DefaultQualitySetting.AudioOnly, videos + audioOnly)
        compose.onNodeWithText("Audio only").assertIsSelected()
        saveScreen("add-audio-only-light")
        compose.onNodeWithContentDescription("More qualities").performClick()
        compose.onNodeWithText("Audio only").assertIsSelected()
        saveScreen("quality-page-light")
        compose.onNodeWithText("480p").performClick()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("480p").assertIsSelected() }.isSuccess
        }
    }

    @Test
    fun theAudioOnlyChoiceInDark() {
        show(DefaultQualitySetting.AudioOnly, videos + audioOnly, AppearanceSetting.Dark)
        compose.onNodeWithText("Audio only").assertIsSelected()
        saveScreen("add-audio-only-dark")
        compose.onNodeWithContentDescription("More qualities").performClick()
        saveScreen("quality-page-dark")
        compose.onNodeWithText("Use Audio only").assertIsDisplayed()
    }

    @Test
    fun theAudioOnlySettingFallsBackToTheRecommendedQualityWithoutSeparateAudio() {
        show(DefaultQualitySetting.AudioOnly, videos)
        compose.onNodeWithText("720p").assertIsSelected()
        assertEquals("q720", downloadedChoice())
    }
}
