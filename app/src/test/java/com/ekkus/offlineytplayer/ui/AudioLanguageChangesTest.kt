package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreAudioInventoryTrack
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.FakeDownloadControlGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioLanguageChangesTest {
    private class Stored(var value: String? = null) : AudioChangeStorage {
        override fun read() = value

        override fun write(value: String) {
            this.value = value
        }
    }

    private val storage = Stored()
    private val gateway = FakeDownloadControlGateway()

    private fun changes(from: Stored = storage) =
        AudioLanguageChanges(AudioChangeLog(from), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)

    private val german = AudioTarget("de.1", "German")
    private val french = AudioTarget("fr.1", "French")

    private fun track(
        id: String,
        state: CoreAudioFileState = CoreAudioFileState.NotSaved,
        download: CoreDownloadState? = null,
        error: String? = null,
    ) = CoreAudioInventoryTrack(id, "xx", fileState = state, downloadState = download, downloadError = error)

    private fun AudioLanguageChanges.notices() = audioChangeNotices(log.of("item"))

    @Test
    fun aFailureOutlivesTheProcessAndStaysUntilDismissed() = runBlocking {
        gateway.addAudioLanguageResult =
            CoreGatewayResult(null, CoreGatewayError("Storage", "No space left on device", true))
        assertFalse(changes().add("item", listOf(german), listOf(french), gateway).await())

        val reopened = changes()
        assertEquals(
            listOf(
                "Could not add German: not enough storage space. Free some space, then try again.",
                "French was kept.",
            ),
            reopened.notices(),
        )
        assertTrue(audioRemovalsReady(reopened.log.of("item")).isEmpty())
        reopened.log.acknowledge("item")
        assertEquals(emptyList<String>(), changes().notices())
    }

    @Test
    fun theOldLanguageIsOfferedForRemovalOnlyOnceItsReplacementIsSaved() = runBlocking {
        val changes = changes()
        assertTrue(changes.add("item", listOf(german), listOf(french), gateway).await())
        assertEquals(
            listOf("Downloading German audio. See Downloads.", "French is kept until German is saved."),
            changes.notices(),
        )
        changes.log.acknowledge("item")
        changes.log.reconcile("item", listOf(track("de.1", download = CoreDownloadState.DOWNLOADING), track("fr.1", CoreAudioFileState.Present)))
        assertTrue(audioRemovalsReady(changes.log.of("item")).isEmpty())
        assertEquals(2, changes.log.of("item").size)

        changes.log.reconcile("item", listOf(track("de.1", CoreAudioFileState.Present), track("fr.1", CoreAudioFileState.Present)))

        assertEquals(listOf("German audio is saved.", "French is still on this phone."), changes.notices())
        assertEquals(listOf("fr.1"), audioRemovalsReady(changes.log.of("item")).map { it.trackId })
        // Nothing was removed: the class that removes is not even asked.
        assertTrue(changes.log.of("item").none { it.kind == AudioChangeKind.Remove && it.phase == AudioChangePhase.Done })
    }

    /** The removals the page would offer now. */
    private fun AudioLanguageChanges.offered(): List<String> = audioRemovalsReady(log.of("item")).map { it.trackId }

    /**
     * R1: French and Spanish replace German. The results are dismissed while Spanish is still
     * downloading, French is lost, then Spanish finishes. German must not be offered.
     */
    @Test
    fun aLostReplacementStillBlocksRemovalAfterTheResultsWereDismissed() = runBlocking {
        val spanish = AudioTarget("es.1", "Spanish")
        val changes = changes()
        assertTrue(changes.add("item", listOf(french, spanish), listOf(german), gateway).await())
        val oneSaved = listOf(
            track("de.1", CoreAudioFileState.Present),
            track("fr.1", CoreAudioFileState.Present),
            track("es.1", download = CoreDownloadState.DOWNLOADING),
        )
        changes.log.reconcile("item", oneSaved)
        assertEquals(emptyList<String>(), changes.offered())
        changes.log.acknowledge("item")

        val lost = listOf(
            track("de.1", CoreAudioFileState.Present),
            track("fr.1", CoreAudioFileState.Missing),
            track("es.1", CoreAudioFileState.Present),
        )
        changes.log.reconcile("item", lost)

        assertEquals("French is not on this phone", emptyList<String>(), changes.offered())
        val reopened = changes()
        reopened.log.reconcile("item", lost)
        assertEquals("nor after a restart", emptyList<String>(), reopened.offered())
    }

    @Test
    fun oneFailureInABatchKeepsTheOthersAndAskingAgainDoesNotRepeatWhatIsUnderWay() = runBlocking {
        val changes = changes()
        changes.add("item", listOf(german), emptyList(), gateway).await()
        gateway.addAudioLanguageResult = CoreGatewayResult(null, CoreGatewayError("Network", "connection reset", true))
        changes.add("item", listOf(french), emptyList(), gateway).await()

        changes.add("item", listOf(german, french), emptyList(), gateway).await()

        assertEquals(listOf("item" to "de.1", "item" to "fr.1", "item" to "fr.1"), gateway.addedAudioLanguages)
        assertEquals(
            listOf("Could not add French: connection reset.", "Downloading German audio. See Downloads."),
            changes.notices(),
        )
    }

    @Test
    fun durableDownloadsDecideTheOutcome() = runBlocking {
        val changes = changes()
        changes.add("item", listOf(german), emptyList(), gateway).await()
        // A snapshot from before the download was queued proves nothing.
        changes.log.reconcile("item", emptyList())
        assertEquals(AudioChangePhase.Queued, changes.log.find("item", "de.1")?.phase)

        changes.log.reconcile("item", listOf(track("de.1", download = CoreDownloadState.FAILED, error = "server said no")))
        assertEquals(listOf("Could not add German: server said no."), changes.notices())

        changes.log.reconcile("item", listOf(track("de.1", download = CoreDownloadState.QUEUED)))
        changes.log.reconcile("item", emptyList())
        assertEquals(listOf("Could not add German: it is no longer in Downloads."), changes.notices())

        changes.log.reconcile("item", listOf(track("de.1", CoreAudioFileState.Present)))
        assertEquals(listOf("German audio is saved."), changes.notices())
    }

    @Test
    fun aDownloadThatVanishedWhileTheAppWasClosedIsNotShownAsStillComing() = runBlocking {
        changes().add("item", listOf(german), emptyList(), gateway).await()

        val reopened = changes()
        reopened.log.reconcile("item", emptyList())

        assertEquals(listOf("Could not add German: it is no longer in Downloads."), reopened.notices())
    }

    @Test
    fun aRemovalWarnsOfOtherLanguagesNotSavedButNotOfTheOneBeingRemoved() = runBlocking {
        val changes = changes()
        changes.add("item", listOf(german, french), emptyList(), gateway).await()

        assertEquals(" German is not saved yet.", libraryAudioUnsavedNote(changes.log.of("item"), listOf("fr.1")))
        assertEquals("", libraryAudioUnsavedNote(changes.log.of("item"), listOf("fr.1", "de.1")))
    }

    @Test
    fun aRefusedScheduleIsKeptApartFromAFailureWhileTheDownloadIsStillQueued() = runBlocking {
        gateway.addAudioLanguageResult = CoreGatewayResult(null, CoreGatewayError("scheduler_rejected", "rejected", true))
        val changes = changes()
        assertFalse(changes.add("item", listOf(german), emptyList(), gateway).await())

        changes.log.reconcile("item", listOf(track("de.1", download = CoreDownloadState.QUEUED)))

        assertEquals(listOf("German audio was queued but Android could not start it."), changes.notices())
    }

    @Test
    fun aCallTheLastProcessNeverFinishedIsReportedAndCanBeOvertakenByItsDownload() {
        val interrupted = Stored()
        AudioChangeLog(interrupted).put(
            AudioChange("item", "de.1", "German\twith a tab, and | more", AudioChangeKind.Repair, AudioChangePhase.Starting),
        )

        val reopened = AudioChangeLog(interrupted)

        val change = reopened.of("item").single()
        assertEquals("German\twith a tab, and | more", change.name)
        assertEquals(AudioChangePhase.Failed, change.phase)
        assertEquals("the app closed before it was done", change.reason)
        reopened.reconcile("item", listOf(track("de.1", CoreAudioFileState.Missing, CoreDownloadState.QUEUED)))
        assertEquals(AudioChangePhase.Queued, reopened.of("item").single().phase)
    }
}
