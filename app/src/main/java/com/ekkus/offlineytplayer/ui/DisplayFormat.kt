package com.ekkus.offlineytplayer.ui

import java.util.Locale

/** Shared, JVM-testable display formatting for byte sizes, durations and playback speed. */
internal object DisplayFormat {
    /** Decimal units, e.g. "999 B", "1.5 KB", "412 MB", "3.4 GB". Negative input clamps to zero. */
    fun bytes(bytes: Long): String {
        val value = bytes.coerceAtLeast(0L)
        if (value < 1_000L) return "$value B"
        val units = listOf("KB", "MB", "GB", "TB")
        var scaled = value / 1_000.0
        var unit = 0
        while (scaled >= 1_000.0 && unit < units.lastIndex) {
            scaled /= 1_000.0
            unit++
        }
        if (scaled >= 999.95 && unit < units.lastIndex) {
            scaled /= 1_000.0
            unit++
        }
        return if (scaled >= 99.95) String.format(Locale.US, "%.0f %s", scaled, units[unit])
        else String.format(Locale.US, "%.1f %s", scaled, units[unit])
    }

    /** Like [bytes] but spells out "N bytes" below 1,000 (download setup labels). */
    fun setupBytes(bytes: Long): String = if (bytes < 1_000L) "$bytes bytes" else bytes(bytes)

    /** `m:ss`, or `h:mm:ss` from one hour up. Negative input clamps to zero. */
    fun duration(durationMs: Long): String {
        val totalSeconds = durationMs.coerceAtLeast(0L) / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        val ss = seconds.toString().padStart(2, '0')
        return if (hours > 0L) "$hours:${minutes.toString().padStart(2, '0')}:$ss" else "${totalSeconds / 60L}:$ss"
    }

    /** Next playback speed in the 0.75 / 1 / 1.25 / 1.5 / 2 cycle, wrapping from 2 (or above) to 0.75. */
    fun nextSpeed(current: Float): Float = when {
        current < 1f -> 1f
        current < 1.25f -> 1.25f
        current < 1.5f -> 1.5f
        current < 2f -> 2f
        else -> 0.75f
    }
}
