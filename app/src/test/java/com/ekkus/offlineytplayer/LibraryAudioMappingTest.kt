package com.ekkus.offlineytplayer

import com.ekkus.offlineytplayer.coregateway.CoreLibraryPlaybackAsset
import com.ekkus.offlineytplayer.coregateway.CoreLibraryPlaybackAudioTrack
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryAudioMappingTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun record(vararg tracks: CoreLibraryPlaybackAudioTrack, playable: Boolean = true) =
        CoreLibraryPlaybackAsset(
            itemId = "one",
            videoRelativePath = "items/one/video.mp4",
            audioRelativePath = "items/one/audio.m4a",
            playable = playable,
            unavailableReason = null,
            extraAudioTracks = tracks.toList(),
            audioLanguage = "ko",
            audioDisplayName = "Korean",
        )

    private fun file(root: File, path: String) = File(root, path).apply {
        parentFile!!.mkdirs()
        writeText("x")
    }

    @Test
    fun extraFilesResolveInsideTheLibraryRoot() {
        val root = folder.newFolder("library")
        val english = file(root, "items/one/audio/en.4.m4a")

        val stored = record(CoreLibraryPlaybackAudioTrack("items/one/audio/en.4.m4a", "en", "en.4", "English"))
            .storedAudioLanguages(root)

        assertEquals(
            StoredAudioLanguages("ko", "Korean", listOf(LocalExtraAudioTrack("en.4", english.canonicalPath, "en", "English"))),
            stored,
        )
    }

    @Test
    fun missingAndEscapingExtraFilesAreDroppedAndTheRestKept() {
        val root = folder.newFolder("library")
        file(root, "items/one/audio/es.3.m4a")
        val outside = folder.newFile("outside.m4a")

        val stored = record(
            CoreLibraryPlaybackAudioTrack("items/one/audio/gone.m4a", "en", "en.4"),
            CoreLibraryPlaybackAudioTrack("../outside.m4a", "fr", "fr.1"),
            CoreLibraryPlaybackAudioTrack(outside.absolutePath, "de", "de.1"),
            CoreLibraryPlaybackAudioTrack("items/one/audio/es.3.m4a", "es", "es.3"),
        ).storedAudioLanguages(root)

        assertEquals(listOf("es.3"), stored.extraTracks.map { it.trackId })
    }

    @Test
    fun theRememberedLanguageIsCarriedToTheStoredLanguages() {
        val root = folder.newFolder("library")

        val stored = record().copy(selectedAudioTrackId = "en.4").storedAudioLanguages(root)

        assertEquals("en.4", stored.rememberedTrackId)
    }

    @Test
    fun anUnplayableItemCarriesNoLanguages() {
        assertEquals(StoredAudioLanguages(), record(playable = false).storedAudioLanguages(folder.root))
    }
}
