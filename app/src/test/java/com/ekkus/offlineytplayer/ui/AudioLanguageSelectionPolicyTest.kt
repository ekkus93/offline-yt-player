package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.settings.DefaultQualitySetting
import com.ekkus.offlineytplayer.coregateway.CoreAudioLanguageDownload
import com.ekkus.offlineytplayer.coregateway.MaxPlausibleDownloadBytes
import com.ekkus.offlineytplayer.coregateway.CoreSourceAnalysis
import com.ekkus.offlineytplayer.coregateway.CoreSourceAudioChoice
import com.ekkus.offlineytplayer.coregateway.CoreSourceAudioTrack
import com.ekkus.offlineytplayer.coregateway.CoreSourceQualityChoice
import com.ekkus.offlineytplayer.playback.AudioTrackNames
import com.ekkus.offlineytplayer.playback.InMemoryAudioNameMemory
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AudioLanguagePolicyTest {
    // The naming memory is process-wide; each test starts without one.
    @Before
    fun forgetNames() {
        AudioTrackNames.memory = InMemoryAudioNameMemory()
    }

    private val korean = CoreSourceAudioTrack("ko.4", "ko", "Korean", isOriginal = true, estimatedBytes = 40)
    private val english = CoreSourceAudioTrack("en.4", "en", "English", isOriginal = false, estimatedBytes = 48)
    private val french = CoreSourceAudioTrack("fr.4", "fr", "French", isOriginal = false, estimatedBytes = 30)

    private fun setup(vararg tracks: CoreSourceAudioTrack) = downloadSetupFor(
        CoreSourceAnalysis(
            sourceUrl = "https://youtu.be/abc",
            title = "Harbor Sunrise",
            durationMs = null,
            thumbnailUrl = null,
            qualityLabel = "1080p",
            estimatedBytes = null,
            qualityOptions = listOf(
                CoreSourceQualityChoice("1080p", 1_000, choiceId = "q1080", separateAudio = true),
                CoreSourceQualityChoice("360p", 300, choiceId = "q360"),
            ),
            audioTracks = tracks.toList(),
        ),
        defaultQuality = DefaultQualitySetting.BestCompatible,
        subtitleDefault = "None",
    )

    private fun setupWithFormats(
        vararg formats: CoreSourceAudioChoice,
        tracks: List<CoreSourceAudioTrack> = emptyList(),
    ) = downloadSetupFor(
        CoreSourceAnalysis(
            sourceUrl = "https://youtu.be/abc",
            title = "Harbor Sunrise",
            durationMs = null,
            thumbnailUrl = null,
            qualityLabel = "1080p",
            estimatedBytes = null,
            qualityOptions = listOf(
                CoreSourceQualityChoice("1080p", 1_000, choiceId = "q1080", separateAudio = true),
                CoreSourceQualityChoice("360p", 300, choiceId = "q360"),
            ),
            audioOptions = formats.toList(),
            audioTracks = tracks,
        ),
        defaultQuality = DefaultQualitySetting.BestCompatible,
        subtitleDefault = "None",
    )

    /** Picks a format of the original audio; null returns to the automatic one. */
    private fun DownloadSetupState.withAudioFormat(formatId: String?): DownloadSetupState =
        copy(selectedAudioFormatId = formatId).withEstimatedSizeLabel()

    private fun format(id: String, bytes: Long?, isDefault: Boolean = false) =
        CoreSourceAudioChoice(id, id, "m4a", 128_000, estimatedBytes = bytes, isDefault = isDefault)

    @Test
    fun aSingleTrackSourceAddsItsDefaultAudioToASeparateAudioQualityOnly() {
        val setup = setupWithFormats(format("low", 100), format("high", 400, isDefault = true))

        assertEquals(1_400L, setup.estimatedBytesWithExtraAudio())
        assertEquals("1.4 KB", setup.estimatedSizeLabel)
        assertEquals("300 bytes", setupWithQuality(setup, "360p").estimatedSizeLabel)
    }

    @Test
    fun aChosenAudioFormatIsCountedInsteadOfTheDefault() {
        val setup = setupWithFormats(format("low", 100), format("high", 400, isDefault = true))

        assertEquals(1_100L, setup.withAudioFormat("low").estimatedBytesWithExtraAudio())
        assertEquals("1.1 KB", setup.withAudioFormat("low").estimatedSizeLabel)
        assertEquals("1.4 KB", setup.withAudioFormat("low").withAudioFormat(null).estimatedSizeLabel)
    }

    @Test
    fun withSeveralTracksTheChosenFormatAndTheExtraLanguagesAreBothCounted() {
        val setup = setupWithFormats(
            format("low", 100),
            format("high", 400, isDefault = true),
            tracks = listOf(korean.copy(estimatedBytes = 400), english),
        ).withExtraAudioTracks(listOf("en.4"))

        assertEquals(1_448L, setup.estimatedBytesWithExtraAudio())
        assertEquals(1_148L, setup.withAudioFormat("low").estimatedBytesWithExtraAudio())
    }

    @Test
    fun anUnstatedAudioSizeMakesTheSeparateAudioTotalUnknown() {
        val setup = setupWithFormats(format("low", 100), format("high", null, isDefault = true))

        assertEquals("Size unavailable", setup.estimatedSizeLabel)
        assertEquals("1.1 KB", setup.withAudioFormat("low").estimatedSizeLabel)
        assertEquals("300 bytes", setupWithQuality(setup, "360p").estimatedSizeLabel)
        // No format and no language list: the audio's size is not stated at all.
        assertEquals("Size unavailable", setupWithFormats().estimatedSizeLabel)
    }

    @Test
    fun anAbsurdSizeIsUnavailableOnEveryFigure() {
        for (absurd in listOf(Long.MAX_VALUE, MaxPlausibleDownloadBytes + 1, 0L, -1L)) {
            val setup = setup(korean, english.copy(estimatedBytes = absurd), french.copy(estimatedBytes = absurd))
                .withExtraAudioTracks(listOf("en.4", "fr.4"))
            val choice = setup.audioLanguageChoice()

            assertEquals("Size unavailable", setup.estimatedSizeLabel)
            assertNull(choice.extraEstimatedBytes)
            assertEquals("3 languages, size unavailable", AddPresentation.audioFooter(choice))
            assertEquals("Size unavailable", AddPresentation.audioTrackDetail(choice.tracks[1]).substringAfterLast(", "))
        }
    }

    @Test
    fun theLargestPlausibleSizeIsStillShown() {
        val setup = setup(korean.copy(estimatedBytes = MaxPlausibleDownloadBytes), english)

        assertEquals(MaxPlausibleDownloadBytes + 1_000, setup.estimatedBytesWithExtraAudio())
    }

    @Test
    fun aQualityChosenAfterTheLanguagesUpdatesEveryFigure() {
        val chosen = setup(korean, english).withExtraAudioTracks(listOf("en.4"))
        val combined = setupWithQuality(chosen, "360p")

        assertEquals("1.1 KB", chosen.estimatedSizeLabel)
        assertEquals("300 bytes", combined.estimatedSizeLabel)
        assertEquals("1.1 KB", setupWithQuality(combined, "1080p").estimatedSizeLabel)
        assertEquals("2 languages, 88 bytes of audio", AddPresentation.audioFooter(setupWithQuality(combined, "1080p").audioLanguageChoice()))
    }

    @Test
    fun nothingExtraIsSelectedByDefault() {
        val choice = setup(korean, english, french).audioLanguageChoice()

        assertTrue(choice.visible)
        assertNull(choice.unavailableReason)
        assertEquals(emptyList<String>(), choice.selectedTrackIds)
        assertEquals(1, choice.languageCount)
        assertEquals(0L, choice.extraEstimatedBytes)
        assertEquals("Audio: Original (Korean)", choice.summaryLabel)
    }

    @Test
    fun oneAudioTrackShowsNoChoice() {
        for (setup in listOf(setup(), setup(korean))) {
            val choice = setup.audioLanguageChoice()
            assertFalse(choice.visible)
            assertNull(choice.unavailableReason)
            assertSameSetup(setup, setup.withExtraAudioTracks(listOf("ko.4")))
        }
    }

    @Test
    fun theOriginalIsAlwaysCheckedAndCannotBeToggled() {
        val choice = setup(korean, english).audioLanguageChoice()
        val original = choice.tracks.first()

        assertTrue(choice.isChecked(original))
        assertFalse(choice.canToggle(original))
        assertEquals(emptyList<String>(), AudioLanguageSelectionPolicy.toggle(choice, "ko.4"))
    }

    @Test
    fun toggledDraftChangesNothingUntilConfirmed() {
        val setup = setup(korean, english, french)
        val draft = AudioLanguageSelectionPolicy.toggle(setup.audioLanguageChoice(), "fr.4")

        assertEquals(listOf("fr.4"), draft)
        assertEquals(78L, setup.audioLanguageChoice(draft).extraEstimatedBytes?.plus(48))
        assertEquals(emptyList<String>(), setup.selectedExtraAudioTrackIds)
        assertEquals(emptyList<String>(), AudioLanguageSelectionPolicy.toggle(setup.audioLanguageChoice(draft), "fr.4"))
    }

    @Test
    fun confirmedSelectionCountsSizesAndKeepsTheSourceOrder() {
        val setup = setup(korean, english, french)
            .withExtraAudioTracks(listOf("fr.4", "en.4", "fr.4", "ko.4", "gone"))
        val choice = setup.audioLanguageChoice()

        assertEquals(listOf("en.4", "fr.4"), choice.selectedTrackIds)
        assertEquals(3, choice.languageCount)
        assertEquals(78L, choice.extraEstimatedBytes)
        // Video 1,000 + original 40 + English 48 + French 30.
        assertEquals(1_118L, setup.estimatedBytesWithExtraAudio())
        assertEquals("1.1 KB", setup.estimatedSizeLabel)
        assertEquals("Audio: Original (Korean), English, French", choice.summaryLabel)
    }

    @Test
    fun anUnstatedSizeMakesTheTotalUnknown() {
        val setup = setup(korean, english.copy(estimatedBytes = null)).withExtraAudioTracks(listOf("en.4"))

        assertNull(setup.audioLanguageChoice().extraEstimatedBytes)
        assertNull(setup.estimatedBytesWithExtraAudio())
        assertEquals("Size unavailable", setup.estimatedSizeLabel)
    }

    @Test
    fun theSizeLineCountsTheSeparateOriginalAndFollowsTheSelectionAndQuality() {
        val analyzed = setup(korean.copy(estimatedBytes = 400), english.copy(estimatedBytes = 500))
        assertEquals("1.4 KB", analyzed.estimatedSizeLabel)

        val chosen = analyzed.withExtraAudioTracks(listOf("en.4"))
        assertEquals("1.9 KB", chosen.estimatedSizeLabel)
        // The 360p video file already holds its audio, so nothing is added to it.
        val combined = setupWithQuality(chosen, "360p")
        assertEquals("300 bytes", combined.estimatedSizeLabel)
        assertEquals("1.9 KB", setupWithQuality(combined, "1080p").estimatedSizeLabel)
    }

    @Test
    fun anUnstatedOriginalSizeIsNotShownAsAnExactSize() {
        val setup = setup(korean.copy(estimatedBytes = null), english)

        assertNull(setup.estimatedBytesWithExtraAudio())
        assertEquals("Size unavailable", setup.estimatedSizeLabel)
        assertEquals("300 bytes", setupWithQuality(setup, "360p").estimatedSizeLabel)
    }

    @Test
    fun aQualityWithAudioInTheVideoTakesNoExtrasAndTheSelectionReturnsAfterwards() {
        val chosen = setup(korean, english).withExtraAudioTracks(listOf("en.4"))
        val combined = setupWithQuality(chosen, "360p")
        val choice = combined.audioLanguageChoice()

        assertTrue(choice.visible)
        assertEquals(AudioLanguageSelectionPolicy.AudioInsideVideoReason, choice.unavailableReason)
        assertEquals(emptyList<String>(), choice.selectedTrackIds)
        assertFalse(choice.canToggle(choice.tracks[1]))
        assertSameSetup(combined, combined.withExtraAudioTracks(emptyList()))
        assertEquals(listOf("en.4"), setupWithQuality(combined, "1080p").audioLanguageChoice().selectedTrackIds)
    }

    @Test
    fun twinsAreToldApartInTheChoiceTheSummaryAndTheFooterCountsEachOnce() {
        val first = CoreSourceAudioTrack("es.3", "es", "Spanish", isOriginal = false, estimatedBytes = null)
        val second = first.copy(trackId = "es.5")
        val original = korean.copy(language = "es", displayName = "Spanish")
        val choice = setup(original, second, first).audioLanguageChoice(listOf("es.3"))

        assertEquals(
            listOf("Spanish (original)", "Spanish (track es.5)", "Spanish (track es.3)"),
            choice.tracks.map(choice::name),
        )
        assertEquals("Audio: Original (Spanish), Spanish (track es.3)", choice.summaryLabel)
        assertEquals("Spanish (original), Spanish (track es.3)", AddPresentation.audioValue(choice))
        assertEquals(listOf("es.3"), choice.selectedTrackIds)
        assertEquals("2 languages, size unavailable", AddPresentation.audioFooter(choice))
    }

    @Test
    fun aLanguageDownloadRowIsLabeledWithItsLanguage() {
        val download = CoreAudioLanguageDownload("item", "fr", "fr.4")
        val row = downloadRowAudioLanguages(listOf(download), Locale.US).getValue(download)

        assertEquals("item", row.itemId)
        assertEquals("fr.4", row.trackId)
        assertEquals("Audio: French", row.label)
    }

    @Test
    fun aDownloadRowUsesTheNameAndDistinctionSeenWhenTheLanguageWasChosen() {
        val twins = setup(
            korean,
            CoreSourceAudioTrack("es.3", "es", "Latin Spanish", isOriginal = false, estimatedBytes = 1),
            CoreSourceAudioTrack("es.5", "es", "Latin Spanish", isOriginal = false, estimatedBytes = 1),
        ).audioLanguageChoice()
        twins.tracks.forEach(twins::name)
        // The item the Add screen's download becomes is the analyzed link.
        val queued = CoreAudioLanguageDownload("https://youtu.be/abc", "es", "es.5")

        assertEquals(
            "Latin Spanish (track es.5)",
            downloadRowAudioLanguages(listOf(queued), Locale.US).getValue(queued).languageName,
        )
    }

    @Test
    fun queuedTwinsNeverSeenBeforeAreStillToldApartPerVideo() {
        val downloads = listOf(
            CoreAudioLanguageDownload("item", "es", "es.3"),
            CoreAudioLanguageDownload("item", "es", "es.5"),
            CoreAudioLanguageDownload("other", "es", "es.9"),
        )

        assertEquals(
            listOf("Spanish (track es.3)", "Spanish (track es.5)", "Spanish"),
            downloads.map(downloadRowAudioLanguages(downloads, Locale.US)::getValue).map { it.languageName },
        )
    }

    private fun assertSameSetup(expected: DownloadSetupState, actual: DownloadSetupState) =
        assertEquals(expected, actual)
}
