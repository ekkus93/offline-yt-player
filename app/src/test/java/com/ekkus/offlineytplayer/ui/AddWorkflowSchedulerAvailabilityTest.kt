package com.ekkus.offlineytplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class AddWorkflowSchedulerAvailabilityTest {
    @Test
    fun aTapDuringStartupWaitsInsteadOfReportingTheSchedulerUnavailable() {
        // A54 2026-12-14: Download tapped seconds after a fresh install said
        // "Download scheduler is unavailable." while startup was still running.
        assertEquals(
            DownloadSchedulerAvailability.Starting,
            AddWorkflowPolicy.schedulerAvailability(gatewayReady = false, starting = true),
        )
        assertEquals(
            DownloadSchedulerAvailability.Ready,
            AddWorkflowPolicy.schedulerAvailability(gatewayReady = true, starting = true),
        )
        assertEquals(
            DownloadSchedulerAvailability.Ready,
            AddWorkflowPolicy.schedulerAvailability(gatewayReady = true, starting = false),
        )
        // Only a finished startup without a scheduler is a real failure.
        assertEquals(
            DownloadSchedulerAvailability.Unavailable,
            AddWorkflowPolicy.schedulerAvailability(gatewayReady = false, starting = false),
        )
    }
}
