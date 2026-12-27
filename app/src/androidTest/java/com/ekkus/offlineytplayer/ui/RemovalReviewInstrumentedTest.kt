package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreAudioInventoryTrack
import com.ekkus.offlineytplayer.coregateway.CoreSubtitleInventoryTrack
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The removal step of the Audio languages and Subtitles pages on a 320 x 640 dp screen, with names
 * too long and too many for eight lines: everything that would be removed can be read.
 */
@RunWith(AndroidJUnit4::class)
class RemovalReviewInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    private var row by mutableStateOf(libraryRow())

    @Test
    fun theWholeAudioRemovalWarningCanBeReadAtNormalText() = audioWarningIsWhole(1f)

    @Test
    fun theWholeAudioRemovalWarningCanBeReadAtLargeText() = audioWarningIsWhole(1.3f)

    @Test
    fun theWholeAudioRemovalWarningCanBeReadAtTheLargestText() = audioWarningIsWhole(2f)

    @Test
    fun theWholeSubtitleRemovalWarningCanBeReadAtNormalText() = subtitleWarningIsWhole(1f)

    @Test
    fun theWholeSubtitleRemovalWarningCanBeReadAtLargeText() = subtitleWarningIsWhole(1.3f)

    @Test
    fun theWholeSubtitleRemovalWarningCanBeReadAtTheLargestText() = subtitleWarningIsWhole(2f)

    private fun audioWarningIsWhole(fontScale: Float) {
        showAudio(fontScale)
        uncheck(AudioNames.values)
        compose.onNodeWithText("Use these languages").performClick()
        assertNothingCutShort(AudioNames.values)
    }

    private fun subtitleWarningIsWhole(fontScale: Float) {
        showSubtitles(fontScale)
        uncheck(SubtitleTrackNames.values)
        compose.onNodeWithText("Use these subtitles").performClick()
        assertNothingCutShort(SubtitleTrackNames.values)
    }

    private fun uncheck(names: Collection<String>) {
        names.forEach { name ->
            val checkbox = isToggleable() and hasText(name)
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(checkbox)
            compose.onNode(checkbox).performClick()
        }
    }

    /** No text naming one of [names] has lines it does not show. */
    private fun assertNothingCutShort(names: Collection<String>) {
        compose.onNodeWithText("Confirm removal").assertExists()
        names.forEach { name ->
            val texts = compose.onAllNodes(hasText(name, substring = true), useUnmergedTree = true)
            val count = texts.fetchSemanticsNodes().size
            assertTrue("nothing names $name", count > 0)
            repeat(count) { index ->
                val layouts = mutableListOf<TextLayoutResult>()
                texts[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                val layout = layouts.single()
                val cut = layout.multiParagraph.didExceedMaxLines || layout.isLineEllipsized(layout.lineCount - 1)
                assertTrue(
                    "the text naming $name is cut short after ${layout.lineCount} lines: " +
                        layout.layoutInput.text.text.take(60) + "…",
                    !cut,
                )
            }
        }
    }

    private fun showAudio(fontScale: Float) = show(fontScale) {
        LibraryAudioPage(
            row = row,
            details = null,
            sourceGateway = null,
            downloadGateway = null,
            mutationGateway = { null },
            libraryRootPath = "/library",
            changes = AudioLanguageChanges(AudioChangeLog(MemoryStorage())),
            onBack = {},
        )
    }

    private fun showSubtitles(fontScale: Float) = show(fontScale) {
        LibrarySubtitlesPage(
            row = row,
            details = null,
            sourceGateway = null,
            downloadGateway = null,
            mutationGateway = { null },
            libraryRootPath = "/library",
            changes = SubtitleChanges(),
            onBack = {},
        )
    }

    private fun show(fontScale: Float, page: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                Box(Modifier.requiredSize(320.dp, 640.dp).testTag(Screen)) {
                    OfflineYTPlayerTheme {
                        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { page() }
                    }
                }
            }
        }
    }

    private class MemoryStorage : AudioChangeStorage {
        private var value: String? = null

        override fun read(): String? = value

        override fun write(value: String) {
            this.value = value
        }
    }

    private companion object {
        const val Screen = "small-screen"

        /** Track id to the name the source gave it. Each is within the 128 characters a name keeps. */
        val AudioNames = linkedMapOf(
            "pt.1" to "Português (Brasil), dublagem com audiodescrição para pessoas cegas ou com baixa visão",
            "de.1" to "Deutsch (Deutschland), synchronisierte Fassung mit Audiodeskription und Erläuterungen",
            "ru.1" to "Русский, дублированная дорожка с тифлокомментарием для незрячих и слабовидящих зрителей",
            "ja.1" to "日本語、視覚に障害のある方のための音声解説付き吹き替え版、監督と出演者による解説を含む特別収録版の音声トラック",
            "hi.1" to "हिन्दी, दृष्टिबाधित दर्शकों के लिए ऑडियो विवरण वाला डब किया हुआ संस्करण",
            "ar.1" to "العربية، النسخة المدبلجة مع الوصف الصوتي للمشاهدين المكفوفين وضعاف البصر",
            "es.1" to "Español (Latinoamérica), doblaje con audiodescripción y comentarios del director",
        )

        val SubtitleTrackNames = linkedMapOf(
            "pt" to "Português (Brasil), legendas para pessoas surdas ou com deficiência auditiva",
            "de" to "Deutsch (Deutschland), Untertitel für Gehörlose und Schwerhörige mit Geräuschangaben",
            "ru" to "Русский, субтитры для глухих и слабослышащих с описанием звуков и музыки",
            "ja" to "日本語、聴覚に障害のある方のためのバリアフリー字幕、効果音と音楽の説明を含む特別収録版の字幕トラック",
            "hi" to "हिन्दी, बधिर और कम सुनने वाले दर्शकों के लिए ध्वनि विवरण वाले उपशीर्षक",
            "es" to "Español (Latinoamérica), subtítulos para sordos con descripción de sonidos",
        )

        fun libraryRow() = LibraryRowModel(
            id = "item",
            title = "Fixture video",
            detail = "720p",
            storedAudio = StoredAudioLanguages(originalLanguage = "en", originalDisplayName = "English"),
            audioInventory = AudioNames.map { (id, name) ->
                CoreAudioInventoryTrack(id, id.substringBefore('.'), name, CoreAudioFileState.Present, 1_000_000)
            },
            subtitleInventory = SubtitleTrackNames.map { (id, name) ->
                CoreSubtitleInventoryTrack(id, id, name, fileState = CoreAudioFileState.Present, sizeBytes = 2_000)
            },
        )
    }
}
