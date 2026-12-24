package com.ekkus.offlineytplayer.playback

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioLanguagePolicyTest {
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
                AudioLanguageEntry("original", "Korean", "/lib/a/audio.m4a", true),
                AudioLanguageEntry("en.4", "English", "/lib/a/en.4.m4a", false),
                AudioLanguageEntry("es.3", "Spanish", "/lib/a/es.3.m4a", false),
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
        assertEquals(listOf("zzzz", "Track 3"), entries(asset(unknown, undetermined)).drop(1).map { it.label })
    }

    @Test
    fun tracksSharingALanguageStayDistinguishable() {
        val first = LocalExtraAudioTrack("es.3", "/lib/a/es.3.m4a", "es")
        val second = LocalExtraAudioTrack("es.5", "/lib/a/es.5.m4a", "es")

        assertEquals(listOf("Korean", "Spanish 1", "Spanish 2"), entries(asset(first, second)).map { it.label })
        // Regional variants are told apart by their names, without numbers.
        val mexico = LocalExtraAudioTrack("es.6", "/lib/a/es.6.m4a", "es-MX")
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
            listOf(AudioLanguageEntry("original", "Korean", null, true)),
            entries(asset(english, audioPath = null)),
        )
    }

    @Test
    fun theOriginalIsTheDefaultAndReplacesAChoiceThatIsGone() {
        val list = entries(asset(english))

        assertEquals("original", AudioLanguagePolicy.resolveSelection(list, null))
        assertEquals("en.4", AudioLanguagePolicy.resolveSelection(list, "en.4"))
        assertEquals("original", AudioLanguagePolicy.resolveSelection(list, "es.3"))
    }

    @Test
    fun nextCyclesThroughEveryLanguageAndWraps() {
        val list = entries(asset(english, spanish))

        assertEquals("en.4", AudioLanguagePolicy.nextSelection(list, "original"))
        assertEquals("es.3", AudioLanguagePolicy.nextSelection(list, "en.4"))
        assertEquals("original", AudioLanguagePolicy.nextSelection(list, "es.3"))
        assertEquals("en.4", AudioLanguagePolicy.nextSelection(list, "removed"))
        assertEquals("original", AudioLanguagePolicy.nextSelection(entries(asset()), "original"))
        assertEquals("original", AudioLanguagePolicy.nextSelection(emptyList(), null))
    }

    @Test
    fun theSelectedLanguageReplacesTheMergedAudioFileOnly() {
        val asset = asset(english)

        val request = LocalPlaybackPolicy.playbackRequestFor(AudioLanguagePolicy.assetPlaying(asset, "en.4"))

        assertEquals("/lib/a/video.mp4", request.videoPath)
        assertEquals("/lib/a/en.4.m4a", request.audioPath)
        assertEquals(asset, AudioLanguagePolicy.assetPlaying(asset, null))
        assertEquals(asset, AudioLanguagePolicy.assetPlaying(asset, "gone"))
        assertNull(AudioLanguagePolicy.assetPlaying(asset(audioPath = null), "en.4").audioPath)
    }

    @Test
    fun switchingReloadsAtTheSamePositionAndPlayState() {
        val asset = asset(english)

        val paused = AudioLanguagePolicy.switchTo(asset, "original", "en.4", 41_500, playWhenReady = false)

        assertEquals(
            AudioSwitch.Reload("en.4", asset.copy(audioPath = english.path, startPositionMs = 41_500), play = false),
            paused,
        )
        val back = AudioLanguagePolicy.switchTo(asset, "en.4", "original", -3, playWhenReady = true)
        assertEquals(AudioSwitch.Reload("original", asset.copy(startPositionMs = 0), play = true), back)
    }

    @Test
    fun pickingWhatIsAlreadyPlayingDoesNothing() {
        val asset = asset(english)

        assertEquals(AudioSwitch.Keep, AudioLanguagePolicy.switchTo(asset, "en.4", "en.4", 10, true))
        assertEquals(AudioSwitch.Keep, AudioLanguagePolicy.switchTo(asset, "original", "gone", 10, true))
    }

    @Test
    fun removingThePlayingLanguageReloadsTheOriginal() {
        val afterRemoval = asset(spanish)

        val switch = AudioLanguagePolicy.switchTo(afterRemoval, "en.4", "en.4", 7_000, playWhenReady = true)

        assertEquals(
            AudioSwitch.Reload("original", afterRemoval.copy(startPositionMs = 7_000), play = true),
            switch,
        )
    }

    private fun remembering(trackId: String?, asset: LocalPlaybackAsset) =
        asset.copy(storedAudio = asset.storedAudio.copy(rememberedTrackId = trackId))

    private fun opening(asset: LocalPlaybackAsset) = AudioLanguagePolicy.openingEntry(asset, Locale.ENGLISH)

    @Test
    fun aVideoOpensWithTheRememberedLanguage() {
        assertEquals(
            AudioLanguageEntry("es.3", "Spanish", "/lib/a/es.3.m4a", false),
            opening(remembering("es.3", asset(english, spanish))),
        )
    }

    @Test
    fun aVideoOpensWithTheOriginalWhenNothingOrARemovedLanguageIsRemembered() {
        val original = AudioLanguageEntry("original", "Korean", "/lib/a/audio.m4a", true)

        assertEquals(original, opening(asset(english)))
        assertEquals(original, opening(remembering("es.3", asset(english))))
        assertEquals(original, opening(remembering("es.3", asset())))
    }

    @Test(expected = IllegalArgumentException::class)
    fun remoteExtraAudioIsRejected() {
        LocalPlaybackPolicy.validate(asset(english.copy(path = "https://example.invalid/en.m4a")))
    }
}
