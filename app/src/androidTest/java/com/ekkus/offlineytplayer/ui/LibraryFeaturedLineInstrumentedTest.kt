package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The featured video's line keeps the size in view however many languages it holds. */
@RunWith(AndroidJUnit4::class)
class LibraryFeaturedLineInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun largeTextKeepsTheSize() = assertLine(1.3f, listOf("English", "Japanese", "Spanish", "French"), "English + 3 more, 56.6 MB")

    @Test
    fun longNamesKeepTheSizeAtNormalText() = assertLine(
        1f,
        listOf("Portuguese (Brazil)", "Chinese (Traditional)", "Spanish (Latin America)"),
        "Portuguese (Brazil) + 2 more, 56.6 MB",
    )

    @Test
    fun namesThatFitAreAllListed() = assertLine(1f, listOf("Ga", "Ewe"), "Ga, Ewe, 56.6 MB")

    private fun assertLine(fontScale: Float, names: List<String>, shown: String) {
        val row = LibraryRowModel(
            id = "item-1",
            title = "Featured fixture",
            detail = "720p",
            videoPath = "/data/local/tmp/featured-video.mp4",
            audioPath = "/data/local/tmp/featured-audio.m4a",
            totalBytes = 56_600_000L,
            storedAudio = StoredAudioLanguages(
                originalLanguage = "und",
                originalDisplayName = names.first(),
                extraTracks = names.drop(1).mapIndexed { index, name ->
                    LocalExtraAudioTrack("t$index", "/data/local/tmp/featured-$index.m4a", "und", name)
                },
            ),
        )
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                Box(Modifier.requiredSize(320.dp, 640.dp)) {
                    OfflineYTPlayerApp(
                        libraryState = LibraryScreenState.Ready(listOf(row)),
                        onLibraryQueryChanged = {},
                        onUpdateSettings = {},
                    )
                }
            }
        }
        compose.onNodeWithText(shown, useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(shown, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val layout = layouts.single()
        // Not hasVisualOverflow: it is set for any text narrower than the room it was measured in.
        assertFalse("'$shown' is cut off below", layout.didOverflowHeight)
        repeat(layout.lineCount) { assertFalse("'$shown' is cut with an ellipsis", layout.isLineEllipsized(it)) }
    }
}
