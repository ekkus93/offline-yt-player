package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.playback.AudioLanguagePolicy
import java.io.File

/** The line under the Library title. While searching it counts the matches instead. */
internal fun libraryCountLabel(rows: List<LibraryRowModel>, searching: Boolean = false): String {
    val count = if (rows.size == 1) "1 video" else "${rows.size} videos"
    if (!searching) return "$count on this phone"
    return if (rows.size == 1) "1 matching video" else "${rows.size} matching videos"
}

/** "18 min", or "42 sec" under a minute. */
internal fun libraryLength(durationMs: Long): String =
    if (durationMs < 60_000L) "${durationMs.coerceAtLeast(0L) / 1_000L} sec" else "${(durationMs + 30_000L) / 60_000L} min"

/** The label above the video to continue. */
internal fun libraryContinueLabel(row: LibraryRowModel): String {
    val remaining = row.durationMs?.let { (it - row.resumePositionMs).coerceAtLeast(0L) }
        ?: return "Continue at ${DisplayFormat.duration(row.resumePositionMs)}"
    return "Continue, ${libraryLength(remaining)} left"
}

/** How an item with no video is told apart in the Library. */
internal const val AudioOnlyLabel = "Audio only"

/** The audio languages a playable item holds, or none when the original's language is unknown. */
internal fun libraryLanguageNames(row: LibraryRowModel): List<String> {
    val asset = LibraryPlaybackRoute.assetFor(row) ?: return emptyList()
    val stored = row.storedAudio
    if (stored.originalDisplayName.isNullOrBlank() && stored.originalLanguage.isNullOrBlank()) return emptyList()
    return AudioLanguagePolicy.entries(asset).map { it.label }
}

/**
 * The details under a title. The video to continue lists its languages and size (its time is in
 * the label above it); other videos list length and size, plus languages when there are several.
 * An item that cannot play, or has none of these facts, keeps the repository's own description.
 */
internal fun libraryMetaLine(row: LibraryRowModel, featured: Boolean): String {
    if (LibraryPlaybackRoute.assetFor(row) != null) {
        val facts = buildList {
            if (row.audioOnly) add(AudioOnlyLabel)
            val languages = libraryLanguageNames(row)
            if (featured || languages.size > 1) addAll(languages)
            if (!featured) row.durationMs?.let { add(libraryLength(it)) }
            row.totalBytes?.takeIf { it > 0L }?.let { add(DisplayFormat.bytes(it)) }
        }
        if (facts.isNotEmpty()) return facts.joinToString(", ")
    }
    return SourceMetadataPolicy.diagnostic(row.detail)
}

/**
 * The featured video's line with its languages counted, or null when there are not several to
 * count.
 */
internal fun libraryShortMetaLine(row: LibraryRowModel): String? {
    if (LibraryPlaybackRoute.assetFor(row) == null) return null
    val languages = libraryLanguageNames(row)
    if (languages.size < 2) return null
    val size = row.totalBytes?.takeIf { it > 0L }?.let(DisplayFormat::bytes)
    val kind = AudioOnlyLabel.takeIf { row.audioOnly }
    return listOfNotNull(kind, AddPresentation.audioShortValue(languages), size).joinToString(", ")
}

/** What removing [row] deletes, in plain words. */
internal fun libraryRemoveWarning(row: LibraryRowModel): String {
    val extras = row.storedAudio.extraTracks.size
    val parts = buildList {
        add(if (row.audioOnly) "The audio" else "The video")
        if (extras > 0) add("its ${extras + 1} audio languages")
        val stored = row.subtitleInventory.orEmpty().any { it.fileState != CoreAudioFileState.NotSaved }
        if (row.subtitleTracks.isNotEmpty() || stored) add("its subtitles")
    }
    val what = if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
    val verb = if (parts.size == 1) "is" else "are"
    val freeing = row.totalBytes?.takeIf { it > 0L }?.let { ", freeing ${DisplayFormat.bytes(it)}" }.orEmpty()
    return "$what $verb deleted from this phone$freeing. This cannot be undone."
}

private const val ThumbnailTargetEdge = 640

/**
 * Decode an already-validated managed thumbnail off the main thread (caller's responsibility),
 * bounded by [SetupThumbnailDecodePolicy] and downsampled to a list-sized bitmap.
 */
internal fun decodeLibraryThumbnail(path: String, targetEdge: Int = ThumbnailTargetEdge): Bitmap? = runCatching {
    val file = File(path)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (!SetupThumbnailDecodePolicy.acceptsDimensions(bounds.outWidth, bounds.outHeight)) return@runCatching null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= targetEdge && bounds.outHeight / (sample * 2) >= targetEdge) {
        sample *= 2
    }
    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()
