package com.ekkus.offlineytplayer

import android.Manifest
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
import com.ekkus.offlineytplayer.playback.LocalSubtitleTrack
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import com.ekkus.offlineytplayer.settings.SettingsSubscription
import com.ekkus.offlineytplayer.settings.SharedPreferencesAppSettingsStore
import com.ekkus.offlineytplayer.downloads.AndroidDownloadConnectivityObserver
import com.ekkus.offlineytplayer.downloads.DownloadConnectivity
import com.ekkus.offlineytplayer.downloads.DownloadNetworkPreference
import com.ekkus.offlineytplayer.ui.DownloadWaitPolicy
import com.ekkus.offlineytplayer.ui.DisplayFormat
import com.ekkus.offlineytplayer.ui.DownloadRowModel
import com.ekkus.offlineytplayer.ui.DownloadUiState
import com.ekkus.offlineytplayer.ui.DownloadsScreenState
import com.ekkus.offlineytplayer.ui.LibraryRowModel
import com.ekkus.offlineytplayer.ui.LibraryScreenState
import com.ekkus.offlineytplayer.ui.OfflineYTPlayerApp
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private companion object {
        const val SAVED_LIBRARY_QUERY = "library_query"
        const val SAVED_SHARED_URL = "shared_url"
        const val SAVED_SHARE_REQUEST_ID = "share_request_id"
        const val MAX_LIBRARY_QUERY_CHARS = 256
    }
    private val uiState: AppUiStateViewModel by viewModels()
    private val bootstrapExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "offline-yt-production-bootstrap").apply { isDaemon = true }
    }
    private var coreGateway: AppCoreGateway? = null
    // Set once startup reconciliation succeeded; waiting-work recovery needs its requeue.
    @Volatile private var startupReconciled = false
    private var downloadControlGateway by mutableStateOf<AppDownloadControlGateway?>(null)
    // singleTop (manifest): a launcher open after a share used to stack another MainActivity,
    // and a link shared while the app was on top was ignored. New links arrive in onNewIntent.
    private var sharedUrl by mutableStateOf<String?>(null)
    // Counts shares this activity has received, so a repeat of the same link still opens a fresh
    // Add screen. Saved with the instance so a recreated activity does not replay an old share.
    private var shareRequestId by mutableStateOf(0L)
    // True until startup has published (or failed to publish) the download scheduler.
    private var downloadSchedulerStarting by mutableStateOf(true)
    private var libraryPlaybackGateway: GeneratedUniffiLibraryPlaybackGateway? = null
    private var libraryDetailsGateway by mutableStateOf<AppLibraryDetailsGateway?>(null)
    private var libraryMutationGateway by mutableStateOf<AppLibraryMutationGateway?>(null)
    private var sourceAnalysisGateway by mutableStateOf<AppSourceAnalysisGateway?>(null)
    private var sourceGatewayStartupError by mutableStateOf<String?>(null)
    private var downloadPresentationGateway: DownloadPresentationGateway? = null
    private var settingsStore: SharedPreferencesAppSettingsStore? = null
    private var settingsSubscription: SettingsSubscription? = null
    private var stateRefresher: AppStateRefresher? = null
    private var activityStarted = false
    private val statePublicationGate = LifecyclePublicationGate()
    private val downloadMetricsTracker = DownloadProgressMetricsTracker()
    private var settingsSnapshot by mutableStateOf(AppSettingsSnapshot())
    // Written on the ConnectivityManager callback thread, read on the refresher thread.
    // Null until the first callback: the waiting label then makes no network claim.
    @Volatile private var downloadConnectivity: DownloadConnectivity? = null
    private var connectivityObserver: AndroidDownloadConnectivityObserver? = null

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> DownloadNotificationPermissionStateStore.recordGrantState(this, granted) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Compose restores the visible search draft; restore the matching repository query too.
        // Otherwise the UI can display a filter that the reopened repository does not apply.
        savedInstanceState?.let { restored ->
            uiState.libraryQuery = restored.getString(SAVED_LIBRARY_QUERY)
                ?.trim()?.take(MAX_LIBRARY_QUERY_CHARS)?.takeIf { it.isNotEmpty() }
        }
        val settings = SharedPreferencesAppSettingsStore.open(this)
        settingsStore = settings
        settingsSnapshot = settings.snapshot()
        settingsSubscription = settings.observe { snapshot ->
            // update() notifies observers on its caller's thread; Compose state belongs on main.
            runOnUiThread {
                if (!isDestroyed) settingsSnapshot = snapshot
            }
        }
        requestNotificationPermissionIfNeeded()
        if (savedInstanceState?.containsKey(SAVED_SHARE_REQUEST_ID) == true) {
            sharedUrl = savedInstanceState.getString(SAVED_SHARED_URL)
            shareRequestId = savedInstanceState.getLong(SAVED_SHARE_REQUEST_ID)
        } else {
            sharedUrl = ShareInput.parse(intent?.action, intent?.type, intent?.getStringExtra(Intent.EXTRA_TEXT))
            shareRequestId = if (sharedUrl == null) 0L else 1L
        }
        setContent {
            OfflineYTPlayerApp(
                initialSharedUrl = sharedUrl,
                shareRequestId = shareRequestId,
                libraryState = uiState.libraryStateFlow.collectAsState().value,
                downloadsState = uiState.downloadsStateFlow.collectAsState().value,
                downloadControlGateway = downloadControlGateway,
                downloadSchedulerStarting = downloadSchedulerStarting,
                sourceAnalysisGateway = sourceAnalysisGateway,
                sourceGatewayStartupError = sourceGatewayStartupError,
                libraryDetailsGatewayProvider = { libraryDetailsGateway },
                libraryMutationGatewayProvider = { libraryMutationGateway },
                libraryRootPath = filesDir.absolutePath,
                onLibraryQueryChanged = { query -> uiState.libraryQuery = query.trim().take(MAX_LIBRARY_QUERY_CHARS).takeIf { it.isNotEmpty() } },
                settingsSnapshot = settingsSnapshot,
                onUpdateSettings = { mutation -> settingsStore?.update(mutation) },
            )
        }
        bootstrapProductionUi()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A launcher open keeps the current screen; only a new shared link switches to Add.
        ShareInput.parse(intent.action, intent.type, intent.getStringExtra(Intent.EXTRA_TEXT))?.let { url ->
            setIntent(intent)
            sharedUrl = url
            shareRequestId += 1
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(SAVED_LIBRARY_QUERY, uiState.libraryQuery)
        outState.putString(SAVED_SHARED_URL, sharedUrl)
        outState.putLong(SAVED_SHARE_REQUEST_ID, shareRequestId)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        activityStarted = true
        statePublicationGate.start()
        connectivityObserver = runCatching {
            AndroidDownloadConnectivityObserver(this, onConnectivityChanged = { downloadConnectivity = it })
                .also { it.start() }
        }.getOrNull()
        stateRefresher?.start()
        recoverWaitingDownloads()
    }

    private fun recoverWaitingDownloads() {
        if (!startupReconciled) return
        val gateway = coreGateway ?: return
        val preference = if (settingsSnapshot.wifiOnlyDownloads) {
            DownloadNetworkPreference.WifiOnly
        } else {
            DownloadNetworkPreference.AnyNetwork
        }
        runCatching {
            bootstrapExecutor.execute {
                val snapshots = runCatching { gateway.listDownloadQueue().value }.getOrNull() ?: return@execute
                WaitingDownloadRecovery.ensureScheduled(
                    snapshots,
                    AndroidDownloadExecutionScheduler(applicationContext),
                    preference,
                )
            }
        }
    }

    override fun onStop() {
        activityStarted = false
        statePublicationGate.stop()
        stateRefresher?.stop()
        connectivityObserver?.let { runCatching { it.close() } }
        connectivityObserver = null
        downloadConnectivity = null
        downloadMetricsTracker.clear()
        super.onStop()
    }

    override fun onDestroy() {
        stateRefresher?.close()
        coreGateway?.close()
        downloadControlGateway?.close()
        libraryPlaybackGateway?.close()
        libraryDetailsGateway?.close()
        libraryMutationGateway?.close()
        sourceAnalysisGateway?.close()
        settingsSubscription?.close()
        settingsStore?.close()
        bootstrapExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun bootstrapProductionUi() {
        val databasePath = File(filesDir, "offline-yt-player.sqlite3").absolutePath
        val libraryRoot = filesDir
        bootstrapExecutor.execute {
            val core = runCatching {
                MainActivityDependencyOverrides.createCore(databasePath)
                    ?: GeneratedUniffiCoreGateway.open(databasePath)
            }
            val controls = runCatching {
                MainActivityDependencyOverrides.createDownloadControl(databasePath)
                    ?: GeneratedUniffiDownloadControlGateway.open(databasePath)
            }
            val playback = runCatching { GeneratedUniffiLibraryPlaybackGateway.open(databasePath) }
            val details = runCatching { GeneratedUniffiLibraryDetailsGateway.open(databasePath) }
            val mutations = runCatching { GeneratedUniffiLibraryMutationGateway.open(databasePath) }
            val sources = runCatching {
                MainActivityDependencyOverrides.createSourceAnalysis()
                    ?: GeneratedUniffiSourceAnalysisGateway.open()
            }
            // A resolver startup failure previously became a permanent, silent,
            // disabled Analyze button. Keep the exception in logcat (no user URL
            // has been processed yet) and publish only its non-sensitive type.
            sources.exceptionOrNull()?.let { failure ->
                Log.e("OfflineYTPlayer", "Source resolver initialization failed", failure)
            }
            // Publish the independent source resolver immediately. Holding it until
            // core database reconciliation, library queries, or download metadata
            // complete can strand Analyze on slower or damaged installations.
            runOnUiThread {
                if (!isDestroyed && !isFinishing) {
                    sourceAnalysisGateway = sources.getOrNull()
                    sourceGatewayStartupError = sources.exceptionOrNull()?.let { failure ->
                        "Video source resolver failed to start (${failure.javaClass.simpleName}). Analyze is unavailable in this build."
                    }
                }
            }
            val presentations = runCatching { DownloadPresentationGateway.open(databasePath) }
            val openedCore = core.getOrNull()
            val startupFailure = openedCore?.let(StartupReconciliationGate::reconcileOnce)
            val initialPlaybackAssets = if (startupFailure == null) {
                runCatching { playback.getOrNull()?.listPlaybackAssets() }.getOrNull()
            } else null
            val initialTitles = if (startupFailure == null) {
                runCatching { presentations.getOrThrow().titlesByJobId() }
            } else {
                null
            }
            val initialLibrary = when {
                core.isFailure -> LibraryScreenState.Failed(SourceMetadataPolicy.diagnostic(core.exceptionOrNull().safeUiMessage()))
                startupFailure != null -> LibraryScreenState.Failed(startupFailure.startupReconciliationDiagnostic())
                else -> openedCore!!.readInitialLibraryStateSafely(uiState.libraryQuery, libraryRoot, initialPlaybackAssets)
            }
            val initialDownloads = when {
                core.isFailure -> DownloadsScreenState.Failed(SourceMetadataPolicy.diagnostic(core.exceptionOrNull().safeUiMessage()))
                startupFailure != null -> DownloadsScreenState.Failed(startupFailure.startupReconciliationDiagnostic())
                initialTitles == null -> DownloadsScreenState.Failed("Download metadata is unavailable until startup reconciliation completes.")
                initialTitles.isFailure -> DownloadsScreenState.Failed("Download presentation metadata is unavailable.")
                else -> openedCore!!.readInitialDownloadsStateSafely(initialTitles.getOrThrow())
            }
            if (isFinishing || isDestroyed) {
                core.getOrNull()?.close(); controls.getOrNull()?.close(); playback.getOrNull()?.close(); details.getOrNull()?.close(); mutations.getOrNull()?.close(); sources.getOrNull()?.close()
                return@execute
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    core.getOrNull()?.close(); controls.getOrNull()?.close(); playback.getOrNull()?.close(); details.getOrNull()?.close(); mutations.getOrNull()?.close(); sources.getOrNull()?.close()
                    return@runOnUiThread
                }
                uiState.libraryState = initialLibrary
                uiState.downloadsState = initialDownloads
                coreGateway = core.getOrNull()
                downloadControlGateway = controls.getOrNull()?.let { controlsGateway ->
                    SchedulingDownloadControlGateway(
                        delegate = controlsGateway,
                        scheduler = AndroidDownloadExecutionScheduler(applicationContext),
                        settingsSnapshot = { settingsSnapshot },
                    )
                }
                downloadSchedulerStarting = false
                libraryPlaybackGateway = playback.getOrNull()
                libraryDetailsGateway = details.getOrNull()
                libraryMutationGateway = mutations.getOrNull()
                sourceAnalysisGateway = sources.getOrNull()
                sourceGatewayStartupError = sources.exceptionOrNull()?.let { failure ->
                    "Video source resolver failed to start (${failure.javaClass.simpleName}). Analyze is unavailable in this build."
                }
                downloadPresentationGateway = presentations.getOrNull()
                coreGateway?.takeIf { startupFailure == null }?.let { gateway ->
                    stateRefresher = AppStateRefresher(
                        gateway = gateway,
                        onLibrary = { result ->
                            // Capture before blocking FFI so a stop/restart cannot publish an old result.
                            val token = statePublicationGate.capture()
                            if (token != null) {
                                val playbackResult = runCatching { libraryPlaybackGateway?.listPlaybackAssets() }.getOrNull()
                                runOnUiThread {
                                    if (!isDestroyed && statePublicationGate.permits(token)) {
                                        uiState.libraryState = result.toLibraryScreenState(libraryRoot, playbackResult)
                                    }
                                }
                            }
                        },
                        onDownloads = { result ->
                            val token = statePublicationGate.capture()
                            // Use successive durable queue samples on a monotonic clock.
                            // Estimates remain transient and are never fabricated in persistence.
                            val rates = downloadMetricsTracker.observe(result.value.orEmpty(), SystemClock.elapsedRealtime())
                            if (token != null) {
                                val titles = runCatching {
                                    checkNotNull(downloadPresentationGateway) { "Download presentation gateway is unavailable" }
                                        .titlesByJobId()
                                }
                                runOnUiThread {
                                    if (!isDestroyed && statePublicationGate.permits(token)) {
                                        uiState.downloadsState = titles.fold(
                                            onSuccess = {
                                                result.toDownloadsScreenState(
                                                    it,
                                                    rates,
                                                    waitingLabel = DownloadWaitPolicy.label(
                                                        if (settingsSnapshot.wifiOnlyDownloads) DownloadNetworkPreference.WifiOnly
                                                        else DownloadNetworkPreference.AnyNetwork,
                                                        downloadConnectivity,
                                                    ),
                                                )
                                            },
                                            onFailure = { DownloadsScreenState.Failed("Download presentation metadata is unavailable.") },
                                        )
                                    }
                                }
                            }
                        },
                        libraryQuery = { uiState.libraryQuery },
                    ).also { if (activityStarted) it.start() }
                    startupReconciled = true
                    if (activityStarted) recoverWaitingDownloads()
                }
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (!DownloadNotificationPermissionPolicy.requiresRuntimePermission(Build.VERSION.SDK_INT)) return
        val permissionState = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
        if (permissionState == PackageManager.PERMISSION_GRANTED) {
            DownloadNotificationPermissionStateStore.recordGrantState(this, true)
            return
        }
        DownloadNotificationPermissionStateStore.recordGrantState(this, false)
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}


internal fun AppCoreGateway.readInitialLibraryStateSafely(
    query: String?,
    libraryRoot: File,
    assets: CoreGatewayResult<List<CoreLibraryPlaybackAsset>>?,
): LibraryScreenState = runCatching {
    listLibrary(query).toLibraryScreenState(libraryRoot, assets)
}.getOrElse { LibraryScreenState.Failed("Library repository data is unavailable.") }

internal fun AppCoreGateway.readInitialDownloadsStateSafely(
    titlesByJobId: Map<String, String>,
): DownloadsScreenState = runCatching {
    listDownloadQueue().toDownloadsScreenState(titlesByJobId)
}.getOrElse { DownloadsScreenState.Failed("Download queue data is unavailable.") }

internal fun CoreGatewayResult<List<CoreLibraryItem>>.toLibraryScreenState(
    libraryRoot: File,
    playbackAssets: CoreGatewayResult<List<CoreLibraryPlaybackAsset>>? = null,
): LibraryScreenState {
    error?.let { return LibraryScreenState.Failed(SourceMetadataPolicy.diagnostic(it.message)) }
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
    return LibraryScreenState.Ready(libraryItems.map { item ->
        val playback = playbackByItemId[item.itemId]
        LibraryRowModel(
            id = item.itemId,
            title = SourceMetadataPolicy.title(item.displayTitle),
            detail = item.libraryDetail(playback),
            quality = SourceMetadataPolicy.qualityLabel(item.qualityLabel),
            completed = item.completed && playback?.playable == true,
            videoPath = playback?.takeIf { it.playable }?.videoRelativePath?.let { safeLocalPlaybackPath(libraryRoot, it) ?: return LibraryScreenState.Failed("Library playback asset path is invalid.") },
            audioPath = playback?.takeIf { it.playable }?.audioRelativePath?.let { safeLocalPlaybackPath(libraryRoot, it) ?: return LibraryScreenState.Failed("Library playback asset path is invalid.") },
            subtitleTracks = playback?.takeIf { it.playable }?.subtitleTracks.orEmpty().map { track ->
                LocalSubtitleTrack(
                    path = safeLocalPlaybackPath(libraryRoot, track.relativePath) ?: return LibraryScreenState.Failed("Library subtitle asset path is invalid."),
                    language = track.language,
                    label = track.language,
                    mimeType = track.mimeType,
                )
            },
            resumePositionMs = item.playbackPositionMs,
            durationMs = item.durationMs,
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
): DownloadsScreenState {
    error?.let { return DownloadsScreenState.Failed(SourceMetadataPolicy.diagnostic(it.message)) }
    val snapshots = value ?: return DownloadsScreenState.Failed("Download queue data is unavailable.")
    if (snapshots.any { it.jobId.isBlank() } ||
        snapshots.map { it.jobId }.toSet().size != snapshots.size
    ) {
        return DownloadsScreenState.Failed("Download queue identity metadata is invalid.")
    }
    if (snapshots.any { titlesByJobId[it.jobId].isNullOrBlank() }) {
        return DownloadsScreenState.Failed("Download presentation metadata is unavailable.")
    }
    return DownloadsScreenState.Ready(snapshots.map { snapshot ->
        val total = snapshot.totalBytes
        val percent = total?.takeIf { it > 0L }?.let { boundedDownloadPercent(snapshot.bytesDownloaded, it) }
        DownloadRowModel(
            id = snapshot.jobId,
            title = SourceMetadataPolicy.title(checkNotNull(titlesByJobId[snapshot.jobId])),
            state = snapshot.state.toUiState(),
            percent = percent,
            // Human units, like the Library ("540 MB of 1.2 GB"); raw counters stay in Details.
            size = if (total == null || total <= 0L) DisplayFormat.bytes(snapshot.bytesDownloaded) else "${DisplayFormat.bytes(snapshot.bytesDownloaded)} of ${DisplayFormat.bytes(total)}",
            error = snapshot.lastError?.message?.let(SourceMetadataPolicy::diagnostic),
            speedLabel = formatDownloadSpeed(liveMetrics[snapshot.jobId]),
            etaLabel = formatDownloadEta(liveMetrics[snapshot.jobId]),
            waitingLabel = when (snapshot.state) {
                CoreDownloadState.RETRY_WAIT -> waitingLabel
                // A new download held back by the network setting has not started; without a
                // label it read "1 downloading · 0 B" (A54 2026-12-15, Wi-Fi off, Wi-Fi only).
                // A queued item on an allowed network is about to start, so no label.
                CoreDownloadState.QUEUED -> waitingLabel.takeIf { it != DownloadWaitPolicy.WaitingToRetry }
                else -> null
            },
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

private fun CoreGatewayError.startupReconciliationDiagnostic(): String =
    SourceMetadataPolicy.diagnostic("Startup reconciliation failed: $message")

private fun Throwable?.safeUiMessage(): String = this?.message?.take(256) ?: this?.javaClass?.simpleName ?: "Unknown core startup failure"
