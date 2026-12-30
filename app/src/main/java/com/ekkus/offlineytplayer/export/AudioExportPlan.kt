package com.ekkus.offlineytplayer.export

import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset

/** Which local file the audio to export comes from. */
internal sealed interface AudioExportTarget {
    /**
     * A standalone audio file: an audio-only item's own file, a separate audio
     * asset, or an extra-language track. It can be copied unchanged or decoded
     * to MP3.
     */
    data class StandaloneFile(val path: String) : AudioExportTarget

    /**
     * Audio inside a combined video file. v1 decodes this to MP3 only (ADR
     * 0009); remuxing the audio out of the video container is not offered.
     */
    data class AudioInsideVideo(val videoPath: String) : AudioExportTarget

    /** The local file the audio comes from. */
    val sourcePath: String
        get() = when (this) {
            is StandaloneFile -> path
            is AudioInsideVideo -> videoPath
        }
}

/** What the export UI can offer for one item, given the audio language selected for it. */
internal sealed interface AudioExportOffer {
    /** MP3, plus an unencoded copy because the selected audio is a standalone file. */
    data class Mp3AndOriginal(val target: AudioExportTarget) : AudioExportOffer

    /** MP3 only: the selected audio lives inside the video file (ADR 0009 v1 scope). */
    data class Mp3Only(val target: AudioExportTarget) : AudioExportOffer

    /** Nothing to export, with the reason the UI should show. */
    data class Unavailable(val reason: String) : AudioExportOffer
}

/** Resolves which file a video's audio export comes from (ADR 0009). Pure logic; no I/O. */
internal object AudioExportPlan {
    /**
     * The export offer for [asset]. The selected language is the one remembered
     * for the item (ADR 0008): an extra-language track when one is remembered,
     * else the item's original audio.
     */
    fun offerFor(asset: LocalPlaybackAsset): AudioExportOffer {
        val rememberedId = asset.storedAudio.rememberedTrackId
        if (rememberedId != null) {
            val track = asset.storedAudio.extraTracks.firstOrNull { it.trackId == rememberedId }
                ?: return AudioExportOffer.Unavailable(
                    "The audio language selected for this video is no longer stored.",
                )
            return offerForTarget(AudioExportTarget.StandaloneFile(track.path))
        }
        val target = when {
            asset.audioOnly -> AudioExportTarget.StandaloneFile(asset.videoPath)
            !asset.audioPath.isNullOrBlank() -> AudioExportTarget.StandaloneFile(asset.audioPath)
            else -> AudioExportTarget.AudioInsideVideo(asset.videoPath)
        }
        return offerForTarget(target)
    }

    private fun offerForTarget(target: AudioExportTarget): AudioExportOffer = when (target) {
        is AudioExportTarget.StandaloneFile -> AudioExportOffer.Mp3AndOriginal(target)
        is AudioExportTarget.AudioInsideVideo -> AudioExportOffer.Mp3Only(target)
    }
}

/** Audio container extensions the original-format export recognises; anything else falls back to m4a. */
private val OriginalExportExtensions = setOf("m4a", "webm", "aac", "opus", "ogg", "mp3", "flac", "mka")

/** The file-name suffix the original-format export suggests, from the stored file's own name. */
internal fun originalExportExtension(sourcePath: String): String {
    val extension = sourcePath.substringAfterLast('.', "").lowercase()
    return if (extension in OriginalExportExtensions) extension else "m4a"
}

/** A safe, short file name from the video title: no path separators or control characters. */
internal fun exportFileName(title: String, extension: String): String {
    val cleaned = title
        .replace(Regex("[\\\\/:*?\"<>|\u0000-\u001F]"), " ")
        .replace(Regex(" +"), " ")
        .trim()
        .take(120)
        .trimEnd(' ', '.')
    return "${cleaned.ifBlank { "audio" }}.$extension"
}

/** The MIME type to suggest to the system file picker for an export file name. */
internal fun exportMimeType(extension: String): String = when (extension.lowercase()) {
    "mp3" -> "audio/mpeg"
    "m4a", "aac", "mka" -> "audio/mp4"
    "webm", "opus", "ogg" -> "audio/webm"
    "flac" -> "audio/flac"
    else -> "application/octet-stream"
}