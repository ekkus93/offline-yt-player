package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.downloads.Rmd1501AndroidRuntimeFixtureInstrumentedTest
import org.junit.Before
import org.junit.After
import androidx.test.core.app.ActivityScenario
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.MainActivity
import com.ekkus.offlineytplayer.grantNotificationPermission
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * RMD-604: Activity recreation (not merely Compose's synthetic saved-state restore)
 * must preserve the visible Library query while MainActivity rebinds the repository.
 */
@RunWith(AndroidJUnit4::class)
class MainActivityQueryRecreationInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()

    // Search is offered once the Library holds a video, so one is downloaded first, with the
    // deterministic local fixture of RMD-1501 (no live network).
    private val fixture = Rmd1501AndroidRuntimeFixtureInstrumentedTest()

    @Before
    fun seedOneVideo() {
        // MainActivity asks for it on launch, and the dialog would cover the Library.
        grantNotificationPermission()
        fixture.cleanRuntimeState()
        fixture.generatedWorkerExecutesDeterministicFixtureIntoCompletedLibraryState()
    }

    @After
    fun removeSeededVideo() = fixture.cleanRuntimeState()

    @Test
    fun realActivityRecreationRestoresLibrarySearchDraft() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(15_000) {
                runCatching { compose.onNodeWithContentDescription("Search your library").assertExists() }.isSuccess
            }
            compose.onNodeWithContentDescription("Search your library").performClick()
            compose.onNodeWithText("Search your library").performTextInput("RMD")
            compose.onNodeWithText("RMD").assertExists()

            scenario.recreate()
            compose.waitUntil(15_000) {
                runCatching { compose.onNodeWithText("RMD").assertExists() }.isSuccess
            }
            compose.onNodeWithText("RMD").assertExists()
        }
    }
}
