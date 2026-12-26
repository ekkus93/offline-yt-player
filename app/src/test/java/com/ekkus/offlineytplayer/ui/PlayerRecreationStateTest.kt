package com.ekkus.offlineytplayer.ui

import androidx.compose.runtime.saveable.SaverScope
import com.ekkus.offlineytplayer.playback.LocalAudioTrack
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.LocalSubtitleTrack
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Emulator 2026-12-15: switching dark mode recreated the Activity and closed the player. */
class PlayerRecreationStateTest {
    private val scope = object : SaverScope {
        override fun canBeSaved(value: Any) = true
    }

    private fun roundTrip(asset: LocalPlaybackAsset?): LocalPlaybackAsset? {
        val saved = with(LocalPlaybackAssetSaver) { scope.save(asset) }
        return saved?.let { LocalPlaybackAssetSaver.restore(it) }
    }

    @Test
    fun theOpenVideoSurvivesSaveAndRestoreWithEveryField() {
        val asset = LocalPlaybackAsset(
            videoPath = "/data/user/0/app/files/library/a/video.mp4",
            audioPath = "/data/user/0/app/files/library/a/audio.m4a",
            title = "Harbor Sunrise",
            startPositionMs = 29_000,
            subtitleTracks = listOf(
                LocalSubtitleTrack("/lib/a/en.vtt", "en", "English", "text/vtt"),
                LocalSubtitleTrack("/lib/a/fr.vtt", "fr", null, "text/vtt"),
            ),
            audioTracks = listOf(LocalAudioTrack("/lib/a/main.m4a", "en", "Main"), LocalAudioTrack("/lib/a/alt.m4a")),
            itemId = "http://127.0.0.1:8770/Harbor_Sunrise.mp4",
            storedAudio = StoredAudioLanguages(
                originalLanguage = "ko",
                originalDisplayName = "Korean",
                extraTracks = listOf(
                    LocalExtraAudioTrack("en.4", "/lib/a/en.4.m4a", "en", "English"),
                    LocalExtraAudioTrack("es.3", "/lib/a/es.3.m4a", "es"),
                ),
                rememberedTrackId = "es.3",
            ),
        )
        assertEquals(asset, roundTrip(asset))
    }

    @Test
    fun stateSavedBeforeStoredLanguagesStillRestores() {
        val saved = listOf<Any?>(
            "/lib/d/video.mp4",
            "/lib/d/audio.m4a",
            "Night Market",
            5_000L,
            "item-d",
            ArrayList(listOf("/lib/d/en.vtt", "en", null, "text/vtt")),
            ArrayList<String?>(),
        )

        assertEquals(
            LocalPlaybackAsset(
                videoPath = "/lib/d/video.mp4",
                audioPath = "/lib/d/audio.m4a",
                title = "Night Market",
                startPositionMs = 5_000,
                itemId = "item-d",
                subtitleTracks = listOf(LocalSubtitleTrack("/lib/d/en.vtt", "en", null, "text/vtt")),
            ),
            LocalPlaybackAssetSaver.restore(saved),
        )
    }

    @Test
    fun stateSavedBeforeTheRememberedLanguageStillRestores() {
        val saved = listOf<Any?>(
            "/lib/e/video.mp4",
            "/lib/e/audio.m4a",
            "Snowfall",
            0L,
            "item-e",
            ArrayList<String?>(),
            ArrayList<String?>(),
            "ko",
            "Korean",
            ArrayList(listOf("en.4", "/lib/e/en.4.m4a", "en", "English")),
        )

        assertEquals(
            StoredAudioLanguages("ko", "Korean", listOf(LocalExtraAudioTrack("en.4", "/lib/e/en.4.m4a", "en", "English"))),
            LocalPlaybackAssetSaver.restore(saved)!!.storedAudio,
        )
    }

    @Test
    fun aMinimalVideoAndNoVideoBothRestore() {
        val minimal = LocalPlaybackAsset(videoPath = "/lib/b/video.mp4", title = "Ocean Waves")
        assertEquals(minimal, roundTrip(minimal))
        assertNull(roundTrip(null))
    }

    @Test
    fun theSavedFormOnlyUsesBundleTypes() {
        val asset = LocalPlaybackAsset(
            videoPath = "/lib/c/video.mp4",
            title = "City Lights",
            subtitleTracks = listOf(LocalSubtitleTrack("/lib/c/en.vtt", "en", null, "text/vtt")),
            storedAudio = StoredAudioLanguages(extraTracks = listOf(LocalExtraAudioTrack("es.3", "/lib/c/es.m4a", "es"))),
        )
        val saved = with(LocalPlaybackAssetSaver) { scope.save(asset) } as List<*>
        fun bundleable(value: Any?): Boolean = when (value) {
            null, is String, is Long -> true
            is ArrayList<*> -> value.all(::bundleable)
            else -> false
        }
        assertTrue(saved.toString(), saved.all(::bundleable))
    }

    @Test
    fun aFirstOpenStartsAtTheAssetAndARestoredScreenResumesWhereItWas() {
        assertEquals(PlayerResumePolicy.Resume(29_000, play = true), PlayerResumePolicy.resumeFor(false, 0, false, 29_000))
        assertEquals(PlayerResumePolicy.Resume(41_500, play = true), PlayerResumePolicy.resumeFor(true, 41_500, true, 29_000))
        // Paused before the recreation: stays paused.
        assertEquals(PlayerResumePolicy.Resume(41_500, play = false), PlayerResumePolicy.resumeFor(true, 41_500, false, 29_000))
        assertEquals(PlayerResumePolicy.Resume(0, play = false), PlayerResumePolicy.resumeFor(true, -5, false, 29_000))
    }

    @Test
    fun anAudioOnlyVideoIsStillAudioOnlyAfterRecreation() {
        val asset = LocalPlaybackAsset(videoPath = "/lib/a/audio.m4a", title = "Talk", audioOnly = true)
        val saved = with(LocalPlaybackAssetSaver) { scope.save(asset) }!!
        assertEquals(asset, LocalPlaybackAssetSaver.restore(saved))
    }
}
