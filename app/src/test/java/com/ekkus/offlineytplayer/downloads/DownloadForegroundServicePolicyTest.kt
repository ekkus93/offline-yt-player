package com.ekkus.offlineytplayer.downloads

import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadForegroundServicePolicyTest {
    @Test
    fun unclaimedQueuedWorkerDoesNotImmediatelySpinAnotherWorker() {
        assertFalse(ForegroundWorkerRelaunchPolicy.shouldRelaunch(
            claimed = false,
            state = com.ekkus.offlineytplayer.coregateway.CoreDownloadState.QUEUED,
            decision = DownloadNetworkDecision.Allow,
        ))
        assertTrue(ForegroundWorkerRelaunchPolicy.shouldRelaunch(
            claimed = true,
            state = com.ekkus.offlineytplayer.coregateway.CoreDownloadState.QUEUED,
            decision = DownloadNetworkDecision.Allow,
        ))
        assertFalse(ForegroundWorkerRelaunchPolicy.shouldRelaunch(
            claimed = true,
            state = com.ekkus.offlineytplayer.coregateway.CoreDownloadState.COMPLETED,
            decision = DownloadNetworkDecision.Allow,
        ))
        assertFalse(ForegroundWorkerRelaunchPolicy.shouldRelaunch(
            claimed = true,
            state = com.ekkus.offlineytplayer.coregateway.CoreDownloadState.QUEUED,
            decision = DownloadNetworkDecision.PauseForConnectivity,
        ))
    }

    @Test
    fun oneDeferredOsReconnectCanReclaimQueuedNativeWorkWithoutUnclaimedSpin() {
        val queued = com.ekkus.offlineytplayer.coregateway.CoreDownloadState.QUEUED
        val paused = com.ekkus.offlineytplayer.coregateway.CoreDownloadState.PAUSED
        assertFalse(
            ForegroundWorkerRelaunchPolicy.shouldRelaunch(
                claimed = false,
                state = queued,
                decision = DownloadNetworkDecision.Allow,
            ),
        )
        assertTrue(
            ForegroundWorkerRelaunchPolicy.shouldRelaunch(
                claimed = false,
                state = queued,
                decision = DownloadNetworkDecision.Allow,
                deferredReconnect = true,
            ),
        )
        assertFalse(
            ForegroundWorkerRelaunchPolicy.shouldRelaunch(
                claimed = false,
                state = paused,
                decision = DownloadNetworkDecision.Allow,
                deferredReconnect = true,
            ),
        )
        assertFalse(
            ForegroundWorkerRelaunchPolicy.shouldRelaunch(
                claimed = false,
                state = queued,
                decision = DownloadNetworkDecision.PauseForConnectivity,
                deferredReconnect = true,
            ),
        )
        assertFalse(
            ForegroundWorkerRelaunchPolicy.shouldRelaunch(
                claimed = false,
                state = com.ekkus.offlineytplayer.coregateway.CoreDownloadState.COMPLETED,
                decision = DownloadNetworkDecision.Allow,
                deferredReconnect = true,
            ),
        )
    }

    @Test
    fun foregroundServicePolicyIsUserVisibleAndBounded() {
        assertEquals("offline_downloads", DownloadServicePolicy.ChannelId)
        assertTrue(DownloadServicePolicy.NotificationId > 0)
        assertEquals(2, DownloadServicePolicy.DefaultConcurrentDownloads)
    }

    @Test
    fun concurrencyPreferenceCannotExceedCoreProvidedMaximum() {
        val coreMaximum = 4
        assertEquals(1, DownloadServicePolicy.concurrentDownloads(0, coreMaximum))
        assertEquals(2, DownloadServicePolicy.concurrentDownloads(2, coreMaximum))
        assertEquals(coreMaximum, DownloadServicePolicy.concurrentDownloads(coreMaximum, coreMaximum))
        assertEquals(coreMaximum, DownloadServicePolicy.concurrentDownloads(Int.MAX_VALUE, coreMaximum))
    }

    @Test
    fun manifestDeclaresNonExportedDataSyncForegroundService() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android.permission.FOREGROUND_SERVICE_DATA_SYNC"))
        assertTrue(manifest.contains("android:name=\".downloads.DownloadForegroundService\""))
        assertTrue(manifest.contains("android:exported=\"false\""))
        assertTrue(manifest.contains("android:foregroundServiceType=\"dataSync\""))
    }

    @Test
    fun serviceKeepsObservingWhileWorkOnlyWaitsForTheNetwork() {
        // API 29 E2E 2026-12-14: the service stopped with the job QUEUED during a network
        // loss, so nothing observed the network coming back.
        val pause = DownloadNetworkDecision.PauseForConnectivity
        val allow = DownloadNetworkDecision.Allow
        assertTrue(ForegroundServiceStopPolicy.keepWaitingForConnectivity(CoreDownloadState.QUEUED, pause, false))
        assertTrue(ForegroundServiceStopPolicy.keepWaitingForConnectivity(CoreDownloadState.RETRY_WAIT, pause, false))
        assertTrue(ForegroundServiceStopPolicy.keepWaitingForConnectivity(CoreDownloadState.PAUSED, allow, true))
        assertTrue(ForegroundServiceStopPolicy.keepWaitingForConnectivity(CoreDownloadState.PAUSED, pause, true))
        // A user pause, an allowed-but-unclaimed job and settled outcomes still stop it.
        assertFalse(ForegroundServiceStopPolicy.keepWaitingForConnectivity(CoreDownloadState.PAUSED, pause, false))
        assertFalse(ForegroundServiceStopPolicy.keepWaitingForConnectivity(CoreDownloadState.QUEUED, allow, false))
        for (state in listOf(CoreDownloadState.COMPLETED, CoreDownloadState.FAILED, CoreDownloadState.CANCELED, null)) {
            assertFalse(ForegroundServiceStopPolicy.keepWaitingForConnectivity(state, pause, false))
        }
    }

    @Test
    fun retryWaitRelaunchesAtTheCoreRetryTimeWithoutSpinning() {
        // Before API 34 the service stopped on RETRY_WAIT with the network fine, and
        // nothing ever retried the download.
        val allow = DownloadNetworkDecision.Allow
        val now = 1_000_000L
        val retryWait = CoreDownloadState.RETRY_WAIT
        assertEquals(
            8_000L + ForegroundRetryWaitPolicy.MinDelayMs,
            ForegroundRetryWaitPolicy.relaunchDelayMs(retryWait, allow, now + 8_000L, now),
        )
        // Already due, unknown, or in the past: retry soon, but never in a tight loop.
        assertEquals(ForegroundRetryWaitPolicy.MinDelayMs, ForegroundRetryWaitPolicy.relaunchDelayMs(retryWait, allow, null, now))
        assertEquals(ForegroundRetryWaitPolicy.MinDelayMs, ForegroundRetryWaitPolicy.relaunchDelayMs(retryWait, allow, now - 60_000L, now))
        // A skewed clock cannot park the service for hours.
        assertEquals(ForegroundRetryWaitPolicy.MaxDelayMs, ForegroundRetryWaitPolicy.relaunchDelayMs(retryWait, allow, now + 86_400_000L, now))
        // Only RETRY_WAIT on an allowed network relaunches by timer.
        assertEquals(null, ForegroundRetryWaitPolicy.relaunchDelayMs(retryWait, DownloadNetworkDecision.PauseForConnectivity, now, now))
        for (state in CoreDownloadState.values().filter { it != retryWait } + listOf(null)) {
            assertEquals(null, ForegroundRetryWaitPolicy.relaunchDelayMs(state, allow, now, now))
        }
    }

    @Test
    fun anUnclaimedRelaunchAfterTheRetryTimeDoesNotRelaunchAgain() {
        // Review 2026-12-14: a RETRY_WAIT job the worker cannot claim (the core refuses it
        // or fails before claiming) was relaunched every 500 ms for as long as the service ran.
        val allow = DownloadNetworkDecision.Allow
        val now = 1_000_000L
        val retryWait = CoreDownloadState.RETRY_WAIT
        assertEquals(null, ForegroundRetryWaitPolicy.relaunchDelayMs(retryWait, allow, now - 1_000L, now, claimed = false))
        assertEquals(null, ForegroundRetryWaitPolicy.relaunchDelayMs(retryWait, allow, now, now, claimed = false))
        assertEquals(null, ForegroundRetryWaitPolicy.relaunchDelayMs(retryWait, allow, null, now, claimed = false))
        // Too early is the one unclaimed case worth waiting for: the core refuses until it is due.
        assertEquals(
            3_000L + ForegroundRetryWaitPolicy.MinDelayMs,
            ForegroundRetryWaitPolicy.relaunchDelayMs(retryWait, allow, now + 3_000L, now, claimed = false),
        )
    }

    @Test
    fun settledServiceHandsOffToTheNextWaitingDownloadOnlyOnce() {
        // API 29 emulator 2026-12-14: recovery scheduled two waiting downloads; the second
        // replaced the first as the active item and the first stayed QUEUED.
        fun snapshot(id: String, state: CoreDownloadState) =
            com.ekkus.offlineytplayer.coregateway.CoreDownloadSnapshot(id, state, 0L, null, 1, null, null)
        val queue = listOf(
            snapshot("done", CoreDownloadState.COMPLETED),
            snapshot("paused", CoreDownloadState.PAUSED),
            snapshot("current", CoreDownloadState.QUEUED),
            snapshot("waiting", CoreDownloadState.RETRY_WAIT),
            snapshot("queued", CoreDownloadState.QUEUED),
        )
        assertEquals("waiting", ForegroundQueueHandoffPolicy.nextWaitingItem("current", queue, emptySet()))
        assertEquals("queued", ForegroundQueueHandoffPolicy.nextWaitingItem("current", queue, setOf("waiting")))
        assertEquals(null, ForegroundQueueHandoffPolicy.nextWaitingItem("current", queue, setOf("waiting", "queued")))
        // Two unclaimable QUEUED items: each is handed off once, then the service stops.
        val stale = listOf(snapshot("a", CoreDownloadState.QUEUED), snapshot("b", CoreDownloadState.QUEUED))
        val handedOff = mutableSetOf<String>()
        var current = "a"
        repeat(5) {
            ForegroundQueueHandoffPolicy.nextWaitingItem(current, stale, handedOff)?.let { handedOff += it; current = it }
        }
        assertEquals(setOf("a", "b"), handedOff)
        assertEquals(null, ForegroundQueueHandoffPolicy.nextWaitingItem(current, stale, handedOff))
    }

    @Test
    fun aDisplacedDownloadThatWasClaimedIsHandedOffAgain() {
        // Review 2026-12-15: A settled and the service handed off to B; a new schedule made C
        // active; B failed retryably while displaced; when C completed, B was skipped as
        // already handed off and the service stopped with B in RETRY_WAIT.
        fun snapshot(id: String, state: CoreDownloadState) =
            com.ekkus.offlineytplayer.coregateway.CoreDownloadSnapshot(id, state, 0L, null, 1, null, null)
        val handedOff = mutableSetOf<String>()
        val afterA = listOf(snapshot("a", CoreDownloadState.COMPLETED), snapshot("b", CoreDownloadState.QUEUED))
        assertEquals("b", ForegroundQueueHandoffPolicy.nextWaitingItem("a", afterA, handedOff))
        handedOff += "b"

        // B's worker claimed it, then settled RETRY_WAIT after C took over.
        ForegroundQueueHandoffPolicy.recordSettlement(handedOff, "b", claimed = true)
        val afterC = listOf(
            snapshot("a", CoreDownloadState.COMPLETED),
            snapshot("b", CoreDownloadState.RETRY_WAIT),
            snapshot("c", CoreDownloadState.COMPLETED),
        )
        assertEquals("b", ForegroundQueueHandoffPolicy.nextWaitingItem("c", afterC, handedOff))

        // An item whose worker claimed nothing stays handed off, so it cannot ping-pong.
        ForegroundQueueHandoffPolicy.recordSettlement(handedOff, "b", claimed = false)
        handedOff += "b"
        ForegroundQueueHandoffPolicy.recordSettlement(handedOff, "b", claimed = false)
        assertEquals(null, ForegroundQueueHandoffPolicy.nextWaitingItem("c", afterC, handedOff))
    }
}
