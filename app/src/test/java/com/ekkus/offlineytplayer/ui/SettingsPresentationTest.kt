package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetailAsset
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetails
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.LocalSubtitleTrack
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import com.ekkus.offlineytplayer.resilience.CorruptionRecoveryPolicy
import com.ekkus.offlineytplayer.resilience.RecoveryCondition
import com.ekkus.offlineytplayer.resilience.RecoveryUiAction
import com.ekkus.offlineytplayer.settings.ManagedCleanup
import com.ekkus.offlineytplayer.settings.ManagedStorageSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsPresentationTest {
    @Test
    fun choicesWrapToTwoRowsThenOnePerRow() {
        assertEquals(5, settingsChoiceColumns(widestPx = 60, count = 5, availablePx = 340, spacingPx = 4))
        assertEquals(3, settingsChoiceColumns(widestPx = 80, count = 5, availablePx = 270, spacingPx = 4))
        assertEquals(1, settingsChoiceColumns(widestPx = 150, count = 2, availablePx = 270, spacingPx = 4))
        assertEquals(1, settingsChoiceColumns(widestPx = 500, count = 4, availablePx = 270, spacingPx = 4))
    }

    @Test
    fun aStoredValueOutsideTheOfferedChoicesIsStillShown() {
        assertEquals(listOf(1, 2, 3, 4), choicesIncluding(listOf(1, 2, 3, 4), 2))
        assertEquals(listOf(1, 2, 3, 4, 7), choicesIncluding(listOf(1, 2, 3, 4), 7))
    }

    @Test
    fun cleanupConfirmationStatesWhatIsFreedAndRepeatsTheAction() {
        val summary = ManagedStorageSummary(0, 0, 410_000_000, 18_000_000, 0)
        val incomplete = cleanupConfirmation(ManagedCleanup.Incomplete, summary)
        assertEquals("Clean incomplete", incomplete.action)
        assertTrue(incomplete.message.startsWith("410 MB of unfinished downloads are deleted."))
        val cache = cleanupConfirmation(ManagedCleanup.Cache, summary)
        assertEquals("Clear cache", cache.action)
        assertTrue(cache.message.startsWith("18.0 MB of temporary files are deleted."))
    }

    @Test
    fun onlyRetryOrUpgradeIsThePrimaryRecoveryAction() {
        fun primary(condition: RecoveryCondition) =
            primaryRecoveryAction(CorruptionRecoveryPolicy.uiState(condition).actions)
        assertEquals(RecoveryUiAction.RetryStartup, primary(RecoveryCondition.MissingAsset))
        assertEquals(RecoveryUiAction.UpgradeApplication, primary(RecoveryCondition.UnsupportedSchema))
        // A damaged database offers no automatic retry, and reset is never the main action.
        assertNull(primary(RecoveryCondition.CorruptDatabase))
    }

    @Test
    fun otherOptionsRowNamesOnlyTheActionsBehindIt() {
        assertEquals(
            "Export, support, reset",
            otherOptionsSummary(CorruptionRecoveryPolicy.uiState(RecoveryCondition.CorruptDatabase).actions),
        )
        assertEquals("Export, support", otherOptionsSummary(listOf(RecoveryUiAction.ExportDiagnostics, RecoveryUiAction.OpenSupport)))
    }

    @Test
    fun diagnosticsNameLanguagesAndRedactUrls() {
        val row = LibraryRowModel(
            id = "a",
            title = "Fixture",
            detail = "",
            audioPath = "/root/a/audio/ko.m4a",
            subtitleTracks = listOf(LocalSubtitleTrack("/root/a/subtitles/en.vtt", "en", "en", "text/vtt")),
            storedAudio = StoredAudioLanguages(
                originalDisplayName = "Korean",
                extraTracks = listOf(LocalExtraAudioTrack("t1", "/root/a/audio/pt.m4a", "pt")),
            ),
        )
        val details = CoreLibraryDetails(
            itemId = "a",
            provider = "youtube",
            mediaId = "abc",
            canonicalUrl = "https://example.test/watch?token=secret",
            displayTitle = "Fixture",
            durationMs = 1_000,
            qualityLabel = "720p",
            completed = true,
            playbackPositionMs = 432_000,
            totalBytes = 3,
            assets = listOf(
                CoreLibraryDetailAsset("1", "audio", "a/audio/ko.m4a", 39_000_000, null, true),
                CoreLibraryDetailAsset("2", "audio", "a/audio/pt.m4a", 39_000_000, null, false),
                CoreLibraryDetailAsset("3", "subtitle", "a/subtitles/en.vtt", 41_000, null, false),
            ),
        )
        val facts = diagnosticFacts(details, row).associate { it.label to it.value }
        assertEquals("a/audio/ko.m4a, 39.0 MB, checksum recorded", facts["Audio, Korean"])
        assertEquals("a/audio/pt.m4a, 39.0 MB, no checksum recorded", facts["Audio, Portuguese"])
        assertEquals("a/subtitles/en.vtt, 41.0 KB", facts["Subtitles, English"])
        assertEquals("7:12", facts["Resume position"])
        assertFalse(facts.values.any { "secret" in it })
        val report = diagnosticsReport(listOf("Fixture" to diagnosticFacts(details, row), "Other" to null))
        assertTrue(report.startsWith("Fixture\nSource: youtube / abc"))
        assertTrue(report.endsWith("Other\nDetails unavailable."))
    }
}
