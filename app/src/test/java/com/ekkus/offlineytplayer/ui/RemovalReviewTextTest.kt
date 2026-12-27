package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreAudioInventoryTrack
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreSubtitleInventoryTrack
import com.ekkus.offlineytplayer.playback.AudioTrackKey
import org.junit.Assert.assertEquals
import org.junit.Test

class RemovalReviewTextTest {
    private fun inventory(id: String, state: CoreAudioFileState, download: CoreDownloadState? = null) =
        CoreAudioInventoryTrack(id, id, id, state, 1_024, downloadState = download)

    private fun audio(id: String, state: CoreAudioFileState, bytes: Long? = 1_024) =
        LibraryAudioRow(AudioTrackKey.Extra(id), id, bytes, stored = true, saved = inventory(id, state))

    private fun subtitle(id: String, state: CoreAudioFileState) = LibrarySubtitleRow(
        id, id, 1_024, saved = CoreSubtitleInventoryTrack(id, id, id, fileState = state),
    )

    @Test
    fun severalRemovalsAreCountedAndSayWhatStays() {
        val saved = listOf(audio("fr", CoreAudioFileState.Present), audio("de", CoreAudioFileState.Present))
        assertEquals(
            "Remove these 2 languages from this phone? Frees ${DisplayFormat.bytes(2_048)}. The original audio stays.",
            libraryAudioRemovalHeading(saved),
        )
        assertEquals(
            "Remove these 2 languages from this phone? The original audio stays.",
            libraryAudioRemovalHeading(listOf(saved[0], audio("es", CoreAudioFileState.Present, bytes = null))),
        )
        assertEquals(
            "Remove these 2 languages from this video? Their files are already missing.",
            libraryAudioRemovalHeading(
                listOf(audio("fr", CoreAudioFileState.Missing), audio("de", CoreAudioFileState.Missing)),
            ),
        )
    }

    @Test
    fun subtitleHeadingsCountWhatIsRemoved() {
        val saved = subtitle("fr", CoreAudioFileState.Present)
        assertEquals(
            "Remove this subtitle track from this phone? The video stays.",
            librarySubtitleRemovalHeading(listOf(saved)),
        )
        assertEquals(
            "Remove these 2 subtitle tracks from this phone? The video stays.",
            librarySubtitleRemovalHeading(listOf(saved, subtitle("de", CoreAudioFileState.Damaged))),
        )
        assertEquals(
            "Remove this subtitle track from this video? Its file is already missing.",
            librarySubtitleRemovalHeading(listOf(subtitle("de", CoreAudioFileState.Missing))),
        )
    }

    @Test
    fun eachRemovedFileSaysWhatHappensToIt() {
        assertEquals(
            "Deleted from this phone. Frees ${DisplayFormat.bytes(1_024)}.",
            removalRowDetail(CoreAudioFileState.Present, saved = true, bytes = 1_024),
        )
        assertEquals("Deleted from this phone.", removalRowDetail(null, saved = true, bytes = null))
        assertEquals(
            "File is already missing. It is removed from this video.",
            removalRowDetail(CoreAudioFileState.Missing, saved = false, bytes = null),
        )
        assertEquals(
            "File is damaged. It is deleted from this phone.",
            removalRowDetail(CoreAudioFileState.Damaged, saved = false, bytes = 1_024),
        )
    }

    @Test
    fun eachRequiredReplacementSaysWhetherItIsSaved() {
        val required = listOf("fr", "de", "es", "it").map { AudioTarget(it, "name $it") }
        val replacement = AudioReplacement("item", AudioTarget("pt", "Portuguese"), required)
        val states = audioReplacementStates(
            replacement,
            listOf(
                inventory("fr", CoreAudioFileState.Present),
                inventory("de", CoreAudioFileState.Damaged),
                inventory("es", CoreAudioFileState.NotSaved, CoreDownloadState.QUEUED),
            ),
        )

        assertEquals(required, states.map { it.first })
        assertEquals(
            listOf(
                "Saved on this phone. It stays.",
                "Needs attention: its file is damaged.",
                "Not saved yet.",
                "Needs attention: it is not saved.",
            ),
            states.map { it.second },
        )
    }
}
