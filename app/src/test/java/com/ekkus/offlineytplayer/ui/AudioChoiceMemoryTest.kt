package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.AppAudioSelectionGateway
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.playback.AudioTrackKey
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

    private val french = AudioTrackKey.Extra("fr.4")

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

        assertTrue(saveAudioChoice({ openedPath = it; gateway }, "db.sqlite", "item-1", french))

        assertEquals("db.sqlite", openedPath)
        assertEquals(listOf<Pair<String, String?>>("item-1" to "fr.4"), gateway.saved)
        assertTrue(gateway.closed)
    }

    @Test
    fun aFailedSaveIsReportedAsNotStoredWithoutThrowing() {
        val refused = Gateway { CoreGatewayResult(false, CoreGatewayError("PERSISTENCE", "disk full", false)) }
        val throwing = Gateway { error("native failure") }

        assertFalse(saveAudioChoice({ refused }, "db", "item-1", french))
        assertFalse(saveAudioChoice({ throwing }, "db", "item-1", french))
        assertFalse(saveAudioChoice({ error("cannot open") }, "db", "item-1", french))
        assertTrue(throwing.closed)
    }

    @Test
    fun aSavedChoiceIsAppliedWhenTheVideoIsOpened() {
        assertEquals("fr.4", asset.withSavedAudioChoice(mapOf("item-1" to french)).storedAudio.rememberedTrackId)
        val remembering = asset.copy(storedAudio = stored.copy(rememberedTrackId = "fr.4"))
        assertEquals(null, remembering.withSavedAudioChoice(mapOf("item-1" to AudioTrackKey.Original)).storedAudio.rememberedTrackId)
        assertSame(asset, asset.withSavedAudioChoice(mapOf("other" to french)))
    }

    @Test
    fun anExtraCalledOriginalIsSavedAndReopenedAsThatTrack() {
        val named = AudioTrackKey.Extra("original")
        val gateway = Gateway { CoreGatewayResult(true, null) }

        assertTrue(saveAudioChoice({ gateway }, "db", "item-1", named))
        assertTrue(saveAudioChoice({ gateway }, "db", "item-1", AudioTrackKey.Original))

        assertEquals(listOf("item-1" to "original", "item-1" to null), gateway.saved)
        assertEquals("original", asset.withSavedAudioChoice(mapOf("item-1" to named)).storedAudio.rememberedTrackId)
        // Held until the Library reports the track, not merely "no choice".
        assertEquals(mapOf("item-1" to named), unreportedAudioChoices(mapOf("item-1" to named), listOf(row(null))))
        // The saved state is written into the instance Bundle.
        val bytes = java.io.ByteArrayOutputStream()
        java.io.ObjectOutputStream(bytes).use { it.writeObject(HashMap(mapOf("a" to named, "b" to AudioTrackKey.Original))) }
        val restored = java.io.ObjectInputStream(bytes.toByteArray().inputStream()).use { it.readObject() }
        assertEquals(mapOf("a" to named, "b" to AudioTrackKey.Original), restored)
    }

    @Test
    fun aSavedChoiceIsHeldOnlyUntilTheLibraryReportsIt() {
        val saved = mapOf<String, AudioTrackKey>("item-1" to french)

        assertEquals(saved, unreportedAudioChoices(saved, listOf(row(null))))
        // A search can hide the row; that says nothing about what is stored.
        assertEquals(saved, unreportedAudioChoices(saved, emptyList()))
        assertEquals(emptyMap<String, AudioTrackKey>(), unreportedAudioChoices(saved, listOf(row("fr.4"))))
        assertEquals(emptyMap<String, AudioTrackKey>(), unreportedAudioChoices(mapOf("item-1" to AudioTrackKey.Original), listOf(row(null))))
    }
}
