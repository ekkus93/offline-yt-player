package com.ekkus.offlineytplayer.playback

import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import java.util.Locale

/** One choice in the Audio control or the Audio languages page. */
internal data class AudioLanguageEntry(
    /** The track id, or [AudioLanguagePolicy.OriginalId] for the original. */
    val id: String,
    val label: String,
    /** The separate audio file to play; null when the original is inside the video file. */
    val path: String?,
    val isOriginal: Boolean,
)

/** What the Player has to do when the viewer picks an audio language while watching. */
internal sealed interface AudioSwitch {
    data object Keep : AudioSwitch

    /**
     * Replace the media item with one built from [asset], seek to its start position, and
     * resume only if [play]. [asset] has the chosen file as its audio, so it must only be
     * handed to the player, never used to list languages again.
     */
    data class Reload(val selectedId: String, val asset: LocalPlaybackAsset, val play: Boolean) : AudioSwitch
}

internal object AudioLanguagePolicy {
    /** Fixed, so a remembered choice of the original survives a change of its track id. */
    const val OriginalId = "original"

    private const val UnnamedOriginalLabel = "Original"

    /**
     * The original first, then the extra languages in stored order. Extras are offered only
     * when the original is a separate file: otherwise the video file carries its own audio,
     * and merging a second file would not replace it.
     */
    fun entries(asset: LocalPlaybackAsset, locale: Locale = Locale.getDefault()): List<AudioLanguageEntry> {
        val stored = asset.storedAudio
        val original = AudioLanguageEntry(
            id = OriginalId,
            label = label(stored.originalDisplayName, stored.originalLanguage, UnnamedOriginalLabel, locale),
            path = asset.audioPath,
            isOriginal = true,
        )
        if (asset.audioPath == null) return listOf(original)
        val extras = stored.extraTracks
            .filter { it.trackId.isNotBlank() && it.trackId != OriginalId }
            .distinctBy { it.trackId }
            .mapIndexed { index, track ->
                AudioLanguageEntry(
                    id = track.trackId,
                    label = label(track.displayName, track.language, "Track ${index + 2}", locale),
                    path = track.path,
                    isOriginal = false,
                )
            }
        return numberRepeatedLabels(listOf(original) + extras)
    }

    fun canSwitch(entries: List<AudioLanguageEntry>): Boolean = entries.size > 1

    /** The original by default, and whenever the remembered language is no longer stored. */
    fun resolveSelection(entries: List<AudioLanguageEntry>, rememberedId: String?): String =
        rememberedId?.takeIf { id -> entries.any { it.id == id } } ?: OriginalId

    /** The entry to play when the video opens: the remembered language if it is still stored. */
    fun openingEntry(asset: LocalPlaybackAsset, locale: Locale = Locale.getDefault()): AudioLanguageEntry {
        val entries = entries(asset, locale)
        val id = resolveSelection(entries, asset.storedAudio.rememberedTrackId)
        return entries.first { it.id == id }
    }

    /** The Audio control cycles every language and wraps; audio is never off. */
    fun nextSelection(entries: List<AudioLanguageEntry>, currentId: String?): String {
        if (entries.isEmpty()) return OriginalId
        val current = resolveSelection(entries, currentId)
        val index = entries.indexOfFirst { it.id == current }
        return entries[(index + 1) % entries.size].id
    }

    /** [asset] as the player should prepare it with the selected language. */
    fun assetPlaying(asset: LocalPlaybackAsset, selectedId: String?): LocalPlaybackAsset {
        val entries = entries(asset)
        val id = resolveSelection(entries, selectedId)
        return asset.copy(audioPath = entries.first { it.id == id }.path)
    }

    /**
     * [playingId] is what the player was last given. It is compared as it is, so removing the
     * language that is playing reloads with the original.
     */
    fun switchTo(
        asset: LocalPlaybackAsset,
        playingId: String,
        requestedId: String,
        positionMs: Long,
        playWhenReady: Boolean,
    ): AudioSwitch {
        val selected = resolveSelection(entries(asset), requestedId)
        if (selected == playingId) return AudioSwitch.Keep
        return AudioSwitch.Reload(
            selectedId = selected,
            asset = assetPlaying(asset, selected).copy(startPositionMs = positionMs.coerceAtLeast(0L)),
            play = playWhenReady,
        )
    }

    /** The source's name, else the language's name on this device, else the code itself. */
    private fun label(displayName: String?, language: String?, fallback: String, locale: Locale): String {
        val code = language?.trim()?.takeIf { it.isNotEmpty() && !it.equals("und", ignoreCase = true) }
        val name = displayName?.takeIf(String::isNotBlank)
            ?: code?.let { Locale.forLanguageTag(it).getDisplayName(locale).ifBlank { it } }
        // Provider text is cleaned the same way as every other track label.
        return SourceMetadataPolicy.qualityLabel(SourceMetadataPolicy.diagnostic(name ?: fallback))
    }

    private fun numberRepeatedLabels(entries: List<AudioLanguageEntry>): List<AudioLanguageEntry> {
        val counts = entries.groupingBy { it.label }.eachCount()
        val seen = mutableMapOf<String, Int>()
        return entries.map { entry ->
            if (counts.getValue(entry.label) == 1) return@map entry
            val number = seen.merge(entry.label, 1, Int::plus)
            entry.copy(label = "${entry.label} $number")
        }
    }
}
