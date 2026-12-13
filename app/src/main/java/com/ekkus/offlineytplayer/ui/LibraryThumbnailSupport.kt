package com.ekkus.offlineytplayer.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/** Library header label: "N videos", plus " · size" only when every row reports managed bytes. */
internal fun libraryCountLabel(rows: List<LibraryRowModel>): String {
    val count = if (rows.size == 1) "1 video" else "${rows.size} videos"
    if (rows.isEmpty() || rows.any { it.totalBytes == null }) return count
    return "$count · ${DisplayFormat.bytes(rows.sumOf { it.totalBytes ?: 0L })}"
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
