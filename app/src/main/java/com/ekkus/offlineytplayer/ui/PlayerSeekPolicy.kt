package com.ekkus.offlineytplayer.ui

import java.util.Locale

/**
 * Pure helpers for the player seek bar and its secondary info line. Kept free of
 * Android and Media3 types so they can be unit tested on the JVM.
 */
internal object PlayerSeekPolicy {
    /** `m:ss`, or `h:mm:ss` from one hour up. Negative input clamps to zero. */
    fun formatClock(positionMs: Long): String {
        val totalSeconds = positionMs.coerceAtLeast(0L) / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            "$hours:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
        } else {
            "${totalSeconds / 60L}:${seconds.toString().padStart(2, '0')}"
        }
    }

    /** `-35:00` style remaining time, or a placeholder when duration is unknown. */
    fun remainingLabel(positionMs: Long, durationMs: Long?): String {
        if (durationMs == null || durationMs <= 0L) return "-:--"
        return "-" + formatClock((durationMs - positionMs.coerceIn(0L, durationMs)))
    }

    /** True when the duration is known and the slider can be dragged. */
    fun isSeekable(durationMs: Long?): Boolean = durationMs != null && durationMs > 0L

    /** Slider value in [0, duration] (as float ms); 0 when the duration is unknown. */
    fun sliderValue(positionMs: Long, durationMs: Long?): Float =
        if (isSeekable(durationMs)) positionMs.coerceIn(0L, durationMs!!).toFloat() else 0f

    /** Slider range end; a nominal 1 when the duration is unknown so the range stays valid. */
    fun sliderRangeEnd(durationMs: Long?): Float = if (isSeekable(durationMs)) durationMs!!.toFloat() else 1f

    /** Converts a slider value back to a seek target within the media. */
    fun seekTargetMs(sliderValue: Float, durationMs: Long?): Long {
        if (!isSeekable(durationMs)) return 0L
        return sliderValue.toLong().coerceIn(0L, durationMs!!)
    }

    /** Spoken description such as "7 minutes 12 seconds of 42 minutes 10 seconds". */
    fun spokenProgress(positionMs: Long, durationMs: Long?): String =
        if (isSeekable(durationMs)) "${spoken(positionMs)} of ${spoken(durationMs!!)}" else spoken(positionMs)

    private fun spoken(ms: Long): String {
        val total = ms.coerceAtLeast(0L) / 1_000L
        val h = total / 3_600L
        val m = (total % 3_600L) / 60L
        val s = total % 60L
        return buildList {
            if (h > 0L) add("$h ${if (h == 1L) "hour" else "hours"}")
            if (m > 0L || h > 0L) add("$m ${if (m == 1L) "minute" else "minutes"}")
            add("$s ${if (s == 1L) "second" else "seconds"}")
        }.joinToString(" ")
    }

    /** "1.2 GB on this device"; null when no size is known. */
    fun sizeOnDeviceLabel(totalBytes: Long): String? {
        if (totalBytes <= 0L) return null
        val kib = 1024.0
        val value = totalBytes.toDouble()
        val text = when {
            value >= kib * kib * kib -> String.format(Locale.US, "%.1f GB", value / (kib * kib * kib))
            value >= kib * kib -> String.format(Locale.US, "%.1f MB", value / (kib * kib))
            else -> String.format(Locale.US, "%.0f KB", (value / kib).coerceAtLeast(1.0))
        }
        return "$text on this device"
    }

    /** Playback speed shown in the bottom panel, e.g. "1.0×" or "1.25×". */
    fun speedLabel(speed: Float): String = "$speed×"
}
