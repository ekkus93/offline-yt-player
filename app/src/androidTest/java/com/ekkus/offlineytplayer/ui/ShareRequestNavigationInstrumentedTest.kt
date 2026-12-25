package com.ekkus.offlineytplayer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Emulator 2026-12-14: with MainActivity singleTop, a link shared while the app showed
 * another tab opened Add with the old link, because the Add tab restored its saved state.
 */
@RunWith(AndroidJUnit4::class)
class ShareRequestNavigationInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private var sharedUrl by mutableStateOf<String?>(null)
    private var shareRequestId by mutableStateOf(0L)

    private fun share(url: String) = compose.runOnIdle {
        sharedUrl = url
        shareRequestId += 1
    }

    private fun waitForText(text: String) = compose.waitUntil(10_000) {
        runCatching { compose.onNodeWithText(text).assertIsDisplayed() }.isSuccess
    }

    private fun showApp(restoration: StateRestorationTester? = null) {
        val content = @androidx.compose.runtime.Composable {
            OfflineYTPlayerApp(
                initialSharedUrl = sharedUrl, shareRequestId = shareRequestId,
                onLibraryQueryChanged = {}, onUpdateSettings = {},
            )
        }
        if (restoration != null) restoration.setContent(content) else compose.setContent(content)
    }

    private fun assertLibraryTabSelected() {
        compose.onNode(hasText("Library") and isSelected()).assertExists()
        compose.onNodeWithContentDescription("Video link").assertDoesNotExist()
    }

    @Test
    fun aNewShareFromAnotherTabOpensAFreshAddScreenForThatLink() {
        val first = "https://youtu.be/aaaaaaaaaaa"
        val second = "https://youtu.be/bbbbbbbbbbb"
        sharedUrl = first
        shareRequestId = 1
        showApp()
        waitForText(first)

        compose.onNodeWithText("Library").performClick()
        compose.onNodeWithText(first).assertDoesNotExist()
        share(second)
        waitForText(second)
        compose.onNodeWithText(first).assertDoesNotExist()

        // The same link shared again after the user cleared it comes back too.
        compose.onNodeWithContentDescription("Clear link").performClick()
        compose.onNodeWithText(second).assertDoesNotExist()
        share(second)
        waitForText(second)

        // Back returns to the tab the user was on before the share.
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
        assertLibraryTabSelected()
    }

    @Test
    fun aRecreatedScreenDoesNotReplayTheLastShare() {
        val url = "https://youtu.be/ccccccccccc"
        sharedUrl = url
        shareRequestId = 3
        val restoration = StateRestorationTester(compose)
        showApp(restoration)
        waitForText(url)
        compose.onNodeWithText("Library").performClick()
        assertLibraryTabSelected()

        restoration.emulateSavedInstanceStateRestore()

        assertLibraryTabSelected()
        compose.onNodeWithText(url).assertDoesNotExist()
    }
}
