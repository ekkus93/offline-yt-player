package com.ekkus.offlineytplayer.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.ekkus.offlineytplayer.MainActivity
import com.ekkus.offlineytplayer.coregateway.CoreDownloadSnapshot
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiCoreGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiDownloadControlGateway
import com.ekkus.offlineytplayer.settings.SharedPreferencesAppSettingsStore
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

internal enum class DownloadNetworkPreference {
    AnyNetwork,
    WifiOnly,
}

internal enum class DownloadConnectivity {
    None,
    Metered,
    Unmetered,
    UnmeteredNonWifi,
}

internal enum class DownloadNetworkDecision {
    Allow,
    PauseForConnectivity,
}

internal object DownloadNetworkPolicy {

    fun decision(
        preference: DownloadNetworkPreference,
        connectivity: DownloadConnectivity,
    ): DownloadNetworkDecision = when (preference) {
        DownloadNetworkPreference.AnyNetwork -> when (connectivity) {
            DownloadConnectivity.None -> DownloadNetworkDecision.PauseForConnectivity
            DownloadConnectivity.Metered,
            DownloadConnectivity.Unmetered,
            DownloadConnectivity.UnmeteredNonWifi,
            -> DownloadNetworkDecision.Allow
        }
        DownloadNetworkPreference.WifiOnly -> when (connectivity) {
            DownloadConnectivity.Unmetered -> DownloadNetworkDecision.Allow
            DownloadConnectivity.None,
            DownloadConnectivity.Metered,
            DownloadConnectivity.UnmeteredNonWifi,
            -> DownloadNetworkDecision.PauseForConnectivity
        }
    }
}

internal object DownloadServicePolicy {
    const val ChannelId = "offline_downloads"
    const val NotificationId = 4100
    const val DefaultConcurrentDownloads = 2

    /**
     * The maximum is owned by the portable core and exported through UniFFI. Android deliberately
     * has no duplicate maximum constant; generated binding verification in CI is the contract that
     * makes [ffiMaxConcurrentDownloads] available to the platform integration layer.
     */
    fun concurrentDownloads(requested: Int, coreMaximum: Int): Int =
        requested.coerceIn(1, coreMaximum)
}

internal object DownloadForegroundServiceInventory {
    const val RetainedDataSyncService = "com.ekkus.offlineytplayer.downloads.DownloadForegroundService"
    const val RetainedMediaProcessingServices = 0
}

internal object DownloadForegroundTimeoutStore {
    private const val PreferencesName = "download_foreground_timeout"
    private const val LastStartIdKey = "last_start_id"
    private const val LastForegroundServiceTypeKey = "last_foreground_service_type"
    private const val TimeoutCountKey = "timeout_count"

    fun persistTimeout(
        context: Context,
        startId: Int,
        foregroundServiceType: Int,
    ) {
        val preferences = context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
        preferences.edit()
            .putInt(LastStartIdKey, startId)
            .putInt(LastForegroundServiceTypeKey, foregroundServiceType)
            .putInt(TimeoutCountKey, preferences.getInt(TimeoutCountKey, 0) + 1)
            // onTimeout immediately stops the service; disk durability must not depend
            // on an asynchronous apply() that can outlive the process.
            .commit()
    }
}

internal enum class DownloadTimeoutStep {
    PersistState,
    StopNativeWork,
    StopForeground,
    StopSelf,
}

/**
 * The ordered body of [DownloadForegroundService.onTimeout]. State must be durable
 * before the service is stopped, and native work must be signalled before the
 * foreground state is dropped. [observer] is a test seam; it is null in production.
 */
internal object DownloadForegroundTimeoutSequence {
    fun run(
        persist: () -> Unit,
        stopNativeWork: () -> Unit,
        stopForeground: () -> Unit,
        stopSelf: () -> Unit,
        observer: ((DownloadTimeoutStep) -> Unit)? = null,
    ) {
        persist()
        observer?.invoke(DownloadTimeoutStep.PersistState)
        stopNativeWork()
        observer?.invoke(DownloadTimeoutStep.StopNativeWork)
        stopForeground()
        observer?.invoke(DownloadTimeoutStep.StopForeground)
        stopSelf()
        observer?.invoke(DownloadTimeoutStep.StopSelf)
    }
}

/** Immediate handoff is legal only after the worker actually claimed executable work. */
internal object ForegroundWorkerRelaunchPolicy {
    fun shouldRelaunch(
        claimed: Boolean,
        state: CoreDownloadState?,
        decision: DownloadNetworkDecision,
        deferredReconnect: Boolean = false,
    ): Boolean =
        (claimed || deferredReconnect) &&
            state == CoreDownloadState.QUEUED &&
            decision == DownloadNetworkDecision.Allow
}

/**
 * The foreground service owns the only connectivity observer on this path. Stopping
 * while work still waits for the network would leave nothing to see it return.
 */
internal object ForegroundServiceStopPolicy {
    fun keepWaitingForConnectivity(
        state: CoreDownloadState?,
        decision: DownloadNetworkDecision,
        pausedByConnectivity: Boolean,
    ): Boolean = when (state) {
        CoreDownloadState.PAUSED -> pausedByConnectivity
        CoreDownloadState.QUEUED,
        CoreDownloadState.RETRY_WAIT,
        -> decision == DownloadNetworkDecision.PauseForConnectivity
        else -> false
    }
}

/**
 * Before API 34 nothing but this service retries a RETRY_WAIT job: there is no
 * rescheduled job. Relaunch the worker when the core's retry time arrives. The
 * floor keeps an early, unclaimed relaunch from spinning, and the ceiling bounds
 * a retry time skewed by a clock change. A worker that claimed nothing although the
 * retry time had passed cannot run the job at all (the core refused it or failed
 * before claiming): relaunching it again would loop every [MinDelayMs] forever.
 */
internal object ForegroundRetryWaitPolicy {
    const val MinDelayMs = 500L
    const val MaxDelayMs = 60_000L

    fun relaunchDelayMs(
        state: CoreDownloadState?,
        decision: DownloadNetworkDecision,
        retryAtEpochMs: Long?,
        nowEpochMs: Long,
        claimed: Boolean = true,
    ): Long? {
        if (state != CoreDownloadState.RETRY_WAIT || decision != DownloadNetworkDecision.Allow) return null
        val untilRetry = (retryAtEpochMs ?: nowEpochMs) - nowEpochMs
        if (!claimed && untilRetry <= 0) return null
        return (untilRetry + MinDelayMs).coerceIn(MinDelayMs, MaxDelayMs)
    }
}

/**
 * The service tracks one active download. A schedule for a second item replaces the
 * first, so when the active one settles, carry on with another waiting download instead
 * of stopping. An item is handed off again only after its worker claimed it: two QUEUED
 * items the worker cannot claim must not ping-pong forever, but a runnable download that a
 * newer schedule displaced (and that then went to RETRY_WAIT) must not be stranded either.
 */
internal object ForegroundQueueHandoffPolicy {
    /** A claimed item is runnable, so a later handoff to it is legitimate again. */
    fun recordSettlement(handedOff: MutableSet<String>, itemId: String, claimed: Boolean) {
        if (claimed) handedOff -= itemId
    }

    fun nextWaitingItem(
        currentItemId: String,
        snapshots: List<CoreDownloadSnapshot>,
        alreadyHandedOff: Set<String>,
    ): String? = snapshots.firstOrNull { snapshot ->
        snapshot.jobId != currentItemId &&
            snapshot.jobId !in alreadyHandedOff &&
            (snapshot.state == CoreDownloadState.QUEUED || snapshot.state == CoreDownloadState.RETRY_WAIT)
    }?.jobId
}

/**
 * Foreground-service network callbacks and worker settlement execute on plain
 * threads. An uncaught gateway/SQLite exception on those threads would crash
 * the entire Android process. Keep the durable queue authoritative and report
 * only a fixed, non-sensitive warning; startup reconciliation owns recovery.
 */
internal fun runForegroundServiceTaskSafely(
    action: () -> Unit,
    onFailure: () -> Unit,
): Boolean = try {
    action()
    true
} catch (_: Exception) {
    onFailure()
    false
}

class DownloadForegroundService : Service() {
    private val workerRunning = AtomicBoolean(false)
    // An eligible network callback can arrive while the previous native worker
    // is still unwinding a durable PAUSED transfer. Remember exactly one
    // reconnect handoff; an unclaimed stale job must not hot-loop.
    // Accessed only under the synchronized connectivity/settlement callbacks.
    private var deferredReconnectWhileWorkerRunning = false
    // Network-paused work may still be blocked in native HTTP I/O. Stop that
    // attempt cooperatively so its durable PAUSED state can be resumed when
    // connectivity becomes eligible again. Unlike workerOwnership.stop(), this
    // does not permanently stop the foreground service.
    @Volatile private var activeWorkerExecution: DownloadWorkerExecution? = null
    private val workerOwnership = ForegroundWorkerOwnership(
        onStopFailure = {
            android.util.Log.w(
                "OfflineYTDownload",
                "Foreground native stop signal failed; durable recovery required",
            )
        },
    )
    private val controlExecutor: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "offline-yt-notification-controls").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    // Items this service run already switched to (ForegroundQueueHandoffPolicy).
    // Accessed only under the synchronized settlement callback.
    private val handedOffItems = mutableSetOf<String>()
    // At most one pending RETRY_WAIT relaunch; removed when the service is destroyed.
    private var pendingRetryRelaunch: Runnable? = null
    // Start commands seen so far, so a settlement never stops the service out from under a
    // newer one (stopWhenIdle). Written on the main thread only.
    @Volatile private var latestStartId = 0
    private var latestWorkStartId = 0
    private var stopRefused = false
    @Volatile private var serviceDestroyed = false
    @Volatile private var activeQueueItemId: String? = null
    @Volatile private var activeNetworkPreference = DownloadNetworkPreference.AnyNetwork
    @Volatile private var lastConnectivity = DownloadConnectivity.None
    @Volatile private var lastNetworkDecision = DownloadNetworkDecision.PauseForConnectivity
    private lateinit var connectivityPauseRegistry: SharedPreferencesDownloadConnectivityPauseRegistry
    private var connectivityObserver: Closeable? = null
    private var settingsStore: SharedPreferencesAppSettingsStore? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        connectivityPauseRegistry = SharedPreferencesDownloadConnectivityPauseRegistry(this)
        settingsStore = SharedPreferencesAppSettingsStore.open(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (workerOwnership.isStopped) return START_NOT_STICKY
        val queueItemId = intent?.getStringExtra(EXTRA_QUEUE_ITEM_ID)
        latestStartId = startId
        val bringsWork = intent?.action == ACTION_RESUME ||
            intent?.action == ACTION_CONNECTIVITY_RETRY ||
            intent?.action == ACTION_SCHEDULE_WORK
        if (bringsWork) {
            latestWorkStartId = startId
            stopRefused = false
        }
        when (intent?.action) {
            ACTION_STOP -> {
                workerOwnership.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                queueItemId?.let(connectivityPauseRegistry::clearPausedByConnectivity)
                dispatchControlActionOffMain(intent)
            }
            ACTION_RESUME -> {
                queueItemId?.let(connectivityPauseRegistry::clearPausedByConnectivity)
                configureActiveWork(intent, queueItemId)
                dispatchControlActionOffMain(intent, activateObserverOnSuccess = true)
            }
            ACTION_CANCEL -> {
                queueItemId?.let(connectivityPauseRegistry::clearPausedByConnectivity)
                dispatchControlActionOffMain(intent)
            }
            ACTION_CONNECTIVITY_RETRY,
            ACTION_SCHEDULE_WORK,
            -> configureActiveWork(intent, queueItemId)
        }
        startForeground(DownloadServicePolicy.NotificationId, activeNotification(queueItemId))
        if (
            intent?.action == ACTION_SCHEDULE_WORK ||
            intent?.action == ACTION_CONNECTIVITY_RETRY
        ) {
            ensureConnectivityObserver()
        }
        // A pause or cancel that was still on its way when the queue ran out: nothing else
        // will stop the service now. Its queued control action still runs after the stop.
        if (stopRefused && !bringsWork) stopSelfResult(startId)
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        DownloadForegroundTimeoutSequence.run(
            persist = {
                DownloadForegroundTimeoutStore.persistTimeout(
                    context = this,
                    startId = startId,
                    foregroundServiceType = fgsType,
                )
            },
            // A stopped dataSync service must not leave its native transfer running.
            // Rust settles the claimed attempt as retryable without user cancellation.
            stopNativeWork = workerOwnership::stop,
            stopForeground = { stopForeground(STOP_FOREGROUND_REMOVE) },
            stopSelf = { stopSelf(startId) },
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        serviceDestroyed = true
        pendingRetryRelaunch?.let(mainHandler::removeCallbacks)
        pendingRetryRelaunch = null
        workerOwnership.stop()
        controlExecutor.shutdown()
        connectivityObserver?.close()
        connectivityObserver = null
        settingsStore?.close()
        settingsStore = null
        super.onDestroy()
        serviceDestroyedObserverForTesting?.invoke()
    }

    private fun configureActiveWork(intent: Intent?, queueItemId: String?) {
        if (queueItemId.isNullOrBlank()) return
        activeQueueItemId = queueItemId
        activeNetworkPreference = intent?.getStringExtra(EXTRA_NETWORK_PREFERENCE)
            ?.let { encoded ->
                DownloadNetworkPreference.values().firstOrNull { it.name == encoded }
            }
            ?: settingsStore?.snapshot()?.let { settings ->
                if (settings.wifiOnlyDownloads) {
                    DownloadNetworkPreference.WifiOnly
                } else {
                    DownloadNetworkPreference.AnyNetwork
                }
            }
            ?: DownloadNetworkPreference.AnyNetwork
    }

    private fun launchGuardedServiceTask(action: () -> Unit) {
        Thread({
            runForegroundServiceTaskSafely(
                action = action,
                onFailure = {
                    android.util.Log.w(
                        "OfflineYTDownload",
                        "Foreground download callback failed; durable recovery required",
                    )
                },
            )
        }, "offline-yt-foreground-worker").start()
    }

    private fun ensureConnectivityObserver() {
        if (workerOwnership.isStopped || serviceDestroyed) return
        if (connectivityObserver != null) {
            // A registered callback does not replay its current network state for a new
            // schedule/resume intent. Kick durable work using the last observed state.
            launchGuardedServiceTask { handleConnectivityChange(lastConnectivity) }
            return
        }
        val handleChange: (DownloadConnectivity) -> Unit = { connectivity ->
            lastConnectivity = connectivity
            lastNetworkDecision = DownloadNetworkPolicy.decision(activeNetworkPreference, connectivity)
            launchGuardedServiceTask { handleConnectivityChange(connectivity) }
        }
        connectivityObserver = connectivityObserverFactoryForTesting?.invoke(this, handleChange)
            ?: AndroidDownloadConnectivityObserver(
                context = this,
                onConnectivityChanged = handleChange,
            ).also { it.start() }
    }

    @Synchronized
    private fun handleConnectivityChange(connectivity: DownloadConnectivity) {
        if (workerOwnership.isStopped || serviceDestroyed) return
        // ConnectivityManager callbacks are ordered, but each event is dispatched onto a
        // separate worker thread. Ignore a superseded event rather than letting an old
        // network-loss task pause a transfer after a newer eligible-network callback.
        if (connectivity != lastConnectivity) {
            logTransition("connectivity $connectivity superseded by $lastConnectivity")
            return
        }
        val queueItemId = activeQueueItemId ?: return
        val decision = DownloadNetworkPolicy.decision(activeNetworkPreference, connectivity)
        lastNetworkDecision = decision
        logTransition("connectivity $connectivity decision=$decision workerRunning=${workerRunning.get()}")

        // Never resume a connectivity pause before the active transfer thread has observed the
        // durable PAUSED state and returned. Resuming too early could race the worker's pause check.
        if (decision == DownloadNetworkDecision.Allow && workerRunning.get()) {
            deferredReconnectWhileWorkerRunning = true
            return
        }

        runConnectivityCoordinator(connectivity)
        if (decision == DownloadNetworkDecision.PauseForConnectivity) {
            // The coordinator has durably paused the queue. A blocked native
            // network operation must unwind; otherwise an eligible-network
            // callback while workerRunning=true gets deferred indefinitely.
            // Rust prioritizes a durable Pause over a platform stop, so no
            // user cancellation or false completion is recorded here.
            activeWorkerExecution?.requestStop()
        } else {
            launchWorkerIfEligible(queueItemId)
        }
    }

    private fun runConnectivityCoordinator(
        connectivity: DownloadConnectivity,
    ): DownloadConnectivityCoordinatorReport {
        val databasePath = downloadDatabasePath()
        return GeneratedUniffiCoreGateway.open(databasePath).use { core ->
            GeneratedUniffiDownloadControlGateway.open(databasePath).use { controls ->
                DownloadConnectivityCoordinator(
                    coreGateway = core,
                    controlGateway = controls,
                    networkPreference = { activeNetworkPreference },
                    connectivityPauseRegistry = connectivityPauseRegistry,
                ).onConnectivityChanged(connectivity)
            }
        }
    }

    private fun launchWorkerIfEligible(queueItemId: String) {
        if (workerOwnership.isStopped || serviceDestroyed) return
        if (lastNetworkDecision != DownloadNetworkDecision.Allow) {
            logTransition("worker launch skipped: decision=$lastNetworkDecision")
            return
        }
        if (!workerRunning.compareAndSet(false, true)) {
            logTransition("worker launch skipped: worker already running")
            return
        }
        logTransition("worker launched")

        val execution = DownloadWorkerExecution()
        val stopWorker: () -> Unit = { execution.requestStop() }
        if (!workerOwnership.tryBegin(stopWorker)) {
            workerRunning.set(false)
            return
        }
        activeWorkerExecution = execution
        launchGuardedServiceTask {
            var claimed = false
            try {
                if (!workerOwnership.isStopped) {
                    claimed = execution.execute(this, queueItemId)
                }
            } finally {
                workerOwnership.finish(stopWorker)
                activeWorkerExecution = null
                workerRunning.set(false)
                if (!workerOwnership.isStopped) {
                    settleWorkerAfterExecution(queueItemId, claimed)
                }
            }
        }
    }

    @Synchronized
    private fun settleWorkerAfterExecution(queueItemId: String, claimed: Boolean) {
        if (workerOwnership.isStopped || serviceDestroyed) return
        // Read before the queue: a command delivered from here on may be for work not seen below.
        val startIdAtEntry = latestStartId
        // Before the displaced-item return below: a displaced item that settled in
        // RETRY_WAIT must stay eligible for the next handoff (review 2026-12-15).
        ForegroundQueueHandoffPolicy.recordSettlement(handedOffItems, queueItemId, claimed)
        if (activeQueueItemId != queueItemId) {
            deferredReconnectWhileWorkerRunning = false
            // A newer schedule/resume command can replace the active job while the previous
            // worker is still running. Its observer-reuse kick sees workerRunning=true and
            // cannot dispatch yet; hand off once the previous worker releases that guard.
            // Re-evaluate the current connectivity policy rather than assuming it is allowed.
            handleConnectivityChange(lastConnectivity)
            return
        }

        // Settle against one connectivity snapshot. Callback threads update the
        // volatile fields before their handler runs, so reading them again below could
        // resume on Allow, then skip the relaunch on Pause and stop the service with the
        // job QUEUED and no observer left (API 29 E2E, 2026-12-14).
        val connectivity = lastConnectivity
        val decision = DownloadNetworkPolicy.decision(activeNetworkPreference, connectivity)
        if (
            decision == DownloadNetworkDecision.PauseForConnectivity &&
            currentDownloadState(queueItemId)?.let { state ->
                state == CoreDownloadState.QUEUED ||
                    state == CoreDownloadState.RESOLVING ||
                    state == CoreDownloadState.DOWNLOADING ||
                    state == CoreDownloadState.RETRY_WAIT ||
                    state == CoreDownloadState.VERIFYING
            } == true
        ) {
            runConnectivityCoordinator(connectivity)
        }

        var snapshot = currentDownloadSnapshot(queueItemId)
        var state = snapshot?.state
        if (
            state == CoreDownloadState.PAUSED &&
            connectivityPauseRegistry.wasPausedByConnectivity(queueItemId) &&
            decision == DownloadNetworkDecision.Allow
        ) {
            runConnectivityCoordinator(connectivity)
            snapshot = currentDownloadSnapshot(queueItemId)
            state = snapshot?.state
        }

        // Consume the deferred OS-reconnect handoff before starting a worker:
        // one failed/stale attempt must never schedule itself indefinitely.
        val reconnectWasDeferred = deferredReconnectWhileWorkerRunning
        deferredReconnectWhileWorkerRunning = false
        logTransition(
            "worker settled claimed=$claimed state=$state decision=$decision " +
                "deferredReconnect=$reconnectWasDeferred",
        )
        if (
            ForegroundWorkerRelaunchPolicy.shouldRelaunch(
                claimed = claimed,
                state = state,
                decision = decision,
                deferredReconnect = reconnectWasDeferred,
            )
        ) {
            launchWorkerIfEligible(queueItemId)
            return
        }
        val retryDelayMs = ForegroundRetryWaitPolicy.relaunchDelayMs(
            state = state,
            decision = decision,
            retryAtEpochMs = snapshot?.retryAtEpochMs,
            nowEpochMs = System.currentTimeMillis(),
            claimed = claimed,
        )
        if (retryDelayMs != null) {
            scheduleRetryRelaunch(queueItemId, retryDelayMs)
            return
        }
        // A no-claim result must not hot-loop on the same unexecutable/stale queue
        // identity. Leave durable state to the next legal scheduling/recovery event,
        // but keep observing while the job only waits for the network.
        if (
            ForegroundServiceStopPolicy.keepWaitingForConnectivity(
                state = state,
                decision = decision,
                pausedByConnectivity = connectivityPauseRegistry.wasPausedByConnectivity(queueItemId),
            )
        ) {
            logTransition("service waiting for connectivity with state=$state")
            return
        }

        val next = ForegroundQueueHandoffPolicy.nextWaitingItem(
            currentItemId = queueItemId,
            snapshots = currentDownloadQueue().orEmpty(),
            alreadyHandedOff = handedOffItems,
        )
        if (next != null) {
            handedOffItems += next
            activeQueueItemId = next
            logTransition("worker handoff to next waiting download after state=$state")
            launchWorkerIfEligible(next)
            return
        }
        logTransition("service stopping with state=$state")
        mainHandler.post { stopWhenIdle(startIdAtEntry) }
    }

    /**
     * Stop only if no start is pending. A bare stopSelf() from the worker thread brings the
     * service down under a pending startForegroundService(): its work is dropped, and if the
     * service had already left the foreground, Android kills the app for the startForeground()
     * that never comes. stopSelfResult() refuses while a newer start is on its way, and the
     * foreground state is left alone until the stop is accepted.
     */
    private fun stopWhenIdle(startIdAtSettlement: Int) {
        if (serviceDestroyed || workerOwnership.isStopped || workerRunning.get()) return
        if (latestWorkStartId > startIdAtSettlement) return
        if (stopSelfResult(latestStartId)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            stopRefused = true
        }
    }

    // Fixed-format state transitions only: enum names and booleans, never job ids, URLs,
    // paths or FFI messages (RMD-1302 log hygiene). Used to diagnose network-recovery runs.
    private fun logTransition(message: String) {
        android.util.Log.i("OfflineYTDownload", message)
    }

    private fun scheduleRetryRelaunch(queueItemId: String, delayMs: Long) {
        logTransition("worker retry scheduled delayMs=$delayMs")
        val relaunch = Runnable {
            launchGuardedServiceTask { relaunchAfterRetryWait(queueItemId) }
        }
        mainHandler.post {
            pendingRetryRelaunch?.let(mainHandler::removeCallbacks)
            if (serviceDestroyed) return@post
            pendingRetryRelaunch = relaunch
            mainHandler.postDelayed(relaunch, delayMs)
        }
    }

    @Synchronized
    private fun relaunchAfterRetryWait(queueItemId: String) {
        if (workerOwnership.isStopped || serviceDestroyed) return
        // A newer schedule owns the service now; its own settlement decides what runs.
        if (activeQueueItemId != queueItemId) return
        // If the network dropped meanwhile, the connectivity callback pauses the job and
        // the service keeps waiting (ForegroundServiceStopPolicy).
        launchWorkerIfEligible(queueItemId)
    }

    private fun currentDownloadState(queueItemId: String): CoreDownloadState? =
        currentDownloadSnapshot(queueItemId)?.state

    private fun currentDownloadSnapshot(queueItemId: String): CoreDownloadSnapshot? =
        currentDownloadQueue()?.firstOrNull { it.jobId == queueItemId }

    private fun currentDownloadQueue(): List<CoreDownloadSnapshot>? =
        try {
            GeneratedUniffiCoreGateway.open(downloadDatabasePath()).use { core ->
                core.listDownloadQueue().value
            }
        } catch (_: Exception) {
            // A stale service callback may run after its app-private DB has been
            // removed during recovery/reset or instrumentation teardown. Do not
            // crash the Android process from this background settlement thread.
            // Startup reconciliation is responsible for durable recovery if the
            // database becomes available again. Never log raw FFI diagnostics.
            android.util.Log.w("OfflineYTDownload", "Durable queue unavailable while settling worker")
            null
        }

    private fun dispatchControlActionOffMain(
        intent: Intent,
        activateObserverOnSuccess: Boolean = false,
    ) {
        // Service.onStartCommand runs on the Android main thread; the generated UniFFI
        // control gateway enforces an off-main contract. Serialized dispatch preserves
        // user notification action order without blocking foreground-service startup.
        controlExecutor.execute {
            val updated = dispatchControlAction(intent)
            if (updated && activateObserverOnSuccess) {
                mainHandler.post {
                    if (!serviceDestroyed) ensureConnectivityObserver()
                }
            }
        }
    }

    private fun dispatchControlAction(intent: Intent): Boolean = try {
        GeneratedUniffiDownloadControlGateway.open(downloadDatabasePath()).use { gateway ->
            DownloadForegroundControlDispatcher.dispatch(
                action = intent.action,
                queueItemId = intent.getStringExtra(EXTRA_QUEUE_ITEM_ID),
                gateway = gateway,
            )
        }
    } catch (_: RuntimeException) {
        false
    }

    private fun downloadDatabasePath(): String = File(filesDir, PRODUCTION_DATABASE_NAME).absolutePath

    private fun activeNotification(queueItemId: String?): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, DownloadServicePolicy.ChannelId)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Offline downloads")
            .setContentText("Download queue active")
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, 0, true)
            .addAction(android.R.drawable.ic_media_pause, "Pause", serviceAction(ACTION_PAUSE, 1, queueItemId))
            .addAction(android.R.drawable.ic_media_play, "Resume", serviceAction(ACTION_RESUME, 2, queueItemId))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", serviceAction(ACTION_CANCEL, 3, queueItemId))
            .build()
    }

    private fun serviceAction(action: String, requestCode: Int, queueItemId: String?): PendingIntent {
        val intent = Intent(this, DownloadForegroundService::class.java).setAction(action)
        if (!queueItemId.isNullOrBlank()) {
            intent.putExtra(EXTRA_QUEUE_ITEM_ID, queueItemId)
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    DownloadServicePolicy.ChannelId,
                    "Offline downloads",
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    companion object {
        // Instrumentation-only seam: a test can deliver the initial network state once,
        // then deliberately withhold subsequent callbacks to prove schedule-intent reuse.
        // Production always uses the real AndroidDownloadConnectivityObserver.
        @Volatile
        internal var connectivityObserverFactoryForTesting:
            ((Context, (DownloadConnectivity) -> Unit) -> Closeable)? = null

        @Volatile
        internal var serviceDestroyedObserverForTesting: (() -> Unit)? = null

        private const val PRODUCTION_DATABASE_NAME = "offline-yt-player.sqlite3"
        const val ACTION_PAUSE = "com.ekkus.offlineytplayer.download.PAUSE"
        const val ACTION_RESUME = "com.ekkus.offlineytplayer.download.RESUME"
        const val ACTION_CANCEL = "com.ekkus.offlineytplayer.download.CANCEL"
        const val ACTION_STOP = "com.ekkus.offlineytplayer.download.STOP"
        const val ACTION_CONNECTIVITY_RETRY = "com.ekkus.offlineytplayer.download.CONNECTIVITY_RETRY"
        const val ACTION_SCHEDULE_WORK = "com.ekkus.offlineytplayer.download.SCHEDULE_WORK"
        const val EXTRA_QUEUE_ITEM_ID = "queue_item_id"
        const val EXTRA_NETWORK_PREFERENCE = "network_preference"
    }
}
