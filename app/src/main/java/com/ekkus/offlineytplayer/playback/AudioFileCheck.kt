package com.ekkus.offlineytplayer.playback

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File

/**
 * Whether a language file is worth handing to the player. A missing, empty or non-audio file
 * fails the whole merged source, even when its language is not the one selected (ADR 0008).
 * A file cut short or damaged further in passes; the player error fallback covers that.
 * Reads the file's headers only; call it off the main thread.
 */
internal object AudioFileCheck {
    fun isPlayableAudio(path: String): Boolean {
        val file = File(path)
        if (!file.isFile || !file.canRead() || file.length() == 0L) return false
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            (0 until extractor.trackCount).any {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
        } catch (_: Exception) {
            false
        } finally {
            extractor.release()
        }
    }
}
