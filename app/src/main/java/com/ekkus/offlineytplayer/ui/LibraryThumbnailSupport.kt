package com.ekkus.offlineytplayer.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.util.Locale

/** Library header label: "N videos", plus " · size" only when every row reports managed bytes. */
internal fun libraryCountLabel(rows: List<LibraryRowModel>): String {
    val count = if (rows.size == 1) "1 video" else "${rows.size} videos"
    if (rows.isEmpty() || rows.any { it.totalBytes == null }) return count
    return "$count · ${formatLibraryBytes(rows.sumOf { it.totalBytes ?: 0L })}"
}

/** Decimal units, e.g. "3.4 GB", "412 MB". */
internal fun formatLibraryBytes(bytes: Long): String {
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

private const val ThumbnailTargetEdge = 640

/**
 * Decode an already-validated managed thumbnail off the main thread (caller's responsibility),
 * bounded by [SetupThumbnailDecodePolicy] and downsampled to a list-sized bitmap.
 */
internal fun decodeLibraryThumbnail(path: String): Bitmap? = runCatching {
    val file = File(path)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (!SetupThumbnailDecodePolicy.acceptsDimensions(bounds.outWidth, bounds.outHeight)) return@runCatching null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= ThumbnailTargetEdge && bounds.outHeight / (sample * 2) >= ThumbnailTargetEdge) {
        sample *= 2
    }
    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()
