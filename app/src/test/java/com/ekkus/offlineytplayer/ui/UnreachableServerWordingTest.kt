package com.ekkus.offlineytplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The core's message for a server it cannot reach must read as a connection failure. */
class UnreachableServerWordingTest {
    @Test
    fun aServerThatCannotBeReachedReadsAsNoConnection() {
        assertEquals(
            "Stopped: no connection",
            DownloadPresentationPolicy.friendlyError("Unable to connect to download server"),
        )
    }

    @Test
    fun aNetworkKindReadsAsNoConnectionWhateverTheWords() {
        listOf("NETWORK_UNAVAILABLE", "NETWORK_TIMEOUT", "NetworkUnavailable").forEach { kind ->
            assertEquals("Stopped: no connection", DownloadPresentationPolicy.friendlyError("YouTube request failed", kind))
            assertNull(DownloadPresentationPolicy.unrecognizedReason("YouTube request failed", kind))
        }
    }

    @Test
    fun theStorageKindReadsAsNoSpace() {
        assertEquals(
            "Stopped: not enough storage space",
            DownloadPresentationPolicy.friendlyError("storage error: quota", "INSUFFICIENT_STORAGE"),
        )
    }

    @Test
    fun otherKindsFallBackToTheWords() {
        assertEquals(
            "Stopped: no connection",
            DownloadPresentationPolicy.friendlyError(
                "Network response body ended before the declared content was received",
                "INTEGRITY_FAILURE",
            ),
        )
        assertEquals(
            "Stopped: something went wrong",
            DownloadPresentationPolicy.friendlyError("Download server returned HTTP 404 Not Found", "HTTP_STATUS"),
        )
        assertEquals(
            "Download server returned HTTP 404 Not Found",
            DownloadPresentationPolicy.unrecognizedReason("Download server returned HTTP 404 Not Found", "HTTP_STATUS"),
        )
    }
}
