package com.ekkus.offlineytplayer

import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Messages shown in the UI when the Rust core fails to start or reconcile. */
class CoreScreenStateMessagesTest {
    @Test
    fun aThrowableMessageIsShownWithoutAnyStackOrType() {
        assertEquals("database is locked", IllegalStateException("database is locked").safeUiMessage())
    }

    @Test
    fun aLongMessageIsCutToTwoHundredFiftySixCharacters() {
        assertEquals(256, IllegalStateException("x".repeat(1_000)).safeUiMessage().length)
        assertEquals(256, IllegalStateException("y".repeat(256)).safeUiMessage().length)
        assertEquals(255, IllegalStateException("z".repeat(255)).safeUiMessage().length)
    }

    @Test
    fun aThrowableWithoutAMessageFallsBackToItsTypeName() {
        assertEquals("IllegalStateException", IllegalStateException().safeUiMessage())
        assertEquals("IllegalStateException", IllegalStateException(null as String?).safeUiMessage())
    }

    @Test
    fun noThrowableGivesAFixedMessage() {
        val none: Throwable? = null
        assertEquals("Unknown core startup failure", none.safeUiMessage())
    }

    @Test
    fun theStartupDiagnosticNamesTheFailureAndKeepsItsMessage() {
        val error = CoreGatewayError(kind = "Storage", message = "disk full", retryable = false)
        assertEquals("Startup reconciliation failed: disk full", error.startupReconciliationDiagnostic())
    }

    @Test
    fun theStartupDiagnosticRedactsCredentialHeadersAndIsBounded() {
        val leaky = CoreGatewayError("Network", "request failed Authorization: Bearer secret-token-123", retryable = true)
        val diagnostic = leaky.startupReconciliationDiagnostic()
        assertFalse(diagnostic, diagnostic.contains("secret-token-123"))
        assertTrue(diagnostic, diagnostic.startsWith("Startup reconciliation failed:"))
        val huge = CoreGatewayError("Network", "a".repeat(10_000), retryable = true).startupReconciliationDiagnostic()
        assertTrue(huge.length <= 600)
    }
}
