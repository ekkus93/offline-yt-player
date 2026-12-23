package com.ekkus.offlineytplayer.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadConnectivityGatePolicyTest {
    @Test
    fun anyNetworkPausesOnlyWhenThereIsNoConnection() {
        for (connectivity in DownloadConnectivity.values()) {
            assertEquals(
                connectivity.name,
                connectivity == DownloadConnectivity.None,
                DownloadConnectivityGatePolicy.shouldPause(DownloadNetworkPreference.AnyNetwork, connectivity),
            )
        }
    }

    @Test
    fun wifiOnlyPausesOnEveryConnectionExceptUnmeteredWifi() {
        assertFalse(DownloadConnectivityGatePolicy.shouldPause(DownloadNetworkPreference.WifiOnly, DownloadConnectivity.Unmetered))
        assertTrue(DownloadConnectivityGatePolicy.shouldPause(DownloadNetworkPreference.WifiOnly, DownloadConnectivity.Metered))
        assertTrue(DownloadConnectivityGatePolicy.shouldPause(DownloadNetworkPreference.WifiOnly, DownloadConnectivity.UnmeteredNonWifi))
        assertTrue(DownloadConnectivityGatePolicy.shouldPause(DownloadNetworkPreference.WifiOnly, DownloadConnectivity.None))
    }

    @Test
    fun theScheduleRequestCarriesTheWorkItemsIdSizeAndPreference() {
        val work = DownloadConnectivityWorkItem("job-7", 12_345L, DownloadNetworkPreference.WifiOnly)
        assertEquals(
            DownloadScheduleRequest("job-7", 12_345L, DownloadNetworkPreference.WifiOnly),
            DownloadConnectivityGatePolicy.scheduleRequest(work),
        )
        assertEquals(
            DownloadScheduleRequest("job-8", null, DownloadNetworkPreference.AnyNetwork),
            DownloadConnectivityGatePolicy.scheduleRequest(DownloadConnectivityWorkItem("job-8")),
        )
    }
}
