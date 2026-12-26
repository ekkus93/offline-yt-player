package com.ekkus.offlineytplayer.ui

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performClick

/**
 * Taps the Player's Audio control while it shows [shown]. The control is disabled while a video's
 * chosen audio track is being selected, and a tap on it then does nothing.
 */
internal fun ComposeTestRule.tapAudioControl(shown: String) {
    val control = hasContentDescription("Audio: $shown") and isEnabled()
    waitUntil(10_000) { onAllNodes(control).fetchSemanticsNodes().isNotEmpty() }
    onNode(control).performClick()
}
