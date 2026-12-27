package com.ekkus.offlineytplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AddWorkflowExistingDownloadTest {
    @Test
    fun theCoreRefusalsReadAsPlainWording() {
        // The keys are the core's ENQUEUE_* constants, pinned on the Rust side by
        // enqueue_refusal_messages_match_the_android_mapping.
        assertEquals(
            ExistingDownloadNotice("This video is already in your library.", isError = false),
            AddWorkflowPolicy.existingDownloadNotice("download is already in the library"),
        )
        assertEquals(
            ExistingDownloadNotice("This video is already in Downloads.", isError = false),
            AddWorkflowPolicy.existingDownloadNotice("download is already in downloads"),
        )
        assertEquals(
            ExistingDownloadNotice("This download failed earlier. Retry it in Downloads.", isError = true),
            AddWorkflowPolicy.existingDownloadNotice("download failed earlier; retry it in downloads"),
        )
        assertEquals(
            ExistingDownloadNotice("Remove this download in Downloads, then add the video again.", isError = true),
            AddWorkflowPolicy.existingDownloadNotice("download needs a new choice; remove it in downloads first"),
        )
    }

    @Test
    fun otherCoreErrorsAreLeftToTheGenericPath() {
        assertNull(AddWorkflowPolicy.existingDownloadNotice("Cannot enqueue an unsupported source URL"))
        assertNull(AddWorkflowPolicy.existingDownloadNotice(""))
    }
}
