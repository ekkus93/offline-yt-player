package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetailAsset
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetails
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import java.util.Locale

/** What the Diagnostics page shows and exports for one video. Every value is redacted. */
internal data class DiagnosticFact(val label: String, val value: String)

internal const val MaxDiagnosticAssets = 64
internal const val MaxDiagnosticExportChars = 100_000

internal fun diagnosticFacts(details: CoreLibraryDetails, row: LibraryRowModel): List<DiagnosticFact> = buildList {
    fun fact(label: String, value: String) = add(DiagnosticFact(label, SourceMetadataPolicy.diagnostic(value)))
    fact("Source", "${details.provider} / ${details.mediaId}")
    details.canonicalUrl?.takeIf { it.isNotBlank() }?.let { fact("Link", it) }
    fact("Quality", SourceMetadataPolicy.qualityLabel(details.qualityLabel))
    details.assets.take(MaxDiagnosticAssets).forEach { fact(assetLabel(it, row), assetValue(it)) }
    if (details.assets.isEmpty()) fact("Files", "No managed local assets are recorded.")
    if (details.assets.size > MaxDiagnosticAssets) {
        fact("Files", "Showing the first $MaxDiagnosticAssets of ${details.assets.size} recorded assets.")
    }
    fact("Resume position", DisplayFormat.duration(details.playbackPositionMs))
}

private fun CoreLibraryDetailAsset.isAt(path: String?): Boolean =
    path != null && relativePath.isNotEmpty() && (path == relativePath || path.endsWith("/$relativePath"))

private fun assetLabel(asset: CoreLibraryDetailAsset, row: LibraryRowModel): String {
    fun named(kind: String, language: String?) = if (language.isNullOrBlank()) kind else "$kind, $language"
    return when (asset.kind) {
        "video" -> "Video"
        "audio" -> {
            val extra = row.storedAudio.extraTracks.firstOrNull { asset.isAt(it.path) }
            val language = when {
                extra != null -> extra.displayName ?: languageName(extra.language)
                asset.isAt(if (row.audioOnly) row.videoPath else row.audioPath) ->
                    row.storedAudio.originalDisplayName ?: row.storedAudio.originalLanguage?.let(::languageName)
                else -> null
            }
            named("Audio", language)
        }
        "subtitle" -> named("Subtitles", row.subtitleTracks.firstOrNull { asset.isAt(it.path) }?.language?.let(::languageName))
        "thumbnail" -> "Thumbnail"
        else -> asset.kind
    }
}

private fun languageName(tag: String): String =
    Locale.forLanguageTag(tag).getDisplayLanguage(Locale.US).ifBlank { tag }

private fun assetValue(asset: CoreLibraryDetailAsset): String {
    val checksum = when {
        asset.hasSha256 -> ", checksum recorded"
        asset.kind == "video" || asset.kind == "audio" -> ", no checksum recorded"
        else -> ""
    }
    return "${asset.relativePath}, ${DisplayFormat.bytes(asset.bytes)}$checksum"
}

/** The exported text: one block per video, cut off at a size a share target can take. */
internal fun diagnosticsReport(videos: List<Pair<String, List<DiagnosticFact>?>>): String {
    val report = videos.joinToString("\n\n") { (title, facts) ->
        val lines = facts?.joinToString("\n") { "${it.label}: ${it.value}" } ?: "Details unavailable."
        "${SourceMetadataPolicy.title(title)}\n$lines"
    }
    return if (report.length <= MaxDiagnosticExportChars) report
    else report.take(MaxDiagnosticExportChars) + "\n(Report cut off.)"
}
