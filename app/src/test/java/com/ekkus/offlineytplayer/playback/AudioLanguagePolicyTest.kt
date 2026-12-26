package com.ekkus.offlineytplayer.playback

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AudioLanguagePolicyTest {
    private val Original = AudioTrackKey.Original

    private fun extra(trackId: String) = AudioTrackKey.Extra(trackId)

    // The naming memory is process-wide; each test starts without one.
    @Before
    fun forgetNames() {
        AudioTrackNames.memory = InMemoryAudioNameMemory()
    }

    private val english = LocalExtraAudioTrack("en.4", "/lib/a/en.4.m4a", "en", "English")
    private val spanish = LocalExtraAudioTrack("es.3", "/lib/a/es.3.m4a", "es")

    private fun asset(
        vararg extras: LocalExtraAudioTrack,
        audioPath: String? = "/lib/a/audio.m4a",
        language: String? = "ko",
        name: String? = "Korean",
    ) = LocalPlaybackAsset(
        videoPath = "/lib/a/video.mp4",
        audioPath = audioPath,
        title = "Fixture",
        itemId = "item-a",
        storedAudio = StoredAudioLanguages(language, name, extras.toList()),
    )

    private fun entries(asset: LocalPlaybackAsset) = AudioLanguagePolicy.entries(asset, Locale.ENGLISH)

    @Test
    fun theOriginalComesFirstAndExtrasKeepStoredOrder() {
        assertEquals(
            listOf(
                AudioLanguageEntry(Original, "Korean", "/lib/a/audio.m4a"),
                AudioLanguageEntry(extra("en.4"), "English", "/lib/a/en.4.m4a"),
                AudioLanguageEntry(extra("es.3"), "Spanish", "/lib/a/es.3.m4a"),
            ),
            entries(asset(english, spanish)),
        )
    }

    @Test
    fun anItemWithoutExtrasHasOneEntryAndNothingToSwitch() {
        val only = entries(asset())

        assertEquals(1, only.size)
        assertFalse(AudioLanguagePolicy.canSwitch(only))
        assertTrue(AudioLanguagePolicy.canSwitch(entries(asset(english))))
    }

    @Test
    fun aStoredNameWinsAndOtherwiseTheLanguageIsNamedForTheDevice() {
        val named = LocalExtraAudioTrack("fr.1", "/lib/a/fr.m4a", "fr", "French (dubbed)")

        assertEquals("French (dubbed)", entries(asset(named))[1].label)
        assertEquals("Spanisch", AudioLanguagePolicy.entries(asset(spanish), Locale.GERMAN)[1].label)
        assertEquals("Korean", entries(asset(language = "ko", name = " "))[0].label)
    }

    @Test
    fun missingLanguagesFallBackToPlainWordsAndUnknownCodesToTheCode() {
        assertEquals("Original", entries(asset(language = null, name = null))[0].label)
        assertEquals("Original", entries(asset(language = "und", name = null))[0].label)

        val unknown = LocalExtraAudioTrack("x.1", "/lib/a/x.m4a", "zzzz")
        val undetermined = LocalExtraAudioTrack("y.1", "/lib/a/y.m4a", "und")
        assertEquals(listOf("zzzz", "Track y.1"), entries(asset(unknown, undetermined)).drop(1).map { it.label })
    }

    @Test
    fun tracksSharingALanguageStayDistinguishable() {
        val first = LocalExtraAudioTrack("es.3", "/lib/a/es.3.m4a", "es")
        val second = LocalExtraAudioTrack("es.5", "/lib/a/es.5.m4a", "es")

        assertEquals(listOf("Korean", "Spanish (track es.3)", "Spanish (track es.5)"), entries(asset(first, second)).map { it.label })
        // Regional variants are told apart by their names, with nothing added.
        val mexico = LocalExtraAudioTrack("es.6", "/lib/a/es.6.m4a", "es-MX")
        AudioTrackNames.memory = InMemoryAudioNameMemory()
        assertEquals(listOf("Spanish", "Spanish (Mexico)"), entries(asset(first, mexico)).drop(1).map { it.label })
    }

    @Test
    fun providerNamesAreRedacted() {
        val hostile = LocalExtraAudioTrack("x.1", "/lib/a/x.m4a", "en", "Authorization: Bearer PRIVATE-TOKEN")

        assertFalse(entries(asset(hostile))[1].label.contains("PRIVATE-TOKEN"))
    }

    @Test
    fun aVideoThatCarriesItsOwnAudioOffersOnlyTheOriginal() {
        assertEquals(
            listOf(AudioLanguageEntry(Original, "Korean", null)),
            entries(asset(english, audioPath = null)),
        )
    }

    @Test
    fun theOriginalIsTheDefaultAndReplacesAChoiceThatIsGone() {
        val list = entries(asset(english))

        assertEquals(Original, AudioLanguagePolicy.resolveSelection(list, null))
        assertEquals(extra("en.4"), AudioLanguagePolicy.resolveSelection(list, extra("en.4")))
        assertEquals(Original, AudioLanguagePolicy.resolveSelection(list, extra("es.3")))
    }

    @Test
    fun nextCyclesThroughEveryLanguageAndWraps() {
        val list = entries(asset(english, spanish))

        assertEquals(extra("en.4"), AudioLanguagePolicy.nextSelection(list, Original))
        assertEquals(extra("es.3"), AudioLanguagePolicy.nextSelection(list, extra("en.4")))
        assertEquals(Original, AudioLanguagePolicy.nextSelection(list, extra("es.3")))
        assertEquals(extra("en.4"), AudioLanguagePolicy.nextSelection(list, extra("removed")))
        assertEquals(Original, AudioLanguagePolicy.nextSelection(entries(asset()), Original))
        assertEquals(Original, AudioLanguagePolicy.nextSelection(emptyList(), null))
    }

    @Test
    fun theSelectedLanguageReplacesTheMergedAudioFileOnly() {
        val asset = asset(english)

        val request = LocalPlaybackPolicy.playbackRequestFor(AudioLanguagePolicy.assetPlaying(asset, extra("en.4")))

        assertEquals("/lib/a/video.mp4", request.videoPath)
        assertEquals("/lib/a/en.4.m4a", request.audioPath)
        assertEquals(asset, AudioLanguagePolicy.assetPlaying(asset, null))
        assertEquals(asset, AudioLanguagePolicy.assetPlaying(asset, extra("gone")))
        assertNull(AudioLanguagePolicy.assetPlaying(asset(audioPath = null), extra("en.4")).audioPath)
    }

    @Test
    fun switchingToAFileThatIsNotLoadedReloadsAtTheSamePositionAndPlayState() {
        val asset = asset(english)

        val paused = AudioLanguagePolicy.switchTo(asset, Original, extra("en.4"), 41_500, playWhenReady = false)

        assertEquals(
            AudioSwitch.Reload(extra("en.4"), asset.copy(audioPath = english.path, startPositionMs = 41_500), play = false),
            paused,
        )
        val back = AudioLanguagePolicy.switchTo(asset, extra("en.4"), Original, -3, playWhenReady = true)
        assertEquals(AudioSwitch.Reload(Original, asset.copy(startPositionMs = 0), play = true), back)
    }

    @Test
    fun pickingWhatIsAlreadyPlayingDoesNothing() {
        val asset = asset(english)

        assertEquals(AudioSwitch.Keep, AudioLanguagePolicy.switchTo(asset, extra("en.4"), extra("en.4"), 10, true))
        assertEquals(AudioSwitch.Keep, AudioLanguagePolicy.switchTo(asset, Original, extra("gone"), 10, true))
    }

    @Test
    fun aLoadedLanguageIsSelectedWithoutReloading() {
        val asset = asset(english, spanish)
        val loaded = listOf(Original, extra("en.4"))

        assertEquals(
            AudioSwitch.Select(extra("en.4")),
            AudioLanguagePolicy.switchTo(asset, Original, extra("en.4"), 41_500, playWhenReady = true, loaded = loaded),
        )
        assertEquals(
            AudioSwitch.Keep,
            AudioLanguagePolicy.switchTo(asset, extra("en.4"), extra("en.4"), 10, true, loaded = loaded),
        )
        // A language whose file was left out of the merged source still needs a reload.
        assertEquals(
            AudioSwitch.Reload(extra("es.3"), asset.copy(audioPath = spanish.path, startPositionMs = 10), play = false),
            AudioLanguagePolicy.switchTo(asset, extra("en.4"), extra("es.3"), 10, false, loaded = loaded),
        )
    }

    @Test
    fun upToEightAudioFilesAreLoadedTogether() {
        fun extras(count: Int) = Array(count) { LocalExtraAudioTrack("x.$it", "/lib/a/x$it.m4a", "en") }

        assertEquals(2, AudioLanguagePolicy.loadedTogether(entries(asset(english))).size)
        assertEquals(8, AudioLanguagePolicy.loadedTogether(entries(asset(*extras(7)))).size)
        assertEquals(emptyList<AudioLanguageEntry>(), AudioLanguagePolicy.loadedTogether(entries(asset(*extras(8)))))
        // One file needs no merging, and two entries cannot share a file.
        assertEquals(emptyList<AudioLanguageEntry>(), AudioLanguagePolicy.loadedTogether(entries(asset())))
        val twin = LocalExtraAudioTrack("es.9", english.path, "es")
        assertEquals(emptyList<AudioLanguageEntry>(), AudioLanguagePolicy.loadedTogether(entries(asset(english, twin))))
    }

    @Test
    fun removingThePlayingLanguageReloadsTheOriginal() {
        val afterRemoval = asset(spanish)

        val switch = AudioLanguagePolicy.switchTo(afterRemoval, extra("en.4"), extra("en.4"), 7_000, playWhenReady = true)

        assertEquals(
            AudioSwitch.Reload(Original, afterRemoval.copy(startPositionMs = 7_000), play = true),
            switch,
        )
    }

    private fun remembering(trackId: String?, asset: LocalPlaybackAsset) =
        asset.copy(storedAudio = asset.storedAudio.copy(rememberedTrackId = trackId))

    private fun opening(asset: LocalPlaybackAsset) = AudioLanguagePolicy.openingEntry(asset, Locale.ENGLISH)

    @Test
    fun aVideoOpensWithTheRememberedLanguage() {
        assertEquals(
            AudioLanguageEntry(extra("es.3"), "Spanish", "/lib/a/es.3.m4a"),
            opening(remembering("es.3", asset(english, spanish))),
        )
    }

    @Test
    fun aVideoOpensWithTheOriginalWhenNothingOrARemovedLanguageIsRemembered() {
        val original = AudioLanguageEntry(Original, "Korean", "/lib/a/audio.m4a")

        assertEquals(original, opening(asset(english)))
        assertEquals(original, opening(remembering("es.3", asset(english))))
        assertEquals(original, opening(remembering("es.3", asset())))
    }

    @Test
    fun extrasWithTheIdsTheScreensUsedToReserveAreOrdinaryTracks() {
        val original = LocalExtraAudioTrack("original", "/lib/a/o.m4a", "fr", "French")
        val note = LocalExtraAudioTrack("library-audio-note", "/lib/a/n.m4a", "de", "German")
        val asset = asset(original, note)
        val list = entries(asset)

        assertEquals(listOf(Original, extra("original"), extra("library-audio-note")), list.map { it.id })
        assertEquals(listOf(true, false, false), list.map { it.isOriginal })
        assertEquals(extra("original"), AudioLanguagePolicy.nextSelection(list, Original))
        assertEquals("/lib/a/o.m4a", AudioLanguagePolicy.assetPlaying(asset, extra("original")).audioPath)
        assertEquals("/lib/a/audio.m4a", AudioLanguagePolicy.assetPlaying(asset, Original).audioPath)
        // A stored "original" is that extra track; only a missing value is the original.
        assertEquals("/lib/a/o.m4a", opening(remembering("original", asset)).path)
        assertEquals("/lib/a/audio.m4a", opening(remembering(null, asset)).path)
        assertEquals(
            AudioSwitch.Reload(Original, asset.copy(startPositionMs = 5), play = true),
            AudioLanguagePolicy.switchTo(asset, extra("original"), Original, 5, playWhenReady = true),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun remoteExtraAudioIsRejected() {
        LocalPlaybackPolicy.validate(asset(english.copy(path = "https://example.invalid/en.m4a")))
    }
}
