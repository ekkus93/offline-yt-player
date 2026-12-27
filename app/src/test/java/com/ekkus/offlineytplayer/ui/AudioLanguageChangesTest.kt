package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.AppLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreAudioInventoryTrack
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreReplacedAudioRemoval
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

    private fun AudioLanguageChanges.notices(inventory: List<CoreAudioInventoryTrack>? = null) =
        audioChangeNotices(log.of("item"), log.replacementsOf("item"), inventory)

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
        assertEquals(emptyList<String>(), reopened.offered(listOf(track("fr.1", CoreAudioFileState.Present))))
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
        val downloading =
            listOf(track("de.1", download = CoreDownloadState.DOWNLOADING), track("fr.1", CoreAudioFileState.Present))
        assertEquals(emptyList<String>(), changes.offered(downloading))
        assertEquals(1, changes.log.of("item").size)
        assertEquals(1, changes.log.replacementsOf("item").size)

        val saved = listOf(track("de.1", CoreAudioFileState.Present), track("fr.1", CoreAudioFileState.Present))
        changes.log.reconcile("item", saved)

        assertEquals(listOf("German audio is saved.", "French is still on this phone."), changes.notices(saved))
        assertEquals(listOf("fr.1"), changes.offered(saved))
        // Nothing was removed: the class that removes is not even asked.
        assertTrue(changes.log.of("item").none { it.kind == AudioChangeKind.Remove && it.phase == AudioChangePhase.Done })
    }

    /** The removals the page would offer now. */
    private fun AudioLanguageChanges.offered(inventory: List<CoreAudioInventoryTrack>) =
        audioRemovalsReady(log.replacementsOf("item"), inventory).map { it.old.trackId }

    private val spanish = AudioTarget("es.1", "Spanish")

    private fun saved(id: String) = track(id, CoreAudioFileState.Present)

    /** German is to be replaced by French and Spanish, and all three are on the phone. */
    private val allSaved = listOf(saved("de.1"), saved("fr.1"), saved("es.1"))

    private fun AudioLanguageChanges.replaceGerman() = runBlocking {
        add("item", listOf(french, spanish), listOf(german), gateway).await()
    }

    /**
     * R1: French and Spanish replace German. The results are dismissed while Spanish is still
     * downloading, French is lost, then Spanish finishes. German must not be offered.
     */
    @Test
    fun aLostReplacementStillBlocksRemovalAfterTheResultsWereDismissed() {
        val changes = changes()
        assertTrue(changes.replaceGerman())
        val oneSaved =
            listOf(saved("de.1"), saved("fr.1"), track("es.1", download = CoreDownloadState.DOWNLOADING))
        changes.log.reconcile("item", oneSaved)
        assertEquals(emptyList<String>(), changes.offered(oneSaved))
        changes.log.acknowledge("item", oneSaved)

        val lost = listOf(saved("de.1"), track("fr.1", CoreAudioFileState.Missing), saved("es.1"))
        changes.log.reconcile("item", lost)

        assertEquals("French is not on this phone", emptyList<String>(), changes.offered(lost))
        assertEquals(
            listOf("Spanish audio is saved.", "German was kept.", "French needs attention: its file is missing."),
            changes.notices(lost),
        )
        val reopened = changes()
        reopened.log.reconcile("item", lost)
        assertEquals("nor after a restart", emptyList<String>(), reopened.offered(lost))

        // Repairing French is enough: Spanish is not asked for again.
        reopened.log.reconcile("item", allSaved)
        assertEquals(listOf("de.1"), reopened.offered(allSaved))
    }

    @Test
    fun everyKindOfUnplayableReplacementBlocksTheWholeRemovalAndIsNamed() {
        val changes = changes()
        changes.replaceGerman()
        changes.log.reconcile("item", allSaved)
        val cases = listOf(
            track("fr.1", CoreAudioFileState.Missing) to "its file is missing",
            track("fr.1", CoreAudioFileState.Damaged) to "its file is damaged",
            track("fr.1", CoreAudioFileState.Inaccessible) to "its file can't be checked right now",
            track("fr.1", CoreAudioFileState.UnsafePath) to "its file can't be used",
            track("fr.1", download = CoreDownloadState.FAILED) to "its download failed",
            track("fr.1", download = CoreDownloadState.CANCELED) to "its download was canceled",
            // A finished download says nothing about the file.
            track("fr.1", download = CoreDownloadState.COMPLETED) to "it is not saved",
            null to "it is not saved",
        )
        cases.forEach { (bad, why) ->
            val inventory = listOfNotNull(saved("de.1"), bad, saved("es.1"))
            assertEquals(why, emptyList<String>(), changes.offered(inventory))
            assertEquals(
                listOf("German was kept.", "French needs attention: $why."),
                audioChangeNotices(emptyList(), changes.log.replacementsOf("item"), inventory),
            )
        }
        // A download still pending blocks too, even beside a file that looks sound.
        listOf(CoreDownloadState.QUEUED, CoreDownloadState.DOWNLOADING, CoreDownloadState.PAUSED).forEach {
            val inventory = listOf(saved("de.1"), track("fr.1", CoreAudioFileState.Present, it), saved("es.1"))
            assertEquals(it.name, emptyList<String>(), changes.offered(inventory))
        }
        assertEquals(listOf("de.1"), changes.offered(allSaved))
    }

    @Test
    fun aFailedReplacementCanBeRetriedWithoutAskingForTheSavedOneAgain() = runBlocking {
        val changes = changes()
        changes.replaceGerman()
        val failed =
            listOf(saved("de.1"), saved("fr.1"), track("es.1", download = CoreDownloadState.FAILED, error = "no"))
        changes.log.reconcile("item", failed)
        assertEquals(
            listOf("Could not add Spanish: no.", "French audio is saved.", "German was kept."),
            changes.notices(failed),
        )
        changes.log.acknowledge("item", failed)
        assertEquals(emptyList<String>(), changes.notices(failed))
        gateway.addedAudioLanguages.clear()

        changes.repair("item", spanish, "/library", gateway, neverSaved = true).await()
        assertTrue(changes.notices(failed).contains("Downloading Spanish audio. See Downloads."))
        changes.log.reconcile("item", allSaved)
        assertTrue(changes.notices(allSaved).contains("Spanish audio is saved."))

        assertEquals(emptyList<Pair<String, String>>(), gateway.addedAudioLanguages)
        assertEquals(listOf("de.1"), changes.offered(allSaved))
    }

    @Test
    fun aStoredLanguageFetchedAgainIsRepaired() = runBlocking {
        val changes = changes()
        changes.repair("item", spanish, "/library", gateway).await()
        assertEquals(listOf("Downloading Spanish audio again. See Downloads."), changes.notices())
        changes.log.reconcile("item", allSaved)
        assertEquals(listOf("Spanish audio is repaired."), changes.notices(allSaved))
    }

    @Test
    fun aDismissedOfferStaysDismissedUntilWhatItDependsOnChanges() {
        val changes = changes()
        changes.replaceGerman()
        changes.log.reconcile("item", allSaved)
        assertTrue(
            audioResultsDismissable(changes.log.of("item"), changes.log.replacementsOf("item"), allSaved),
        )
        changes.log.acknowledge("item", allSaved)

        val reopened = changes()
        reopened.log.reconcile("item", allSaved)
        assertEquals(emptyList<String>(), reopened.offered(allSaved))
        assertEquals(emptyList<String>(), reopened.notices(allSaved))
        assertEquals("the requirement is kept", 1, reopened.log.replacementsOf("item").size)

        val lost = listOf(saved("de.1"), saved("es.1"))
        reopened.log.reconcile("item", lost)
        assertEquals(
            listOf("German was kept.", "French needs attention: it is not saved."),
            reopened.notices(lost),
        )
        reopened.log.reconcile("item", allSaved)
        assertEquals(listOf("de.1"), reopened.offered(allSaved))
    }

    @Test
    fun aLaterRequestKeepsWaitingForWhatIsStillComing() = runBlocking {
        val changes = changes()
        changes.add("item", listOf(french), listOf(german), gateway).await()
        changes.add("item", listOf(spanish), listOf(german), gateway).await()

        assertEquals(
            listOf("es.1", "fr.1"),
            changes.log.replacement("item", "de.1")?.required?.map { it.trackId },
        )
    }

    @Test
    fun aPendingRequestStoredTheOldWayKeepsItsRequirement() {
        // As the previous build wrote it, after French's own result had been dismissed.
        val old = Stored(
            "item\tes.1\tSpanish\tAdd\tDone\t\t\ttrue\n" +
                "item\tde.1\tGerman\tRemove\tOffered\t\tfr.1%2Ces.1\tfalse",
        )

        val changes = changes(old)

        assertEquals(listOf("es.1"), changes.log.of("item").map { it.trackId })
        assertEquals(
            listOf(AudioTarget("fr.1", ""), spanish),
            changes.log.replacement("item", "de.1")?.required,
        )
        val lost = listOf(saved("de.1"), saved("es.1"))
        assertEquals(emptyList<String>(), changes.offered(lost))
        assertEquals(listOf("de.1"), changes.offered(allSaved))
        // What is written back is read the same way.
        changes.log.acknowledge("item")
        assertEquals(changes.log.replacementsOf("item"), changes(old).log.replacementsOf("item"))
    }

    @Test
    fun anIncompletePendingRequestNeedsAFreshSelection() {
        val incomplete = listOf(
            "item\tde.1\tGerman\tRemove\tOffered\t\t\tfalse",
            // Ids and names that do not match cannot be whole.
            "!replacement\titem\tde.1\tGerman\tfr.1%2Ces.1\tFrench\t",
        )
        incomplete.forEach { line ->
            val changes = changes(Stored(line))
            changes.log.reconcile("item", allSaved)

            assertEquals(line, emptyList<String>(), changes.offered(allSaved))
            assertEquals(
                listOf("German was kept. Choose your languages again to replace it."),
                changes.notices(allSaved),
            )
        }
    }

    private class Removals(private val answer: CoreReplacedAudioRemoval) : AppLibraryMutationGateway {
        val replaced = mutableListOf<Pair<String, List<String>>>()
        val standalone = mutableListOf<String>()

        override fun renameDisplayTitle(itemId: String, displayTitle: String) =
            CoreGatewayResult<String?>(null, null)

        override fun removeLibraryItem(libraryRoot: String, itemId: String, confirmed: Boolean) =
            CoreGatewayResult(false, null)

        override fun removeAudioLanguage(libraryRoot: String, itemId: String, trackId: String, confirmed: Boolean) =
            CoreGatewayResult(true, null).also { standalone += trackId }

        override fun removeReplacedAudioLanguage(
            libraryRoot: String,
            itemId: String,
            trackId: String,
            replacementTrackIds: List<String>,
            confirmed: Boolean,
        ) = CoreGatewayResult(answer, null).also { replaced += trackId to replacementTrackIds }

        override fun close() = Unit
    }

    @Test
    fun aReplacedRemovalSendsItsWholeRequirementAndARejectionKeepsIt() = runBlocking {
        val changes = changes()
        changes.replaceGerman()
        changes.log.reconcile("item", allSaved)
        val refusing = Removals(CoreReplacedAudioRemoval(false, listOf("fr.1")))
        val replacement = changes.log.replacement("item", "de.1")!!

        assertFalse(changes.removeReplaced(replacement, "/library") { refusing }.await())

        assertEquals(listOf("de.1" to listOf("fr.1", "es.1")), refusing.replaced)
        assertTrue(refusing.standalone.isEmpty())
        assertEquals(replacement, changes().log.replacement("item", "de.1"))
        assertTrue("Could not remove German: French needs attention." in changes.notices(allSaved))

        val accepting = Removals(CoreReplacedAudioRemoval(true))
        assertTrue(changes.removeReplaced(replacement, "/library") { accepting }.await())
        assertEquals(listOf("de.1" to listOf("fr.1", "es.1")), accepting.replaced)
        assertTrue(changes().log.replacementsOf("item").isEmpty())
    }

    @Test
    fun aRemovalOfItsOwnDependsOnNothing() = runBlocking {
        val changes = changes()
        changes.replaceGerman()
        val removals = Removals(CoreReplacedAudioRemoval(false))

        assertTrue(changes.remove("item", listOf(german), "/library") { removals }.await())

        assertEquals(listOf("de.1"), removals.standalone)
        assertTrue(removals.replaced.isEmpty())
        assertTrue(changes.log.replacementsOf("item").isEmpty())
    }

    @Test
    fun aBlockedConfirmationSaysWhichLanguageNeedsAttention() {
        val changes = changes()
        changes.replaceGerman()
        val inventory = listOf(saved("de.1"), track("fr.1", CoreAudioFileState.Missing), saved("es.1"))

        assertEquals(
            "German can't be removed now. French needs attention: its file is missing.",
            audioRemovalBlockedWarning(changes.log.replacement("item", "de.1")!!, inventory),
        )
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
