package com.ekkus.offlineytplayer.export

/**
 * The export status line's time formatting: m:ss below an hour, h:mm:ss above.
 * Negative input reads as zero; the export clock only moves forward.
 */
fun formatDuration(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

/**
 * The time the export still needs, assuming progress advances linearly: the
 * elapsed time scaled by the share that is still unknown. Null while the
 * fraction is unknown or too small for the projection to mean anything.
 */
fun estimateRemainingMs(elapsedMs: Long, fraction: Float?): Long? {
    if (fraction == null || fraction <= MIN_ESTIMATE_FRACTION) return null
    val remaining = elapsedMs * (1f - fraction) / fraction
    return remaining.toLong().coerceAtLeast(0)
}

private const val MIN_ESTIMATE_FRACTION = 0.02f
