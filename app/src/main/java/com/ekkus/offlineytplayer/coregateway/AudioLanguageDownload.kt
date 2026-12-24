package com.ekkus.offlineytplayer.coregateway

/** A download of one extra audio language for a video, rather than of a video (ADR 0008). */
data class CoreAudioLanguageDownload(
    val itemId: String,
    val language: String,
    val trackId: String,
)

/** Null for an ordinary download. The core owns the job id format, so ask it. */
internal fun generatedAudioLanguageDownload(jobId: String): CoreAudioLanguageDownload? =
    com.ekkus.offlineytplayer.core.ffiAudioLanguageDownload(jobId)?.let {
        CoreAudioLanguageDownload(itemId = it.itemId, language = it.language, trackId = it.trackId)
    }
