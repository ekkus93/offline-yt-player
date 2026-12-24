package com.ekkus.offlineytplayer.coregateway

import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

class AppDownloadControlGatewayMappingTest {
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

    class ErrorRecord(val kind: Any, val message: String, val retryable: Boolean)
    class ResultRecord(val updated: Boolean, val error: ErrorRecord? = null)

    class FakeService(private val response: Any? = ResultRecord(true)) {
        val calls = mutableListOf<List<Any?>>()
        private fun record(name: String, vararg args: Any?): Any? {
            calls += listOf<Any?>(name) + args.toList()
            return response
        }

        fun enqueue(jobId: String) = record("enqueue", jobId)
        fun pause(jobId: String) = record("pause", jobId)
        fun resume(jobId: String) = record("resume", jobId)
        fun cancel(jobId: String) = record("cancel", jobId)
        fun retry(jobId: String) = record("retry", jobId)
        fun enqueueWithChoice(jobId: String, choiceId: String) = record("enqueueWithChoice", jobId, choiceId)
        fun enqueueWithOptions(jobId: String, quality: String?, subtitle: String?, audio: String?) =
            record("enqueueWithOptions", jobId, quality, subtitle, audio)
        fun enqueueWithAudioTracks(jobId: String, quality: String?, subtitle: String?, audio: String?, extra: List<String>) =
            record("enqueueWithAudioTracks", jobId, quality, subtitle, audio, extra)
        fun addAudioLanguage(itemId: String, trackId: String): Any {
            calls += listOf<Any?>("addAudioLanguage", itemId, trackId)
            return AddRecord("audio:fr:fr.4@$itemId")
        }
    }

    class AddRecord(val jobId: String?, val error: ErrorRecord? = null)

    private fun gateway(service: Any): GeneratedUniffiDownloadControlGateway {
        val ctor = GeneratedUniffiDownloadControlGateway::class.java.declaredConstructors.first { !it.isSynthetic }
        ctor.isAccessible = true
        return ctor.newInstance(service, CoreCallDispatcher.singleThreaded()) as GeneratedUniffiDownloadControlGateway
    }

    @Test
    fun simpleControlsCallMatchingServiceMethods() {
        val service = FakeService()
        val gateway = gateway(service)

        assertTrue(gateway.enqueue("j").value!!)
        assertTrue(gateway.pause("j").value!!)
        assertTrue(gateway.resume("j").value!!)
        assertTrue(gateway.cancel("j").value!!)
        assertTrue(gateway.retry("j").value!!)

        assertEquals(
            listOf("enqueue", "pause", "resume", "cancel", "retry").map { listOf<Any?>(it, "j") },
            service.calls,
        )
        gateway.close()
    }

    @Test
    fun enqueueWithBlankOrNullChoiceUsesPlainEnqueue() {
        val service = FakeService()
        val gateway = gateway(service)

        gateway.enqueue("j", null as String?)
        gateway.enqueue("j", "  ")

        assertEquals(listOf(listOf<Any?>("enqueue", "j"), listOf<Any?>("enqueue", "j")), service.calls)
    }

    @Test
    fun enqueueWithChoicePassesChoice() {
        val service = FakeService()

        assertTrue(gateway(service).enqueue("j", "720p").value!!)

        assertEquals(listOf(listOf<Any?>("enqueueWithChoice", "j", "720p")), service.calls)
    }

    @Test
    fun enqueueWithOptionsPassesAllSelections() {
        val service = FakeService()
        val gateway = gateway(service)

        gateway.enqueue("j", DownloadSelectionOptions("q", "sub", "aud"))
        gateway.enqueue("j", DownloadSelectionOptions(null))

        assertEquals(
            listOf(
                listOf<Any?>("enqueueWithOptions", "j", "q", "sub", "aud"),
                listOf<Any?>("enqueueWithOptions", "j", null, null, null),
            ),
            service.calls,
        )
    }

    @Test
    fun updatedFalseIsReportedWithoutError() {
        val result = gateway(FakeService(ResultRecord(false))).pause("j")

        assertEquals(false, result.value)
        assertNull(result.error)
        assertTrue(result.isSuccess)
    }

    @Test
    fun errorRecordMapsKindMessageAndRetryable() {
        val service = FakeService(ResultRecord(false, ErrorRecord("NetworkUnavailable", "offline", true)))
        val gateway = gateway(service)

        listOf(
            gateway.enqueue("j"),
            gateway.enqueue("j", "c"),
            gateway.enqueue("j", DownloadSelectionOptions("c")),
            gateway.cancel("j"),
        ).forEach { result ->
            assertEquals(false, result.value)
            assertEquals(CoreGatewayError("NetworkUnavailable", "offline", true), result.error)
            assertFalse(result.isSuccess)
        }
    }

    @Test
    fun asyncVariantsRunOnDispatcher() {
        val service = FakeService()
        val gateway = gateway(service)

        listOf(
            gateway.enqueueAsync("j"),
            gateway.enqueueAsync("j", "c"),
            gateway.pauseAsync("j"),
        ).forEach { assertTrue(it.get(5, TimeUnit.SECONDS).value!!) }

        assertEquals(
            listOf("enqueue", "enqueueWithChoice", "pause"),
            service.calls.map { it.first() },
        )
        gateway.close()
    }

    @Test(expected = IllegalStateException::class)
    fun serviceWithoutMethodFailsClosed() {
        gateway(Any()).retry("j")
    }

    @Test(expected = IllegalStateException::class)
    fun nullServiceResultFailsClosed() {
        gateway(FakeService(null)).resume("j")
    }

    @Test(expected = IllegalStateException::class)
    fun resultWithoutUpdatedPropertyFailsClosed() {
        gateway(FakeService(Any())).resume("j")
    }

    @Test
    fun closeShutsDownDispatcher() {
        val gateway = gateway(FakeService())
        gateway.close()

        var rejected = false
        try {
            gateway.pauseAsync("j")
        } catch (_: RejectedExecutionException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @Test
    fun selectionOptionsDefaultsAreNull() {
        val options = DownloadSelectionOptions("q")

        assertNull(options.subtitleTrackId)
        assertNull(options.audioFormatId)
    }

    @Test
    fun fakeGatewayRecordsEveryCall() {
        val fake = FakeDownloadControlGateway()
        val selection = DownloadSelectionOptions("q", "s", "a")

        fake.enqueue("1")
        fake.enqueue("2", "c")
        fake.enqueue("3", selection)
        fake.pause("4")
        fake.resume("5")
        fake.cancel("6")
        fake.retry("7")

        assertEquals(listOf("1", "2", "3"), fake.enqueuedJobIds)
        assertEquals(listOf(null, "c", "q"), fake.enqueuedChoiceIds)
        assertEquals(listOf(selection), fake.enqueuedSelections)
        assertEquals(listOf("4"), fake.pausedJobIds)
        assertEquals(listOf("5"), fake.resumedJobIds)
        assertEquals(listOf("6"), fake.canceledJobIds)
        assertEquals(listOf("7"), fake.retriedJobIds)
        fake.close()
    }

    @Test
    fun extraLanguagesUseTheAudioTracksCallAndNoneKeepsTheOptionsCall() {
        val service = FakeService()
        val gateway = gateway(service)

        gateway.enqueue("j", DownloadSelectionOptions("q", "s", "a"))
        gateway.enqueue("j", DownloadSelectionOptions("q", "s", "a", listOf("fr.4")))

        assertEquals(
            listOf(
                listOf<Any?>("enqueueWithOptions", "j", "q", "s", "a"),
                listOf<Any?>("enqueueWithAudioTracks", "j", "q", "s", "a", listOf("fr.4")),
            ),
            service.calls,
        )
        gateway.close()
    }

    @Test
    fun addingALanguageReturnsTheNewDownloadId() {
        val service = FakeService()
        val gateway = gateway(service)

        val result = gateway.addAudioLanguage("item", "fr.4")

        assertEquals("audio:fr:fr.4@item", result.value)
        assertNull(result.error)
        assertEquals(listOf(listOf<Any?>("addAudioLanguage", "item", "fr.4")), service.calls)
        gateway.close()
    }
}
