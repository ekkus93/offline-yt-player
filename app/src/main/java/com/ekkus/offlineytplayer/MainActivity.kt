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
import com.ekkus.offlineytplayer.playback.AudioTrackNames
import com.ekkus.offlineytplayer.playback.LocalSubtitleTrack
import com.ekkus.offlineytplayer.playback.SharedPreferencesAudioNameMemory
import com.ekkus.offlineytplayer.resilience.CorruptionRecoveryPolicy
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
        AudioTrackNames.memory = SharedPreferencesAudioNameMemory(applicationContext)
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
        showLoadingForARetry()
        bootstrapProductionUi()
    }

    /**
     * After Retry on a temporary condition the state from before would otherwise stay on screen,
     * with its button, until this startup is done.
     */
    private fun showLoadingForARetry() {
        if ((uiState.libraryState as? LibraryScreenState.Failed)?.temporary == true) {
            uiState.libraryState = LibraryScreenState.Loading
        }
        if ((uiState.downloadsState as? DownloadsScreenState.Failed)?.temporary == true) {
            uiState.downloadsState = DownloadsScreenState.Loading
        }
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
            // A database that is in use would hold up every further open for as long again,
            // and fail each: Retry starts all of this over.
            val busy = CorruptionRecoveryPolicy.isTemporary(core.exceptionOrNull())
            fun <T> unlessBusy(open: () -> T): Result<T> =
                if (busy) Result.failure(checkNotNull(core.exceptionOrNull())) else runCatching(open)
            val controls = unlessBusy {
                MainActivityDependencyOverrides.createDownloadControl(databasePath)
                    ?: GeneratedUniffiDownloadControlGateway.open(databasePath)
            }
            val playback = unlessBusy { GeneratedUniffiLibraryPlaybackGateway.open(databasePath) }
            val details = unlessBusy { GeneratedUniffiLibraryDetailsGateway.open(databasePath) }
            val mutations = unlessBusy { GeneratedUniffiLibraryMutationGateway.open(databasePath) }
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
            val presentations = unlessBusy { DownloadPresentationGateway.open(databasePath) }
            val openedCore = core.getOrNull()
            val startupFailure = openedCore?.let(StartupReconciliationGate::reconcileOnce)
            val initialPlaybackAssets = if (startupFailure == null) {
                runCatching { playback.getOrNull()?.listPlaybackAssets() }.getOrNull()
            } else null
            val initialAudio = if (startupFailure == null) {
                runCatching { playback.getOrNull()?.listAudioInventory(libraryRoot.absolutePath) }.getOrNull()
            } else null
            val initialSubtitles = if (startupFailure == null) {
                runCatching { playback.getOrNull()?.listSubtitleInventory(libraryRoot.absolutePath) }.getOrNull()
            } else null
            val initialTitles = if (startupFailure == null) {
                runCatching { presentations.getOrThrow().titlesByJobId() }
            } else {
                null
            }
            val initialLibrary = when {
                core.isFailure -> LibraryScreenState.Failed(SourceMetadataPolicy.diagnostic(core.exceptionOrNull().safeUiMessage()), busy)
                startupFailure != null -> LibraryScreenState.Failed(
                    startupFailure.startupReconciliationDiagnostic(), CorruptionRecoveryPolicy.isTemporary(startupFailure),
                )
                else -> openedCore!!.readInitialLibraryStateSafely(uiState.libraryQuery, libraryRoot, initialPlaybackAssets, initialAudio, initialSubtitles)
            }
            val initialDownloads = when {
                core.isFailure -> DownloadsScreenState.Failed(SourceMetadataPolicy.diagnostic(core.exceptionOrNull().safeUiMessage()), busy)
                startupFailure != null -> DownloadsScreenState.Failed(
                    startupFailure.startupReconciliationDiagnostic(), CorruptionRecoveryPolicy.isTemporary(startupFailure),
                )
                initialTitles == null -> DownloadsScreenState.Failed("Download metadata is unavailable until startup reconciliation completes.")
                initialTitles.isFailure -> DownloadsScreenState.Failed("Download presentation metadata is unavailable.")
                else -> openedCore!!.readInitialDownloadsStateSafely(
                    initialTitles.getOrThrow(), libraryRoot, initialAudio, initialSubtitles,
                )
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
                        libraryRoot = libraryRoot.absolutePath,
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
                                val audioResult = runCatching {
                                    libraryPlaybackGateway?.listAudioInventory(libraryRoot.absolutePath)
                                }.getOrNull()
                                val subtitleResult = runCatching {
                                    libraryPlaybackGateway?.listSubtitleInventory(libraryRoot.absolutePath)
                                }.getOrNull()
                                runOnUiThread {
                                    if (!isDestroyed && statePublicationGate.permits(token)) {
                                        uiState.libraryState = result.toLibraryScreenState(libraryRoot, playbackResult, audioResult, subtitleResult)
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
                                // A row for one added file is named from its own video's
                                // inventory, read only while such a row is listed.
                                val snapshots = result.value.orEmpty()
                                val audioNames = if (snapshots.any { it.audioLanguage != null }) {
                                    runCatching {
                                        libraryPlaybackGateway?.listAudioInventory(libraryRoot.absolutePath)
                                    }.getOrNull()
                                } else null
                                val subtitleNames = if (snapshots.any { it.subtitles != null }) {
                                    runCatching {
                                        libraryPlaybackGateway?.listSubtitleInventory(libraryRoot.absolutePath)
                                    }.getOrNull()
                                } else null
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
                                                    libraryRoot = libraryRoot,
                                                    audioInventory = audioNames,
                                                    subtitleInventory = subtitleNames,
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
