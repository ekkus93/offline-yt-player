package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.ekkus.offlineytplayer.coregateway.CoreSourceAnalysis
import com.ekkus.offlineytplayer.coregateway.CoreSourceAudioTrack
import com.ekkus.offlineytplayer.coregateway.CoreSourceQualityChoice
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/**
 * The Audio languages row on Add and on Video details, on a 320 x 640 dp screen: every language
 * when that fits on one line, else the original's name and a count, never a cut name. What is
 * read aloud always names every language.
 */
class AudioLanguageSummaryRowInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    private val long = listOf("Portuguese (Brazil)", "Chinese (Traditional)", "Spanish (Latin America)")
    private val korean = listOf("Korean", "Spanish", "French")
    private val short = listOf("Ga", "Ewe")

    @Test
    fun addCountsThreeLongNames() = addRow(long, 1.0f, "Portuguese (Brazil) + 2 more")

    @Test
    fun addCountsThreeLongNamesAtLargeText() = addRow(long, 1.3f, "Portuguese (Brazil) + 2 more")

    @Test
    fun addCountsThreeLongNamesAtTheLargestText() = addRow(long, 2.0f, "Portuguese (Brazil) + 2 more")

    @Test
    fun addCountsOneExtra() = addRow(long.take(2), 1.0f, "Portuguese (Brazil) + 1 more")

    @Test
    fun addCountsNamesThatJustMissTheRow() = addRow(korean, 1.0f, "Korean + 2 more")

    @Test
    fun addListsNamesThatFit() = addRow(short, 1.0f, "Ga, Ewe")

    @Test
    fun videoDetailsCountsThreeLongNames() = detailsRow(long, 1.0f, "Portuguese (Brazil) + 2 more")

    @Test
    fun videoDetailsCountsThreeLongNamesAtTheLargestText() = detailsRow(long, 2.0f, "Portuguese (Brazil) + 2 more")

    @Test
    fun videoDetailsListsNamesThatFit() = detailsRow(short, 1.0f, "Ga, Ewe")

    private fun addRow(names: List<String>, fontScale: Float, shown: String) {
        val source = FakeSourceAnalysisGateway(
            analysis = CoreSourceAnalysis(
                sourceUrl = "https://youtu.be/dQw4w9WgXcQ",
                title = "Summary fixture",
                durationMs = 42_000L,
                thumbnailUrl = null,
                qualityLabel = "720p",
                estimatedBytes = 10_000_000L,
                qualityOptions = listOf(CoreSourceQualityChoice("720p", 10_000_000L, "video-720p", separateAudio = true)),
                audioTracks = names.mapIndexed { index, name ->
                    CoreSourceAudioTrack("t$index", "und", name, isOriginal = index == 0, estimatedBytes = 2_000_000L)
                },
            ),
        )
        show(fontScale) {
            OfflineYTPlayerApp(
                initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ",
                sourceAnalysisGateway = source,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("Summary fixture").assertExists() }.isSuccess
        }
        compose.onNode(hasText("Audio languages") and hasClickAction()).performClick()
        // At large text the list scrolls between the title and the fixed button (ADR 0005),
        // and a language below the fold is not there until it is scrolled to.
        names.drop(1).forEach {
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(it))
            compose.onNodeWithText(it).assertIsDisplayed().performClick()
        }
        compose.onNodeWithText("Use these languages").assertIsDisplayed()
        compose.onNodeWithText("Use these languages").performClick()
        assertRow(names, shown, oneLine = fontScale == 1.0f)
    }

    private fun detailsRow(names: List<String>, fontScale: Float, shown: String) {
        val row = LibraryRowModel(
            id = "item-1",
            title = "Summary fixture",
            detail = "720p",
            videoPath = "/data/local/tmp/summary-video.mp4",
            audioPath = "/data/local/tmp/summary-audio.m4a",
            storedAudio = StoredAudioLanguages(
                originalLanguage = "und",
                originalDisplayName = names.first(),
                extraTracks = names.drop(1).mapIndexed { index, name ->
                    LocalExtraAudioTrack("t$index", "/data/local/tmp/summary-$index.m4a", "und", name)
                },
            ),
        )
        show(fontScale) { LibraryDetailsPage(row, null, null, {}, {}, {}, {}, {}, {}, {}, {}) }
        assertRow(names, shown, oneLine = fontScale == 1.0f)
    }

    /**
     * The row shows [shown] whole, and reads out every one of [names]. [oneLine] is false at large
     * text, where a long name may need a second line.
     */
    private fun assertRow(names: List<String>, shown: String, oneLine: Boolean) {
        compose.onNodeWithText(shown, useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(shown, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val layout = layouts.single()
        assertFalse("'$shown' does not fit its space", layout.hasVisualOverflow)
        repeat(layout.lineCount) { assertFalse("'$shown' is cut with an ellipsis", layout.isLineEllipsized(it)) }
        if (oneLine) assertEquals("'$shown' stays on one line", 1, layout.lineCount)
        compose.onNode(hasText("Audio languages") and hasClickAction())
            .assertContentDescriptionEquals("Audio languages, " + names.joinToString(", "))
    }

    private fun show(fontScale: Float, content: @Composable () -> Unit) {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                OfflineYTPlayerTheme {
                    Surface { Box(Modifier.requiredSize(320.dp, 640.dp)) { content() } }
                }
            }
        }
    }
}
