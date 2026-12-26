package com.ekkus.offlineytplayer.ui

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.media3.common.C
import org.json.JSONObject

/** What the Subtitles tests of a real Library row share. */
abstract class LibrarySubtitlesTestBase : LibraryAudioLanguagesTestBase() {
    protected fun subtitle(item: String, language: String, name: String): JSONObject = planAsset(
        item, "subtitle:$language:$language.vtt", "Subtitle", "sub_$language.vtt", "subtitles/$language.vtt",
        "text/vtt", Triple(language, "$language.vtt", name),
    )

    /** Opens the Subtitles page from the Library list; [summary] is what its row reads out. */
    protected fun openSubtitles(summary: String) {
        compose.waitUntil(20_000) { exists(hasText(Title)) }
        compose.libraryAction("Details")
        openSubtitlesFromDetails(summary)
    }

    protected fun openSubtitlesFromDetails(summary: String) {
        awaitDetailsRow(summary)
        // The row is fixed, except at the largest text, where the details scroll.
        if (exists(hasText("Subtitles") and hasAnyAncestor(hasScrollAction()))) {
            compose.onNodeWithText("Subtitles").performScrollTo()
        }
        compose.onNodeWithText("Subtitles").performClick()
        compose.waitUntil(10_000) { exists(hasText("Use these subtitles")) }
    }

    protected fun awaitDetailsRow(summary: String) =
        compose.waitUntil(15_000) { exists(hasContentDescription("Subtitles, $summary")) }

    protected fun subtitleRow(name: String) = compose.onNode(isToggleable() and hasText(name))

    protected fun backToDetails() = compose.onNodeWithContentDescription("Back to video details").performClick()

    protected fun play() =
        compose.onNode(hasClickAction() and (hasText("Play") or hasText("Continue at", substring = true))).performClick()

    protected fun awaitDescription(description: String) =
        compose.waitUntil(15_000) { exists(hasContentDescription(description)) }

    /** The languages of the text tracks the session's player actually holds. */
    protected fun awaitTextTracks(vararg languages: String) {
        var seen = emptyList<String?>()
        val wanted = languages.toList().sorted()
        compose.waitUntil(20_000) {
            instrumentation.runOnMainSync {
                seen = servicePlayer?.currentTracks?.groups.orEmpty()
                    .filter { it.type == C.TRACK_TYPE_TEXT }
                    .map { it.getTrackFormat(0).language }
            }
            seen.filterNotNull().sorted() == wanted
        }
    }
}
