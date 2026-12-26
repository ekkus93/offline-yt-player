package com.ekkus.offlineytplayer.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedPreferencesAppSettingsStoreTest {
    private val prefs = FakeSharedPreferences()

    private fun store() = SharedPreferencesAppSettingsStore(prefs)

    @Test
    fun emptyStoreReportsDefaultsAndWritesSchemaVersion() {
        val store = store()

        assertEquals(AppSettingsSnapshot(), store.snapshot())
        assertEquals(APP_SETTINGS_SCHEMA_VERSION, prefs.rawValue("schema_version"))
        assertEquals(1, prefs.applyCount)
    }

    @Test
    fun existingSchemaVersionIsNotRewrittenOnOpen() {
        prefs.seed("schema_version", 7)

        val store = store()

        assertEquals(0, prefs.applyCount)
        assertEquals(7, store.snapshot().schemaVersion)
    }

    @Test
    fun updateRoundTripsEverySettingAndPersistsRawKeys() {
        val store = store()

        val result = store.update {
            defaultQuality = DefaultQualitySetting.AudioOnly
            wifiOnlyDownloads = false
            maxConcurrentDownloads = 5
            subtitleDefault = "English"
            rememberPlaybackPosition = false
            playbackSpeed = 1.5f
            appearance = AppearanceSetting.Dark
            libraryLayout = LibraryLayoutSetting.Grid
        }

        val expected = AppSettingsSnapshot(
            defaultQuality = DefaultQualitySetting.AudioOnly,
            wifiOnlyDownloads = false,
            maxConcurrentDownloads = 5,
            subtitleDefault = "English",
            rememberPlaybackPosition = false,
            playbackSpeed = 1.5f,
            appearance = AppearanceSetting.Dark,
            libraryLayout = LibraryLayoutSetting.Grid,
        )
        assertEquals(expected, result)
        assertEquals(expected, store.snapshot())
        assertEquals("audio_only", prefs.rawValue("download.default_quality"))
        assertEquals(false, prefs.rawValue("download.wifi_only"))
        assertEquals(5, prefs.rawValue("download.max_concurrent"))
        assertEquals("English", prefs.rawValue("download.subtitle_default"))
        assertEquals(false, prefs.rawValue("playback.remember_position"))
        assertEquals(1.5f, prefs.rawValue("playback.speed"))
        assertEquals("Dark", prefs.rawValue("appearance.theme"))
        assertEquals("Grid", prefs.rawValue("appearance.library_layout"))
        assertEquals(expected, store().snapshot())
    }

    @Test
    fun partialUpdateLeavesOtherSettingsUntouched() {
        val store = store()
        store.update {
            defaultQuality = DefaultQualitySetting.AudioOnly
            appearance = AppearanceSetting.Light
        }

        val result = store.update { wifiOnlyDownloads = false }

        assertEquals(DefaultQualitySetting.AudioOnly, result.defaultQuality)
        assertEquals(AppearanceSetting.Light, result.appearance)
        assertFalse(result.wifiOnlyDownloads)
        assertEquals(AppSettingsDefaults.MaxConcurrentDownloads, result.maxConcurrentDownloads)
    }

    @Test
    fun emptyMutationKeepsSnapshotAndRewritesSchemaVersion() {
        prefs.seed("schema_version", 0)
        val store = store()

        val result = store.update { }

        assertEquals(AppSettingsSnapshot(), result)
        assertEquals(APP_SETTINGS_SCHEMA_VERSION, prefs.rawValue("schema_version"))
    }

    @Test
    fun updateNormalisesBlankStringsToDefaultsAndTrimsWhitespace() {
        val store = store()

        val blank = store.update {
            subtitleDefault = ""
        }
        assertEquals(AppSettingsDefaults.SubtitleDefault, blank.subtitleDefault)

        val padded = store.update {
            subtitleDefault = "\tFrench\n"
        }
        assertEquals("French", padded.subtitleDefault)
    }

    @Test
    fun updateClampsConcurrencyAndPlaybackSpeed() {
        val store = store()

        val low = store.update {
            maxConcurrentDownloads = -3
            playbackSpeed = 0.01f
        }
        assertEquals(1, low.maxConcurrentDownloads)
        assertEquals(0.25f, low.playbackSpeed)

        val high = store.update {
            maxConcurrentDownloads = 99
            playbackSpeed = 10f
        }
        assertEquals(AppSettingsDefaults.MaxConcurrentDownloadsUpperBound, high.maxConcurrentDownloads)
        assertEquals(3.0f, high.playbackSpeed)
    }

    @Test
    fun updateReplacesNonFinitePlaybackSpeedWithDefault() {
        val store = store()

        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            store.update { playbackSpeed = 2f }
            assertEquals(AppSettingsDefaults.PlaybackSpeed, store.update { playbackSpeed = bad }.playbackSpeed)
        }
    }

    @Test
    fun snapshotClampsOutOfRangeStoredNumbers() {
        prefs.seed("download.max_concurrent", 100)
        prefs.seed("playback.speed", 0.0f)
        assertEquals(8, store().snapshot().maxConcurrentDownloads)
        assertEquals(0.25f, store().snapshot().playbackSpeed)

        prefs.seed("download.max_concurrent", 0)
        prefs.seed("playback.speed", 99f)
        assertEquals(1, store().snapshot().maxConcurrentDownloads)
        assertEquals(3.0f, store().snapshot().playbackSpeed)
    }

    @Test
    fun snapshotReplacesNonFiniteStoredSpeedWithDefault() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            prefs.seed("playback.speed", bad)
            assertEquals(AppSettingsDefaults.PlaybackSpeed, store().snapshot().playbackSpeed)
        }
    }

    @Test
    fun snapshotFallsBackToDefaultForUnknownOrEmptyEnumNames() {
        prefs.seed("appearance.theme", "Sepia")
        prefs.seed("appearance.library_layout", "")
        assertEquals(AppearanceSetting.Dark, store().snapshot().appearance)
        assertEquals(LibraryLayoutSetting.Grid, store().snapshot().libraryLayout)

        // Enum lookup is case-sensitive.
        prefs.seed("appearance.theme", "dark")
        assertEquals(AppearanceSetting.Dark, store().snapshot().appearance)
    }

    @Test
    fun snapshotReadsValidStoredEnumsAndStrings() {
        prefs.seed("appearance.theme", "Light")
        prefs.seed("appearance.library_layout", "Grid")
        prefs.seed("download.default_quality", "audio only")

        val snapshot = store().snapshot()

        assertEquals(AppearanceSetting.Light, snapshot.appearance)
        assertEquals(LibraryLayoutSetting.Grid, snapshot.libraryLayout)
        assertEquals(DefaultQualitySetting.AudioOnly, snapshot.defaultQuality)
    }

    @Test
    fun updateRepairsInvalidStoredValuesThroughNormalisedSnapshot() {
        prefs.seed("appearance.theme", "Sepia")
        prefs.seed("download.max_concurrent", 50)
        val store = store()

        store.update { wifiOnlyDownloads = false }

        assertEquals("Dark", prefs.rawValue("appearance.theme"))
        assertEquals(8, prefs.rawValue("download.max_concurrent"))
    }

    @Test
    fun snapshotDoesNotTrimOrNormaliseStoredStrings() {
        // Normalisation of strings happens only on update(); raw stored values are returned as-is.
        prefs.seed("download.subtitle_default", "  ")
        assertEquals("  ", store().snapshot().subtitleDefault)
    }

    @Test
    fun theDefaultQualityAnEarlierBuildStoredAsItsLabelIsKept() {
        for ((stored, expected) in listOf(
            "Best compatible" to DefaultQualitySetting.BestCompatible,
            "Audio only" to DefaultQualitySetting.AudioOnly,
            "best_compatible" to DefaultQualitySetting.BestCompatible,
            "audio_only" to DefaultQualitySetting.AudioOnly,
        )) {
            prefs.seed("download.default_quality", stored)
            assertEquals(stored, expected, store().snapshot().defaultQuality)
        }
        prefs.seed("download.default_quality", "Audio only")
        store().update { wifiOnlyDownloads = false }
        assertEquals("audio_only", prefs.rawValue("download.default_quality"))
    }

    @Test
    fun anUnknownDefaultQualityReadsAsBestCompatible() {
        for (stored in listOf("1080p", "", "  ", "Audio", "AUDIO_ONLY_V2")) {
            prefs.seed("download.default_quality", stored)
            assertEquals(stored, DefaultQualitySetting.BestCompatible, store().snapshot().defaultQuality)
        }
    }

    @Test
    fun wrongTypeStoredValuesOpenWithoutCrashingAndReadAsDefaults() {
        // Opening without a schema version writes it, which fires the change listener and
        // reads a snapshot: that path must tolerate wrong-typed values too.
        prefs.seed("download.max_concurrent", "three")
        prefs.seed("download.wifi_only", "yes")
        prefs.seed("playback.speed", "fast")
        prefs.seed("playback.remember_position", 1)
        prefs.seed("download.default_quality", 720)
        prefs.seed("appearance.theme", true)
        val store = store()
        assertEquals(AppSettingsSnapshot(), store.snapshot())
    }

    @Test
    fun wrongTypeSchemaVersionReadsAsCurrentAndUpdateRepairsStoredTypes() {
        prefs.seed("schema_version", "1")
        prefs.seed("download.max_concurrent", "three")
        val store = store()
        assertEquals(APP_SETTINGS_SCHEMA_VERSION, store.snapshot().schemaVersion)

        val next = store.update { wifiOnlyDownloads = false }

        assertEquals(AppSettingsDefaults.MaxConcurrentDownloads, prefs.rawValue("download.max_concurrent"))
        assertEquals(APP_SETTINGS_SCHEMA_VERSION, prefs.rawValue("schema_version"))
        assertEquals(next, store.snapshot())
    }

    @Test
    fun observeEmitsCurrentSnapshotImmediatelyAndOnUpdate() {
        val store = store()
        val seen = mutableListOf<AppSettingsSnapshot>()

        val subscription = store.observe { seen += it }
        assertEquals(listOf(AppSettingsSnapshot()), seen)

        val next = store.update { appearance = AppearanceSetting.Dark }

        assertTrue(seen.size > 1)
        assertEquals(next, seen.last())
        assertEquals(AppearanceSetting.Dark, seen.last().appearance)
        subscription.close()
    }

    @Test
    fun observeSeesExternalPreferenceChangesViaListener() {
        val store = store()
        val seen = mutableListOf<AppSettingsSnapshot>()
        store.observe { seen += it }
        seen.clear()

        prefs.edit().putString("appearance.theme", "Light").apply()

        assertEquals(1, seen.size)
        assertEquals(AppearanceSetting.Light, seen.single().appearance)
    }

    @Test
    fun closedSubscriptionStopsReceivingUpdates() {
        val store = store()
        val first = mutableListOf<AppSettingsSnapshot>()
        val second = mutableListOf<AppSettingsSnapshot>()
        val subscription = store.observe { first += it }
        store.observe { second += it }

        subscription.close()
        first.clear()
        second.clear()
        store.update { wifiOnlyDownloads = false }

        assertTrue(first.isEmpty())
        assertFalse(second.isEmpty())
    }

    @Test
    fun noOpUpdateDoesNotTriggerPreferenceListenerButStillNotifiesObserversOnce() {
        val store = store()
        store.update { appearance = AppearanceSetting.Dark }
        val seen = mutableListOf<AppSettingsSnapshot>()
        store.observe { seen += it }
        seen.clear()

        store.update { appearance = AppearanceSetting.Dark }

        assertEquals(1, seen.size)
    }

    @Test
    fun closeUnregistersListenerAndClearsObservers() {
        val store = store()
        val seen = mutableListOf<AppSettingsSnapshot>()
        store.observe { seen += it }
        assertEquals(1, prefs.registeredListenerCount)

        store.close()
        seen.clear()
        prefs.edit().putString("appearance.theme", "Dark").apply()
        store.update { wifiOnlyDownloads = false }

        assertEquals(0, prefs.registeredListenerCount)
        assertTrue(seen.isEmpty())
    }

    @Test
    fun registeredListenerIsTheOnlyOneAndSurvivesUpdates() {
        val store = store()
        store.update { libraryLayout = LibraryLayoutSetting.Grid }
        assertEquals(1, prefs.registeredListenerCount)
        assertNotNull(store.snapshot())
        assertSame(LibraryLayoutSetting.Grid, store.snapshot().libraryLayout)
    }

    @Test
    fun fakeEditorSemanticsMatchPlatformContract() {
        prefs.edit().putInt("a", 1).putString("b", "x").commit()
        assertTrue(prefs.contains("a"))
        assertEquals(1, prefs.commitCount)

        val changes = mutableListOf<String?>()
        prefs.registerOnSharedPreferenceChangeListener { _, key -> changes += key }

        prefs.edit().putInt("a", 1).apply() // unchanged value: no callback
        assertTrue(changes.isEmpty())

        prefs.edit().remove("b").apply()
        assertFalse(prefs.contains("b"))
        assertEquals(listOf<String?>("b"), changes)

        changes.clear()
        prefs.edit().clear().commit()
        assertEquals(listOf<String?>("a"), changes)
        assertTrue(prefs.all.isEmpty())
        assertEquals(9, prefs.getInt("a", 9))
    }
}
