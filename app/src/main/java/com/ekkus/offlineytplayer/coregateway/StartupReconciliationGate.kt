package com.ekkus.offlineytplayer.coregateway

/**
 * Startup reconciliation requeues every RESOLVING/DOWNLOADING/VERIFYING row as interrupted
 * by process death. That is true only before this process has started a worker. It used to
 * run on every MainActivity creation, so reopening the app from the launcher after a share
 * (a second MainActivity on top) requeued a live download and its worker gave up (A54,
 * 2026-12-14). Run it once per process: from MainActivity startup or from the first download
 * worker, whichever comes first, and never after any worker has started claiming work.
 */
object StartupReconciliationGate {
    private var reconciled = false
    private var workStarted = false

    /**
     * Null when reconciliation succeeded now or earlier in this process, or is no longer safe
     * because a worker has started; a failure before any worker started is retried.
     */
    @Synchronized
    fun reconcileOnce(gateway: AppCoreGateway): CoreGatewayError? {
        if (reconciled || workStarted) return null
        val error = gateway.reconcileStartupSafely()
        if (error == null) reconciled = true
        return error
    }

    /**
     * For a download worker, immediately before it claims work: reconcile if this process
     * has not, then record that work has started. Even when reconciliation fails, no later
     * caller in this process may run it, because it would requeue this worker's live claim
     * (review 2026-12-15). A genuinely orphaned row is then recovered by the next process.
     */
    @Synchronized
    fun reconcileBeforeClaimingWork(openGateway: () -> AppCoreGateway) {
        try {
            if (!reconciled && !workStarted) {
                runCatching { openGateway().use { gateway -> reconcileOnce(gateway) } }
            }
        } finally {
            workStarted = true
        }
    }

    @Synchronized
    fun resetForTesting() {
        reconciled = false
        workStarted = false
    }
}

/** Keep initial FFI failures from leaving production screens stuck indefinitely in Loading. */
internal fun AppCoreGateway.reconcileStartupSafely(): CoreGatewayError? =
    runCatching { reconcileStartup() }.fold(
        onSuccess = { result ->
            result.error ?: if (result.value == null) CoreGatewayError(
                "startup_unavailable",
                "Startup reconciliation is unavailable.",
                true,
            ) else null
        },
        onFailure = {
            CoreGatewayError("startup_unavailable", "Startup reconciliation is unavailable.", true)
        },
    )
