package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Video details with a status notice covers neither of its two language rows. The heights are
 * those left to the page under the status and navigation bars.
 */
@RunWith(AndroidJUnit4::class)
class LibraryDetailsNoticeInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun smallestScreen() = assertRowsUncovered(320, 568, 1f)

    @Test
    fun smallestScreenAtLargeText() = assertRowsUncovered(320, 568, 1.3f)

    @Test
    fun phoneScreen() = assertRowsUncovered(393, 740, 1f)

    private fun assertRowsUncovered(width: Int, height: Int, fontScale: Float) {
        val row = LibraryRowModel(
            id = "item-1",
            title = "Dubbed fixture: a walk through the old market quarter",
            detail = "720p",
            videoPath = "/data/local/tmp/notice-video.mp4",
            audioPath = "/data/local/tmp/notice-audio.m4a",
            durationMs = 600_000L,
            totalBytes = 56_600_000L,
            storedAudio = StoredAudioLanguages(
                originalLanguage = "en",
                originalDisplayName = "English",
                extraTracks = listOf(
                    LocalExtraAudioTrack("es", "/data/local/tmp/notice-es.m4a", "es", "Spanish"),
                ),
            ),
        )
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                OfflineYTPlayerTheme {
                    Surface {
                        Box(Modifier.requiredSize(width.dp, height.dp)) {
                            LibraryDetailsPage(
                                row, null, "Downloading Japanese audio. See Downloads. Spanish audio is saved.",
                                {}, {}, {}, {}, {}, {}, {}, {},
                            )
                        }
                    }
                }
            }
        }
        val rename = compose.onNodeWithText("Rename").fetchSemanticsNode()
        val actionsTop = rename.positionInRoot.y
        for (label in listOf("Audio languages", "Subtitles")) {
            assertWhole(label, compose.onNode(hasText(label) and hasClickAction()), actionsTop)
        }
    }

    private fun assertWhole(label: String, interaction: SemanticsNodeInteraction, actionsTop: Float) {
        val node = interaction.fetchSemanticsNode()
        assertTrue("$label is clipped: ${node.boundsInRoot} of ${node.size}", node.boundsInRoot.height >= node.size.height - 1)
        assertTrue("$label is under the buttons", node.positionInRoot.y + node.size.height <= actionsTop)
    }
}
