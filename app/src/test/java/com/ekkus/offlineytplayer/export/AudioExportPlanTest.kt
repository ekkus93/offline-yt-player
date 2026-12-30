package com.ekkus.offlineytplayer.export

import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioExportPlanTest {

    private fun asset(
        videoPath: String = "/library/video.mp4",
        audioPath: String? = null,
        storedAudio: StoredAudioLanguages = StoredAudioLanguages(),
        audioOnly: Boolean = false,
    ) = LocalPlaybackAsset(
        videoPath = videoPath,
        audioPath = audioPath,
        title = "Test",
        storedAudio = storedAudio,
        audioOnly = audioOnly,
    )

    @Test
    fun combinedVideoOffersMp3Only() {
        assertEquals(
            AudioExportOffer.Mp3Only(AudioExportTarget.AudioInsideVideo("/library/video.mp4")),
            AudioExportPlan.offerFor(asset()),
        )
    }

    @Test
    fun separateAudioOffersBothFormats() {
        assertEquals(
            AudioExportOffer.Mp3AndOriginal(AudioExportTarget.StandaloneFile("/library/audio.m4a")),
            AudioExportPlan.offerFor(asset(audioPath = "/library/audio.m4a")),
        )
    }

    @Test
    fun audioOnlyItemUsesItsOwnFile() {
        assertEquals(
            AudioExportOffer.Mp3AndOriginal(AudioExportTarget.StandaloneFile("/library/audio.webm")),
            AudioExportPlan.offerFor(asset(videoPath = "/library/audio.webm", audioOnly = true)),
        )
    }

    @Test
    fun rememberedLanguageExportsItsOwnTrack() {
        val stored = StoredAudioLanguages(
            extraTracks = listOf(
                LocalExtraAudioTrack("track-original", "/library/original.m4a", "en", "English"),
                LocalExtraAudioTrack("track-fr", "/library/fr.m4a", "fr", "French"),
            ),
            rememberedTrackId = "track-fr",
        )
        assertEquals(
            AudioExportOffer.Mp3AndOriginal(AudioExportTarget.StandaloneFile("/library/fr.m4a")),
            AudioExportPlan.offerFor(asset(audioPath = "/library/original.m4a", storedAudio = stored)),
        )
    }

    @Test
    fun missingRememberedLanguageIsUnavailable() {
        val offer = AudioExportPlan.offerFor(asset(storedAudio = StoredAudioLanguages(rememberedTrackId = "gone")))
        assertTrue(offer is AudioExportOffer.Unavailable)
    }

    @Test
    fun fileNamesAreSafeAndSuffixed() {
        assertEquals("My video.mp3", exportFileName("My video", "mp3"))
        assertEquals("a b c.m4a", exportFileName("a///b:*?\"<>|c", "m4a"))
        assertEquals("audio.mp3", exportFileName("   ", "mp3"))
        assertEquals("Title.mp3", exportFileName("Title...", "mp3"))
        assertTrue(exportFileName("x".repeat(200), "mp3").length <= 124)
    }

    @Test
    fun originalExtensionAndPickerMimeType() {
        assertEquals("webm", originalExportExtension("/library/audio.webm"))
        assertEquals("webm", originalExportExtension("/library/audio.WEBM"))
        assertEquals("m4a", originalExportExtension("/library/no-extension"))
        assertEquals("m4a", originalExportExtension("/library/audio.exe"))
        assertEquals("audio/mpeg", exportMimeType("mp3"))
        assertEquals("audio/mp4", exportMimeType("m4a"))
        assertEquals("audio/webm", exportMimeType("webm"))
        assertEquals("application/octet-stream", exportMimeType("xyz"))
    }
}