package com.ekkus.offlineytplayer.coregateway

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class StartupReconciliationGateTest {
    private class CountingGateway(
        private val results: ArrayDeque<CoreGatewayResult<CoreStartupReconciliation>>,
    ) : AppCoreGateway by FakeCoreGateway() {
        var calls = 0

        override fun reconcileStartup(): CoreGatewayResult<CoreStartupReconciliation> {
            calls++
            return results.removeFirstOrNull() ?: ok
        }
    }

    private companion object {
        val ok = CoreGatewayResult(CoreStartupReconciliation(jobsRequeued = 0), null)
        val failed = CoreGatewayResult<CoreStartupReconciliation>(
            null,
            CoreGatewayError("repository_unavailable", "Database is busy.", true),
        )
    }

    @Before fun reset() = StartupReconciliationGate.resetForTesting()

    @After fun cleanUp() = StartupReconciliationGate.resetForTesting()

    @Test
    fun reconcilesOncePerProcessAcrossActivitiesAndWorkers() {
        // A54 2026-12-14: a second MainActivity re-ran reconciliation and requeued the
        // download a live worker in this process was still transferring.
        val firstActivity = CountingGateway(ArrayDeque())
        val laterActivity = CountingGateway(ArrayDeque())
        val worker = CountingGateway(ArrayDeque())

        assertNull(StartupReconciliationGate.reconcileOnce(firstActivity))
        assertNull(StartupReconciliationGate.reconcileOnce(worker))
        assertNull(StartupReconciliationGate.reconcileOnce(laterActivity))

        assertEquals(1, firstActivity.calls)
        assertEquals(0, worker.calls)
        assertEquals(0, laterActivity.calls)
    }

    @Test
    fun afterAWorkerStartsNoLaterCallerReconciles() {
        // Review 2026-12-15: a worker whose reconciliation failed still claimed its job, and
        // the next MainActivity then reconciled and requeued that live claim.
        val worker = CountingGateway(ArrayDeque(listOf(failed)))
        val activity = CountingGateway(ArrayDeque())

        StartupReconciliationGate.reconcileBeforeClaimingWork { worker }
        assertNull(StartupReconciliationGate.reconcileOnce(activity))

        assertEquals(1, worker.calls)
        assertEquals(0, activity.calls)
    }

    @Test
    fun aWorkerWhoseGatewayCannotOpenStillBlocksLaterReconciliation() {
        val activity = CountingGateway(ArrayDeque())

        StartupReconciliationGate.reconcileBeforeClaimingWork { error("database locked") }
        assertNull(StartupReconciliationGate.reconcileOnce(activity))

        assertEquals(0, activity.calls)
    }

    @Test
    fun aWorkerAfterASuccessfulActivityReconciliationDoesNotRunItAgain() {
        val activity = CountingGateway(ArrayDeque())
        val worker = CountingGateway(ArrayDeque())

        assertNull(StartupReconciliationGate.reconcileOnce(activity))
        StartupReconciliationGate.reconcileBeforeClaimingWork { worker }

        assertEquals(1, activity.calls)
        assertEquals(0, worker.calls)
    }

    @Test
    fun aFailedReconciliationIsReportedAndRetriedByTheNextCaller() {
        val gateway = CountingGateway(ArrayDeque(listOf(failed)))

        assertEquals("repository_unavailable", StartupReconciliationGate.reconcileOnce(gateway)?.kind)
        assertNull(StartupReconciliationGate.reconcileOnce(gateway))
        assertNull(StartupReconciliationGate.reconcileOnce(gateway))

        assertEquals(2, gateway.calls)
    }
}
