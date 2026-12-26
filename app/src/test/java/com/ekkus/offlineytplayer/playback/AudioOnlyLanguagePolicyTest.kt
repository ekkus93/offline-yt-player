package com.ekkus.offlineytplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** With no video the original audio is the primary file, and a language replaces that file. */
class AudioOnlyLanguagePolicyTest {
    private val asset = LocalPlaybackAsset(
        videoPath = "/lib/a/audio.m4a",
        title = "Talk",
        audioOnly = true,
        storedAudio = StoredAudioLanguages(
            originalLanguage = "en",
            extraTracks = listOf(LocalExtraAudioTrack("fr.1", "/lib/a/audio/fr.1.m4a", "fr")),
        ),
    )

    @Test
    fun theOriginalAndTheExtrasAreOfferedAndSwitchThePrimaryFile() {
        val entries = AudioLanguagePolicy.entries(asset)
        assertEquals(listOf("/lib/a/audio.m4a", "/lib/a/audio/fr.1.m4a"), entries.map { it.path })

        val playing = AudioLanguagePolicy.assetPlaying(asset, AudioTrackKey.Extra("fr.1"))
        assertEquals("/lib/a/audio/fr.1.m4a", playing.videoPath)
        assertNull(playing.audioPath)
        assertEquals(asset, AudioLanguagePolicy.assetPlaying(asset, AudioTrackKey.Original))

        val change = AudioLanguagePolicy.switchTo(asset, AudioTrackKey.Original, AudioTrackKey.Extra("fr.1"), 5_000, true)
        assertEquals("/lib/a/audio/fr.1.m4a", (change as AudioSwitch.Reload).asset.videoPath)
        assertEquals(5_000, change.asset.startPositionMs)
    }
}
