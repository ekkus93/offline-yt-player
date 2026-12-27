package com.ekkus.offlineytplayer

import android.Manifest
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.ekkus.offlineytplayer.coregateway.StartupReconciliationGate
import com.ekkus.offlineytplayer.coregateway.CoreAudioInventoryTrack
import com.ekkus.offlineytplayer.coregateway.CoreDownloadSnapshot
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.AppCoreGateway
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreLibraryItem
import com.ekkus.offlineytplayer.coregateway.CoreLibraryPlaybackAsset
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryDetailsGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.DownloadPresentationGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiCoreGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiLibraryPlaybackGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiLibraryDetailsGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.downloads.AndroidDownloadExecutionScheduler
import com.ekkus.offlineytplayer.downloads.DownloadNotificationPermissionPolicy
import com.ekkus.offlineytplayer.downloads.DownloadNotificationPermissionStateStore
import com.ekkus.offlineytplayer.downloads.SchedulingDownloadControlGateway
import com.ekkus.offlineytplayer.downloads.WaitingDownloadRecovery
import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreSubtitleInventoryTrack
import com.ekkus.offlineytplayer.playback.LocalSubtitleTrack
import com.ekkus.offlineytplayer.playback.NamedSubtitle
import com.ekkus.offlineytplayer.playback.SubtitleNames
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import com.ekkus.offlineytplayer.settings.SettingsSubscription
import com.ekkus.offlineytplayer.settings.SharedPreferencesAppSettingsStore
import com.ekkus.offlineytplayer.downloads.AndroidDownloadConnectivityObserver
import com.ekkus.offlineytplayer.downloads.DownloadConnectivity
import com.ekkus.offlineytplayer.downloads.DownloadNetworkPreference
import com.ekkus.offlineytplayer.ui.DownloadWaitPolicy
import com.ekkus.offlineytplayer.ui.DisplayFormat
import com.ekkus.offlineytplayer.ui.DownloadPresentationPolicy
import com.ekkus.offlineytplayer.ui.DownloadRowModel
import com.ekkus.offlineytplayer.ui.DownloadUiState
import com.ekkus.offlineytplayer.ui.DownloadsScreenState
import com.ekkus.offlineytplayer.ui.LibraryRowModel
import com.ekkus.offlineytplayer.ui.LibraryScreenState
import com.ekkus.offlineytplayer.ui.OfflineYTPlayerApp
import com.ekkus.offlineytplayer.ui.downloadRowAudioLanguages
import com.ekkus.offlineytplayer.resilience.CorruptionRecoveryPolicy
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

// Turns Rust core results into Library and Downloads screen state (split from MainActivity.kt).

internal fun AppCoreGateway.readInitialLibraryStateSafely(
    query: String?,
    libraryRoot: File,
    assets: CoreGatewayResult<List<CoreLibraryPlaybackAsset>>?,
    audioInventory: CoreGatewayResult<Map<String, List<CoreAudioInventoryTrack>>>? = null,
    subtitleInventory: CoreGatewayResult<Map<String, List<CoreSubtitleInventoryTrack>>>? = null,
): LibraryScreenState = runCatching {
    listLibrary(query).toLibraryScreenState(libraryRoot, assets, audioInventory, subtitleInventory)
}.getOrElse { LibraryScreenState.Failed("Library repository data is unavailable.") }

internal fun AppCoreGateway.readInitialDownloadsStateSafely(
    titlesByJobId: Map<String, String>,
    libraryRoot: File? = null,
    audioInventory: CoreGatewayResult<Map<String, List<CoreAudioInventoryTrack>>>? = null,
    subtitleInventory: CoreGatewayResult<Map<String, List<CoreSubtitleInventoryTrack>>>? = null,
): DownloadsScreenState = runCatching {
    listDownloadQueue().toDownloadsScreenState(
        titlesByJobId,
        libraryRoot = libraryRoot,
        audioInventory = audioInventory,
        subtitleInventory = subtitleInventory,
    )
}.getOrElse { DownloadsScreenState.Failed("Download queue data is unavailable.") }

internal fun CoreGatewayResult<List<CoreLibraryItem>>.toLibraryScreenState(
    libraryRoot: File,
    playbackAssets: CoreGatewayResult<List<CoreLibraryPlaybackAsset>>? = null,
    /** An unread inventory only withholds the extra languages, never the Library. */
    audioInventory: CoreGatewayResult<Map<String, List<CoreAudioInventoryTrack>>>? = null,
    /** Unread, the stored subtitles are offered as the playback index lists them. */
    subtitleInventory: CoreGatewayResult<Map<String, List<CoreSubtitleInventoryTrack>>>? = null,
): LibraryScreenState {
    error?.let {
        return LibraryScreenState.Failed(SourceMetadataPolicy.diagnostic(it.message), CorruptionRecoveryPolicy.isTemporary(it))
    }
    // A missing, failed, or malformed playback-gateway result is not an empty library.
    // Treat it as an unavailable playback index instead of silently disabling Play for every item.
    val libraryItems = value ?: return LibraryScreenState.Failed("Library repository data is unavailable.")
    val availablePlaybackAssets = playbackAssets?.takeIf { it.error == null }?.value
        ?: return LibraryScreenState.Failed("Library playback metadata is unavailable.")
    // Duplicate or blank durable identities would make associateBy silently overwrite records.
    // Fail closed rather than attach the wrong playback asset to a Library row.
    if (libraryItems.any { it.itemId.isBlank() } ||
        libraryItems.map { it.itemId }.toSet().size != libraryItems.size ||
        availablePlaybackAssets.any { it.itemId.isBlank() } ||
        availablePlaybackAssets.map { it.itemId }.toSet().size != availablePlaybackAssets.size
    ) {
        return LibraryScreenState.Failed("Library identity metadata is invalid.")
    }
    val playbackByItemId = availablePlaybackAssets.associateBy { it.itemId }
    val inventory = audioInventory?.takeIf { it.error == null }?.value
    val subtitles = subtitleInventory?.takeIf { it.error == null }?.value
    return LibraryScreenState.Ready(libraryItems.map { item ->
        val playback = playbackByItemId[item.itemId]
        val audio = inventory?.let { it[item.itemId].orEmpty() }
        LibraryRowModel(
            id = item.itemId,
            title = SourceMetadataPolicy.title(item.displayTitle),
            detail = item.libraryDetail(playback),
            quality = SourceMetadataPolicy.qualityLabel(item.qualityLabel),
            completed = item.completed && playback?.playable == true,
            videoPath = playback?.takeIf { it.playable }?.videoRelativePath?.let { safeLocalPlaybackPath(libraryRoot, it) ?: return LibraryScreenState.Failed("Library playback asset path is invalid.") },
            audioPath = playback?.takeIf { it.playable }?.audioRelativePath?.let { safeLocalPlaybackPath(libraryRoot, it) ?: return LibraryScreenState.Failed("Library playback asset path is invalid.") },
            subtitleTracks = run {
                val saved = subtitles?.let { it[item.itemId].orEmpty() }
                saved?.forEach {
                    SubtitleNames.remember(item.itemId, NamedSubtitle(it.trackId, it.language, it.displayName, it.autoGenerated))
                }
                val indexed = playback?.takeIf { it.playable }?.subtitleTracks.orEmpty()
                // Only a file the inventory reports present is shown by the Player.
                val shown = if (saved == null) {
                    indexed
                } else {
                    indexed.filter { track ->
                        saved.any { it.trackId == track.trackId && it.fileState == CoreAudioFileState.Present }
                    }
                }
                val names = SubtitleNames.names(
                    shown.map { NamedSubtitle(it.trackId, it.language, it.displayName, it.autoGenerated) },
                )
                shown.mapIndexed { index, track ->
                    LocalSubtitleTrack(
                        path = safeLocalPlaybackPath(libraryRoot, track.relativePath) ?: return LibraryScreenState.Failed("Library subtitle asset path is invalid."),
                        language = track.language,
                        label = names[index],
                        mimeType = track.mimeType,
                    )
                }
            },
            subtitleInventory = subtitles?.let { it[item.itemId].orEmpty() },
            resumePositionMs = item.playbackPositionMs,
            storedAudio = playback?.takeIf { it.playable }?.storedAudioLanguages(libraryRoot, audio.orEmpty()) ?: StoredAudioLanguages(),
            audioInventory = audio,
            durationMs = item.durationMs,
            audioOnly = playback?.audioOnly == true,
            // An invalid or missing thumbnail only drops the artwork, never the whole library.
            thumbnailPath = playback?.thumbnailRelativePath?.let { safeLocalPlaybackPath(libraryRoot, it) },
            totalBytes = playback?.totalBytes,
        )
    })
}

/** Resolve durable media paths only within the canonical app-private library root. */
internal fun safeLocalPlaybackPath(libraryRoot: File, relativePath: String): String? {
    if (relativePath.isBlank() || relativePath.contains(Char(0)) || File(relativePath).isAbsolute) return null
    return runCatching {
        // canonicalFile follows a linked library root into arbitrary external storage.
        // Reject the supplied root itself before canonicalization, just as transfer
        // and deletion paths must fail closed for an unowned library root.
        if (java.nio.file.Files.isSymbolicLink(libraryRoot.toPath()) ||
            !java.nio.file.Files.isDirectory(libraryRoot.toPath())
        ) return@runCatching null
        val root = libraryRoot.canonicalFile
        val relative = File(relativePath).toPath()
        // Canonical containment alone permits symlinks to another library item
        // *inside* the root. Playback must not follow any unowned link.
        if (relative.any { it.toString() == ".." || it.toString() == "." }) return@runCatching null
        var current = root.toPath()
        for (component in relative) {
            current = current.resolve(component)
            if (java.nio.file.Files.isSymbolicLink(current)) return@runCatching null
        }
        // Persisted Library rows can outlive externally deleted media. A path that
        // is contained but missing (or a directory) is not a playable local asset.
        if (!java.nio.file.Files.isRegularFile(current, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return@runCatching null
        }
        val candidate = current.toFile().canonicalFile
        candidate.takeIf { it != root && it.toPath().startsWith(root.toPath()) }?.absolutePath
    }.getOrNull()
}

// The duration is on the thumbnail badge, so the line shows quality and size (as in the
// design), falling back to the duration when the size is not known.
private fun CoreLibraryItem.libraryDetail(playback: CoreLibraryPlaybackAsset?): String = listOfNotNull(
    qualityLabel.let(SourceMetadataPolicy::qualityLabel),
    playback?.totalBytes?.takeIf { it > 0L }?.let(DisplayFormat::bytes) ?: durationMs?.let(DisplayFormat::duration),
    playback?.takeUnless { it.playable }?.unavailableReason?.let(SourceMetadataPolicy::diagnostic),
).joinToString(" · ")

internal fun CoreGatewayResult<List<CoreDownloadSnapshot>>.toDownloadsScreenState(
    titlesByJobId: Map<String, String>,
    liveMetrics: Map<String, DownloadLiveMetrics> = emptyMap(),
    /** Shown on rows the core holds in RETRY_WAIT; see DownloadWaitPolicy. */
    waitingLabel: String = DownloadWaitPolicy.WaitingToRetry,
    /** Where row artwork is stored; without it rows keep their placeholder. */
    libraryRoot: File? = null,
    /** Where a video's own track names are; unread, the names seen for that video are used. */
    audioInventory: CoreGatewayResult<Map<String, List<CoreAudioInventoryTrack>>>? = null,
    subtitleInventory: CoreGatewayResult<Map<String, List<CoreSubtitleInventoryTrack>>>? = null,
): DownloadsScreenState {
    error?.let {
        return DownloadsScreenState.Failed(SourceMetadataPolicy.diagnostic(it.message), CorruptionRecoveryPolicy.isTemporary(it))
    }
    val snapshots = value ?: return DownloadsScreenState.Failed("Download queue data is unavailable.")
    if (snapshots.any { it.jobId.isBlank() } ||
        snapshots.map { it.jobId }.toSet().size != snapshots.size
    ) {
        return DownloadsScreenState.Failed("Download queue identity metadata is invalid.")
    }
    val languages = downloadRowAudioLanguages(
        snapshots.mapNotNull { it.audioLanguage },
        inventory = audioInventory?.takeIf { it.error == null }?.value.orEmpty(),
    )
    val subtitleNames = subtitleInventory?.takeIf { it.error == null }?.value.orEmpty()
    return DownloadsScreenState.Ready(snapshots.map { snapshot ->
        val total = snapshot.totalBytes
        val percent = total?.takeIf { it > 0L }?.let { boundedDownloadPercent(snapshot.bytesDownloaded, it) }
        val waiting = when (snapshot.state) {
            CoreDownloadState.RETRY_WAIT -> waitingLabel
            // A new download held back by the network setting has not started; without a
            // label it read "1 downloading · 0 B" (A54 2026-12-15, Wi-Fi off, Wi-Fi only).
            CoreDownloadState.QUEUED -> waitingLabel.takeIf { it != DownloadWaitPolicy.WaitingToRetry }
            else -> null
        }
        // On an allowed network a queued item is only waiting its turn.
        val queued = snapshot.state == CoreDownloadState.QUEUED && waiting == null
        // Nothing has arrived yet, so there is no "0 B" or "0%" to report, only the size.
        val untouched = queued && snapshot.bytesDownloaded <= 0L
        // A download that is not moving has no current speed; never show the last sample.
        val metrics = liveMetrics[snapshot.jobId].takeIf { !queued && waiting == null }
        // The core records some failures without a title or a plan (startup recovery). Such a
        // row is listed with a stand-in name and, having nothing to run again, no Retry.
        val storedTitle = titlesByJobId[snapshot.jobId]?.takeIf { it.isNotBlank() }
        DownloadRowModel(
            id = snapshot.jobId,
            // A video whose chosen format is gone would only fail the same way again. Retry
            // on an added language or subtitle file resolves it afresh, which is a new choice.
            retryable = storedTitle != null && !(
                DownloadPresentationPolicy.needsNewChoice(snapshot.lastError?.kind) &&
                    snapshot.audioLanguage == null && snapshot.subtitles == null
                ),
            audioLanguage = snapshot.audioLanguage?.let(languages::get),
            subtitleName = snapshot.subtitles?.let { queued ->
                val stored = subtitleNames[queued.itemId]?.firstOrNull { it.trackId == queued.trackId }
                SubtitleNames.queued(
                    queued.itemId,
                    queued.trackId,
                    queued.language,
                    stored?.let { NamedSubtitle(it.trackId, it.language, it.displayName, it.autoGenerated) },
                )
            },
            title = storedTitle?.let(SourceMetadataPolicy::title) ?: "Untitled download",
            thumbnailPath = libraryRoot?.let { root ->
                snapshot.thumbnailRelativePath?.let { safeLocalPlaybackPath(root, it) }
            },
            state = snapshot.state.toUiState(),
            percent = percent.takeUnless { untouched },
            // Human units, like the Library ("540 MB of 1.2 GB"); raw counters stay in Details.
            size = when {
                untouched -> total?.takeIf { it > 0L }?.let(DisplayFormat::bytes).orEmpty()
                total == null || total <= 0L -> DisplayFormat.bytes(snapshot.bytesDownloaded)
                else -> "${DisplayFormat.bytes(snapshot.bytesDownloaded)} of ${DisplayFormat.bytes(total)}"
            },
            error = snapshot.lastError?.message?.let(SourceMetadataPolicy::diagnostic),
            errorKind = snapshot.lastError?.kind,
            stateLabel = if (queued) DownloadPresentationPolicy.Queued else snapshot.state.toUiState().name,
            speedLabel = formatDownloadSpeed(metrics),
            etaLabel = formatDownloadEta(metrics),
            waitingLabel = waiting,
            queued = queued,
        )
    })
}

/** Never multiply untrusted byte counters in Long arithmetic before dividing. */
internal fun boundedDownloadPercent(bytesDownloaded: Long, totalBytes: Long?): Int {
    if (totalBytes == null || totalBytes <= 0L) return 0
    val bounded = bytesDownloaded.coerceIn(0L, totalBytes)
    return ((bounded.toDouble() / totalBytes.toDouble()) * 100.0).toInt().coerceIn(0, 100)
}

private fun CoreDownloadState.toUiState(): DownloadUiState = when (this) {
    CoreDownloadState.PAUSED -> DownloadUiState.Paused
    CoreDownloadState.FAILED -> DownloadUiState.Failed
    CoreDownloadState.COMPLETED -> DownloadUiState.Completed
    CoreDownloadState.CANCELED -> DownloadUiState.Canceled
    else -> DownloadUiState.Active
}

internal fun CoreGatewayError.startupReconciliationDiagnostic(): String =
    SourceMetadataPolicy.diagnostic("Startup reconciliation failed: $message")

/**
 * What a failure says, never what its class is called. The core is opened by reflection, so its
 * error arrives inside an [InvocationTargetException] that says nothing itself; without the
 * unwrapping, a damaged library cannot be told apart and gets no Recovery screen.
 */
internal fun Throwable?.safeUiMessage(): String {
    var cause = this
    while (cause is InvocationTargetException) cause = cause.targetException
    return cause?.message?.take(256) ?: "Unknown core startup failure"
}
