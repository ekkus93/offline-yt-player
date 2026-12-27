package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreSubtitleInventoryTrack
import com.ekkus.offlineytplayer.coregateway.FakeDownloadControlGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleChangesTest {
    private val gateway = FakeDownloadControlGateway()
    private val changes = SubtitleChanges(CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
    private val english = AudioTarget("en.1", "English")

    private fun track(
        state: CoreAudioFileState = CoreAudioFileState.NotSaved,
        download: CoreDownloadState? = null,
        error: String? = null,
    ) = CoreSubtitleInventoryTrack("en.1", "en", fileState = state, downloadState = download, downloadError = error)

    private fun notices() = subtitleChangeNotices(changes.changes.value)

    @Test
    fun anAdditionIsAskedForOnceAndFollowsItsDownload() = runBlocking {
        assertTrue(changes.add("item", listOf(english), gateway).await())
        changes.add("item", listOf(english), gateway).await()

        assertEquals(listOf("item" to "en.1"), gateway.addedSubtitles)
        assertEquals(listOf("Downloading English subtitles. See Downloads."), notices())

        changes.reconcile("item", listOf(track(download = CoreDownloadState.DOWNLOADING)))
        changes.reconcile("item", listOf(track(state = CoreAudioFileState.Present)))
        assertEquals(listOf("English subtitles are saved."), notices())

        // Removed since: the old good news no longer holds.
        changes.reconcile("item", emptyList())
        assertEquals(emptyList<String>(), notices())
    }

    @Test
    fun aRefusalIsSaidAndCanBeDismissed() = runBlocking {
        gateway.addSubtitleResult = CoreGatewayResult(
            null,
            CoreGatewayError("NoCompatibleFormat", "The source no longer offers these subtitles", false),
        )

        assertFalse(changes.add("item", listOf(english), gateway).await())

        assertEquals(
            listOf("Could not add English subtitles: The source no longer offers these subtitles."),
            notices(),
        )
        changes.acknowledge("item")
        assertEquals(emptyList<String>(), notices())
    }

    @Test
    fun aFailedDownloadGivesItsReasonAndAClearedOneSaysNothing() = runBlocking {
        changes.add("item", listOf(english), gateway).await()
        changes.reconcile("item", listOf(track(download = CoreDownloadState.FAILED, error = "The link expired")))
        assertEquals(listOf("Could not add English subtitles: The link expired."), notices())

        changes.acknowledge("item")
        changes.add("item", listOf(english), gateway).await()
        changes.reconcile("item", listOf(track(download = CoreDownloadState.DOWNLOADING)))
        changes.reconcile("item", emptyList())
        assertNull(changes.find("item", "en.1"))
    }

    @Test
    fun aQueuedDownloadAndroidRefusedSaysSo() = runBlocking {
        gateway.repairSubtitleResult =
            CoreGatewayResult("job", CoreGatewayError("scheduler_rejected", "refused", true))

        assertFalse(changes.repair("item", english, "/library", gateway).await())

        assertEquals(listOf(Triple("/library", "item", "en.1")), gateway.repairedSubtitles)
        assertEquals(listOf("English subtitles were queued but Android could not start them."), notices())
    }

    @Test
    fun retryingSubtitlesThatWereNeverSavedAddsThemAndOthersAreRepaired() = runBlocking {
        for ((neverSaved, expected) in listOf(true to "saved", false to "repaired")) {
            changes.repair("item", english, "/library", gateway, neverSaved).await()
            changes.reconcile("item", listOf(track(state = CoreAudioFileState.Present)))
            assertEquals(listOf("English subtitles are $expected."), notices())
            changes.acknowledge("item")
        }
    }
}
