package com.ekkus.offlineytplayer.coregateway

import com.ekkus.offlineytplayer.core.FfiError
import com.ekkus.offlineytplayer.core.FfiErrorKind
import com.ekkus.offlineytplayer.core.FfiPlaybackPositionResult
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppPlaybackPositionGatewayTest {
    private val realMainThreadCheck = isOnMainThread

    // Plain JVM: no Android looper, so these calls count as off the main thread.
    @Before
    fun runOffMainThread() {
        isOnMainThread = { false }
    }

    @After
    fun restoreMainThreadCheck() {
        isOnMainThread = realMainThreadCheck
    }

    private class Call(val db: String, val item: String, val position: ULong, val duration: ULong?)

    private fun gateway(
        calls: MutableList<Call>,
        result: FfiPlaybackPositionResult = FfiPlaybackPositionResult(saved = true, error = null),
    ) = GeneratedUniffiPlaybackPositionGateway("db.sqlite") { db, item, position, duration ->
        calls += Call(db, item, position, duration)
        result
    }

    @Test
    fun forwardsDatabasePathItemPositionAndDuration() {
        val calls = mutableListOf<Call>()

        val result = gateway(calls).savePlaybackPosition("item-1", 25_000L, 60_000L)

        assertTrue(result.value!!)
        assertNull(result.error)
        val call = calls.single()
        assertEquals("db.sqlite", call.db)
        assertEquals("item-1", call.item)
        assertEquals(25_000UL, call.position)
        assertEquals(60_000UL, call.duration)
    }

    @Test
    fun nullDurationIsForwardedAsNull() {
        val calls = mutableListOf<Call>()

        gateway(calls).savePlaybackPosition("item-1", 1L, null)

        assertNull(calls.single().duration)
    }

    @Test
    fun negativeValuesAreClampedToZero() {
        val calls = mutableListOf<Call>()

        gateway(calls).savePlaybackPosition("item-1", -5L, -10L)

        assertEquals(0UL, calls.single().position)
        assertEquals(0UL, calls.single().duration)
    }

    @Test
    fun coreErrorIsMappedWithKindMessageAndRetryable() {
        val error = FfiError(FfiErrorKind.PERSISTENCE, "disk full", true)
        val result = gateway(mutableListOf(), FfiPlaybackPositionResult(false, error))
            .savePlaybackPosition("item-1", 1L, null)

        assertEquals(false, result.value)
        assertEquals(CoreGatewayError(FfiErrorKind.PERSISTENCE.toString(), "disk full", true), result.error)
        assertFalse(result.isSuccess)
    }

    @Test
    fun closeIsIdempotent() {
        val gateway = gateway(mutableListOf())
        gateway.close()
        gateway.close()
    }

    @Test
    fun openCreatesGatewayWithoutTouchingNativeCode() {
        GeneratedUniffiPlaybackPositionGateway.open("db.sqlite").close()
    }
}
