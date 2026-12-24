package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.AppAudioSelectionGateway
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioChoiceMemoryTest {
    private val stored = StoredAudioLanguages(extraTracks = listOf(LocalExtraAudioTrack("fr.4", "/lib/fr.m4a", "fr")))
    private val asset = LocalPlaybackAsset("/lib/v.mp4", "/lib/a.m4a", "Harbor", itemId = "item-1", storedAudio = stored)

    private fun row(remembered: String?) =
        LibraryRowModel("item-1", "Harbor", "720p", storedAudio = stored.copy(rememberedTrackId = remembered))

    private class Gateway(private val result: () -> CoreGatewayResult<Boolean>) : AppAudioSelectionGateway {
        val saved = mutableListOf<Pair<String, String?>>()
        var closed = false

        override fun saveSelectedAudioTrack(itemId: String, trackId: String?): CoreGatewayResult<Boolean> {
            saved += itemId to trackId
            return result()
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun aSaveForwardsTheChoiceAndClosesTheGateway() {
        val gateway = Gateway { CoreGatewayResult(true, null) }
        var openedPath: String? = null

        assertTrue(saveAudioChoice({ openedPath = it; gateway }, "db.sqlite", "item-1", "fr.4"))

        assertEquals("db.sqlite", openedPath)
        assertEquals(listOf<Pair<String, String?>>("item-1" to "fr.4"), gateway.saved)
        assertTrue(gateway.closed)
    }

    @Test
    fun aFailedSaveIsReportedAsNotStoredWithoutThrowing() {
        val refused = Gateway { CoreGatewayResult(false, CoreGatewayError("PERSISTENCE", "disk full", false)) }
        val throwing = Gateway { error("native failure") }

        assertFalse(saveAudioChoice({ refused }, "db", "item-1", "fr.4"))
        assertFalse(saveAudioChoice({ throwing }, "db", "item-1", "fr.4"))
        assertFalse(saveAudioChoice({ error("cannot open") }, "db", "item-1", "fr.4"))
        assertTrue(throwing.closed)
    }

    @Test
    fun aSavedChoiceIsAppliedWhenTheVideoIsOpened() {
        assertEquals("fr.4", asset.withSavedAudioChoice(mapOf("item-1" to "fr.4")).storedAudio.rememberedTrackId)
        val remembering = asset.copy(storedAudio = stored.copy(rememberedTrackId = "fr.4"))
        assertEquals(null, remembering.withSavedAudioChoice(mapOf("item-1" to "original")).storedAudio.rememberedTrackId)
        assertSame(asset, asset.withSavedAudioChoice(mapOf("other" to "fr.4")))
    }

    @Test
    fun aSavedChoiceIsHeldOnlyUntilTheLibraryReportsIt() {
        val saved = mapOf("item-1" to "fr.4")

        assertEquals(saved, unreportedAudioChoices(saved, listOf(row(null))))
        // A search can hide the row; that says nothing about what is stored.
        assertEquals(saved, unreportedAudioChoices(saved, emptyList()))
        assertEquals(emptyMap<String, String>(), unreportedAudioChoices(saved, listOf(row("fr.4"))))
        assertEquals(emptyMap<String, String>(), unreportedAudioChoices(mapOf("item-1" to "original"), listOf(row(null))))
    }
}
