package com.ekkus.offlineytplayer.ui

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.coregateway.CoreSourceAnalysis
import com.ekkus.offlineytplayer.coregateway.CoreSourceQualityChoice
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Analyzing puts the keyboard away, so it does not cover the size line and the Download button. */
@RunWith(AndroidJUnit4::class)
class AddKeyboardInstrumentedTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var view: View

    private fun keyboardShown(): Boolean {
        var shown = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            shown = ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        return shown
    }

    private fun typeALink() {
        // An emulator with a hardware keyboard would otherwise never show the on-screen one.
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("settings put secure show_ime_with_hard_keyboard 1").close()
        val source = FakeSourceAnalysisGateway(
            analysis = CoreSourceAnalysis(
                sourceUrl = "https://youtu.be/dQw4w9WgXcQ",
                title = "Keyboard fixture",
                durationMs = 42_000L,
                thumbnailUrl = null,
                qualityLabel = "720p",
                estimatedBytes = 10_000_000L,
                qualityOptions = listOf(CoreSourceQualityChoice("720p", 10_000_000L, "video-720p")),
            ),
        )
        compose.setContent {
            view = LocalView.current
            OfflineYTPlayerApp(sourceAnalysisGateway = source, onLibraryQueryChanged = {}, onUpdateSettings = {})
        }
        compose.onNodeWithContentDescription(AppDestination.Add.accessibilityLabel).performClick()
        compose.onNodeWithContentDescription("Video link").performClick()
        compose.onNodeWithContentDescription("Video link").performTextInput("https://youtu.be/dQw4w9WgXcQ")
        compose.waitUntil(10_000) { keyboardShown() }
    }

    private fun assertKeyboardPutAway() {
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithText("Keyboard fixture").assertExists() }.isSuccess
        }
        compose.onNodeWithContentDescription("Video link").assertIsNotFocused()
        compose.waitUntil(10_000) { !keyboardShown() }
    }

    @Test
    fun theAnalyzeButtonPutsTheKeyboardAway() {
        typeALink()
        compose.onNodeWithText("Analyze").performClick()
        assertKeyboardPutAway()
    }

    @Test
    fun theKeyboardActionAnalyzesAndPutsTheKeyboardAway() {
        typeALink()
        compose.onNodeWithContentDescription("Video link").performImeAction()
        assertKeyboardPutAway()
    }
}
