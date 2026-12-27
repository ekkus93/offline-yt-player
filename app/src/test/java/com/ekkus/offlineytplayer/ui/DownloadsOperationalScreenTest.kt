package com.ekkus.offlineytplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadsOperationalScreenTest {
    @Test
    fun downloadsScreenExposesEveryRuntimeFilter() {
        assertEquals(
            listOf("All", "Active", "Paused", "Failed", "Completed", "Canceled"),
            DownloadScreenPolicy.Filters,
        )
    }

    @Test
    fun downloadsScreenFiltersAgainstCurrentDurableState() {
        val active = row(DownloadUiState.Active)
        val completed = row(DownloadUiState.Completed)
        assertTrue(DownloadScreenPolicy.matchesFilter(active, "All"))
        assertTrue(DownloadScreenPolicy.matchesFilter(active, "Active"))
        assertFalse(DownloadScreenPolicy.matchesFilter(completed, "Active"))
        assertTrue(DownloadScreenPolicy.matchesFilter(completed, "Completed"))
        val canceled = row(DownloadUiState.Canceled)
        assertTrue(DownloadScreenPolicy.matchesFilter(canceled, "Canceled"))
        assertFalse(DownloadScreenPolicy.matchesFilter(canceled, "Active"))
    }

    @Test
    fun completedDownloadsDoNotExposeIllegalCancelAction() {
        assertEquals(
            emptyList<DownloadRowAction>(),
            DownloadScreenPolicy.legalActions(row(DownloadUiState.Completed)),
        )
        assertEquals(
            listOf(DownloadRowAction.Remove),
            DownloadScreenPolicy.legalActions(row(DownloadUiState.Canceled)),
        )
        assertEquals(
            listOf(DownloadRowAction.Pause, DownloadRowAction.Cancel),
            DownloadScreenPolicy.legalActions(row(DownloadUiState.Active)),
        )
        assertEquals(
            listOf(DownloadRowAction.Resume, DownloadRowAction.Cancel),
            DownloadScreenPolicy.legalActions(row(DownloadUiState.Paused)),
        )
        assertEquals(
            listOf(DownloadRowAction.Retry, DownloadRowAction.Remove),
            DownloadScreenPolicy.legalActions(row(DownloadUiState.Failed)),
        )
    }

    @Test
    fun aDownloadsMessageIsOutdatedOnceItsDownloadChangesStateOrLeaves() {
        val canceled = row(DownloadUiState.Canceled)
        assertFalse(DownloadScreenPolicy.messageIsOutdated(canceled.id, "Canceled", listOf(canceled)))
        // Re-added: the same job id downloads again.
        assertTrue(DownloadScreenPolicy.messageIsOutdated(canceled.id, "Canceled", listOf(canceled.copy(state = DownloadUiState.Active))))
        assertTrue(DownloadScreenPolicy.messageIsOutdated(canceled.id, "Canceled", emptyList()))
        // A row that had already gone when the message was shown.
        assertTrue(DownloadScreenPolicy.messageIsOutdated(canceled.id, null, listOf(canceled)))
    }

    @Test
    fun aQueuedAgainMessageHoldsUntilTheDownloadStarts() {
        val stopped = row(DownloadUiState.Failed).copy(id = "job")
        val queued = row(DownloadUiState.Active).copy(id = "job", queued = true)
        fun state(remembered: String?, vararg rows: DownloadRowModel) =
            DownloadScreenPolicy.queuedMessageState("job", remembered, rows.toList())

        // The list has not been refreshed yet, then shows it queued.
        assertEquals("Failed", state("Failed", stopped))
        assertEquals("Active", state("Failed", queued))
        assertEquals("Active", state("Active", queued))
        assertEquals("Active", state("Failed", queued.copy(queued = false, waitingLabel = "Waiting for Wi-Fi")))
        // It started, stopped again, finished, or left the list.
        assertNull(state("Active", queued.copy(queued = false)))
        assertNull(state("Active", stopped))
        assertNull(state("Failed", row(DownloadUiState.Completed).copy(id = "job")))
        assertNull(state("Active"))
    }

    @Test
    fun aLanguageDownloadRemovedWithItsVideoTakesItsMessageWithIt() {
        // The core drops the row when the video is removed; it does not turn it into Failed.
        val video = row(DownloadUiState.Completed)
        val language = row(DownloadUiState.Active).copy(id = "audio:fr:fr.4@item")
        assertTrue(DownloadScreenPolicy.messageIsOutdated(language.id, "Active", listOf(video)))
    }

    private fun row(state: DownloadUiState): DownloadRowModel = DownloadRowModel(
        id = state.name.lowercase(),
        title = state.name,
        state = state,
        percent = 42,
        size = "42 / 100 bytes",
        stateLabel = state.name,
        speedLabel = "Speed unavailable",
        etaLabel = "ETA unavailable",
    )
}
