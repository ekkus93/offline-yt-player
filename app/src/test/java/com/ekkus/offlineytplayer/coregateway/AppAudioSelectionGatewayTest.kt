package com.ekkus.offlineytplayer.coregateway

import com.ekkus.offlineytplayer.core.FfiError
import com.ekkus.offlineytplayer.core.FfiErrorKind
import com.ekkus.offlineytplayer.core.FfiSelectedAudioTrackResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AppAudioSelectionGatewayTest {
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

    private fun gateway(
        calls: MutableList<Triple<String, String, String?>>,
        result: FfiSelectedAudioTrackResult = FfiSelectedAudioTrackResult(saved = true, error = null),
    ) = GeneratedUniffiAudioSelectionGateway("db.sqlite") { db, item, track ->
        calls += Triple(db, item, track)
        result
    }

    @Test
    fun forwardsDatabasePathItemAndTrack() {
        val calls = mutableListOf<Triple<String, String, String?>>()

        val result = gateway(calls).saveSelectedAudioTrack("item-1", "fr.4")

        assertTrue(result.value!!)
        assertNull(result.error)
        assertEquals(Triple("db.sqlite", "item-1", "fr.4"), calls.single())
    }

    @Test
    fun theOriginalIsSavedAsNoChoiceAndEveryTrackIdIsPassedOnAsItIs() {
        val calls = mutableListOf<Triple<String, String, String?>>()
        val gateway = gateway(calls)

        gateway.saveSelectedAudioTrack("item-1", null)
        // A source may call an extra language "original"; that is a track, not the original.
        gateway.saveSelectedAudioTrack("item-1", "original")

        assertEquals(listOf(null, "original"), calls.map { it.third })
    }

    @Test
    fun coreErrorIsMappedWithKindMessageAndRetryable() {
        val error = FfiError(FfiErrorKind.INVALID_INPUT, "no such language", false)
        val result = gateway(mutableListOf(), FfiSelectedAudioTrackResult(false, error))
            .saveSelectedAudioTrack("item-1", "de.1")

        assertEquals(false, result.value)
        assertEquals(
            CoreGatewayError(FfiErrorKind.INVALID_INPUT.toString(), "no such language", false),
            result.error,
        )
        assertFalse(result.isSuccess)
    }

    @Test
    fun openCreatesGatewayWithoutTouchingNativeCode() {
        GeneratedUniffiAudioSelectionGateway.open("db.sqlite").close()
    }
}
