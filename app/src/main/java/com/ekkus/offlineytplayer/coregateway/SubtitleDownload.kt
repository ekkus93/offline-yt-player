package com.ekkus.offlineytplayer.coregateway

/** A download that adds one subtitle track to a video already in the Library. */
data class CoreSubtitleDownload(
    val itemId: String,
    val language: String,
    val trackId: String,
)

/** Null for any other download. The core owns the job id format, so ask it. */
internal fun generatedSubtitleDownload(jobId: String): CoreSubtitleDownload? =
    com.ekkus.offlineytplayer.core.ffiSubtitleDownload(jobId)?.let {
        CoreSubtitleDownload(itemId = it.itemId, language = it.language, trackId = it.trackId)
    }
