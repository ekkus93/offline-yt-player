package com.ekkus.offlineytplayer.coregateway

/**
 * Startup reconciliation requeues every RESOLVING/DOWNLOADING/VERIFYING row as interrupted
 * by process death. That is true only before this process has started a worker. It used to
 * run on every MainActivity creation, so reopening the app from the launcher after a share
 * (a second MainActivity on top) requeued a live download and its worker gave up (A54,
 * 2026-12-14). Run it once per process: from MainActivity startup or from the first download
 * worker, whichever comes first, and always before any worker claims work.
 */
object StartupReconciliationGate {
    private var reconciled = false

    /** Null when reconciliation succeeded now or earlier in this process; a failure is retried. */
    @Synchronized
    fun reconcileOnce(gateway: AppCoreGateway): CoreGatewayError? {
        if (reconciled) return null
        val error = gateway.reconcileStartupSafely()
        if (error == null) reconciled = true
        return error
    }

    @Synchronized
    fun resetForTesting() {
        reconciled = false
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
