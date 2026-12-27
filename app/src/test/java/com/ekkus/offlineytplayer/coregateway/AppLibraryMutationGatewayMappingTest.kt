package com.ekkus.offlineytplayer.coregateway

import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLibraryMutationGatewayMappingTest {
    private data class MutationErrorRecord(val errorMessage: String?)
    private data class WrongMutationErrorRecord(val errorMessage: Int)
    private data class BooleanRecord(val removed: Boolean)
    private data class WrongTypeRecord(val removed: String)

    private class RemoveRecord(val removed: Boolean, val errorMessage: String?)

    private class ReplacedRecord(val removed: Boolean, val unreadyTrackIds: List<String>, val errorMessage: String?)

    class FakeReplacedService(private val response: Any?) {
        val requests = mutableListOf<List<Any>>()
        fun removeReplacedAudioLanguage(
            libraryRoot: String,
            itemId: String,
            trackId: String,
            replacementTrackIds: List<String>,
            confirmed: Boolean,
        ): Any? {
            requests += listOf(libraryRoot, itemId, trackId, replacementTrackIds, confirmed)
            return response
        }
    }

    class FakeRemoveService(private val response: Any?) {
        val requests = mutableListOf<List<Any>>()
        fun removeAudioLanguage(libraryRoot: String, itemId: String, trackId: String, confirmed: Boolean): Any? {
            requests += listOf(libraryRoot, itemId, trackId, confirmed)
            return response
        }
    }

    private val realMainThreadCheck = isOnMainThread

    @Before
    fun runOffMainThread() {
        isOnMainThread = { false }
    }

    @After
    fun restoreMainThreadCheck() {
        isOnMainThread = realMainThreadCheck
    }

    private fun gateway(removeService: Any): GeneratedUniffiLibraryMutationGateway {
        val ctor = GeneratedUniffiLibraryMutationGateway::class.java.declaredConstructors.first { !it.isSynthetic }
        ctor.isAccessible = true
        return ctor.newInstance(Any(), removeService) as GeneratedUniffiLibraryMutationGateway
    }

    @Test
    fun removingAnAudioLanguagePassesEveryArgumentAndReportsRemoval() {
        val service = FakeRemoveService(RemoveRecord(true, null))

        val result = gateway(service).removeAudioLanguage("/root", "item-1", "es.3", true)

        assertEquals(CoreGatewayResult(true, null), result)
        assertEquals(listOf(listOf<Any>("/root", "item-1", "es.3", true)), service.requests)
    }

    @Test
    fun anUnconfirmedOrRefusedAudioRemovalKeepsTheCoresReason() {
        val service = FakeRemoveService(RemoveRecord(false, "the original audio cannot be removed"))

        val result = gateway(service).removeAudioLanguage("/root", "item-1", "ko.1", false)

        assertEquals(false, result.value)
        assertEquals(
            CoreGatewayError("library_remove_audio_language", "the original audio cannot be removed", false),
            result.error,
        )
        assertEquals(false, service.requests.single()[3])
    }

    @Test(expected = IllegalStateException::class)
    fun audioRemovalFailsClosedWithoutTheGeneratedMethod() {
        gateway(Any()).removeAudioLanguage("/root", "item-1", "es.3", true)
    }

    @Test
    fun aGatewayWithoutAudioRemovalReportsFailureInsteadOfSuccess() {
        val gateway = object : AppLibraryMutationGateway {
            override fun renameDisplayTitle(itemId: String, displayTitle: String) =
                CoreGatewayResult<String?>(null, null)
            override fun removeLibraryItem(libraryRoot: String, itemId: String, confirmed: Boolean) =
                CoreGatewayResult(true, null)
            override fun close() = Unit
        }

        val result = gateway.removeAudioLanguage("/root", "item-1", "es.3", true)

        assertEquals(false, result.value)
        assertFalse(result.isSuccess)
    }

    @Test
    fun removingAReplacedLanguagePassesTheDependencySetAndReportsWhatIsNotReady() {
        val service = FakeReplacedService(ReplacedRecord(false, listOf("fr.1"), null))

        val result = gateway(service).removeReplacedAudioLanguage("/root", "item-1", "de.1", listOf("fr.1", "es.1"), true)

        assertEquals(CoreGatewayResult(CoreReplacedAudioRemoval(false, listOf("fr.1")), null), result)
        assertEquals(
            listOf(listOf<Any>("/root", "item-1", "de.1", listOf("fr.1", "es.1"), true)),
            service.requests,
        )
    }

    @Test
    fun aGatewayWithoutReplacedRemovalNeverReportsRemoval() {
        val gateway = object : AppLibraryMutationGateway {
            override fun renameDisplayTitle(itemId: String, displayTitle: String) =
                CoreGatewayResult<String?>(null, null)
            override fun removeLibraryItem(libraryRoot: String, itemId: String, confirmed: Boolean) =
                CoreGatewayResult(true, null)
            override fun close() = Unit
        }

        val result = gateway.removeReplacedAudioLanguage("/root", "item-1", "de.1", listOf("fr.1"), true)

        assertNull(result.value)
        assertFalse(result.isSuccess)
    }

    @Test
    fun nullableMutationErrorPropertyAcceptsExplicitNullAndString() {
        assertNull(readRequiredNullableMutationError(MutationErrorRecord(null)))
        assertEquals("failed", readRequiredNullableMutationError(MutationErrorRecord("failed")))
    }

    @Test(expected = IllegalStateException::class)
    fun nullableMutationErrorPropertyRejectsMissingBinding() {
        readRequiredNullableMutationError(Any())
    }

    @Test(expected = IllegalStateException::class)
    fun nullableMutationErrorPropertyRejectsWrongType() {
        readRequiredNullableMutationError(WrongMutationErrorRecord(5))
    }

    @Test
    fun requiredBooleanMappingReadsGeneratedBoolean() {
        assertTrue(readRequiredBooleanMutation(BooleanRecord(true), "removed"))
        assertFalse(readRequiredBooleanMutation(BooleanRecord(false), "removed"))
    }

    @Test(expected = IllegalStateException::class)
    fun requiredBooleanMappingFailsClosedWhenPropertyIsMissing() {
        readRequiredBooleanMutation(Any(), "removed")
    }

    @Test(expected = IllegalStateException::class)
    fun requiredBooleanMappingFailsClosedWhenPropertyHasWrongType() {
        readRequiredBooleanMutation(WrongTypeRecord("false"), "removed")
    }
}
