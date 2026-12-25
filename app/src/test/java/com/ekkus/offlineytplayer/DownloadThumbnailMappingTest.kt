package com.ekkus.offlineytplayer

import com.ekkus.offlineytplayer.coregateway.CoreDownloadSnapshot
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.ui.DownloadsScreenState
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A row only gets a thumbnail path for a real file inside the library. */
class DownloadThumbnailMappingTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun thumbnailPath(relativePath: String?, libraryRoot: File?): String? {
        val snapshot = CoreDownloadSnapshot(
            jobId = "job",
            state = CoreDownloadState.DOWNLOADING,
            bytesDownloaded = 0,
            totalBytes = null,
            attempt = 1,
            retryAtEpochMs = null,
            lastError = null,
            thumbnailRelativePath = relativePath,
        )
        val state = CoreGatewayResult(value = listOf(snapshot), error = null)
            .toDownloadsScreenState(mapOf("job" to "Video"), libraryRoot = libraryRoot)
        return (state as DownloadsScreenState.Ready).rows.single().thumbnailPath
    }

    @Test
    fun aStoredThumbnailBecomesAnAbsolutePathInTheLibrary() {
        val root = folder.newFolder("library")
        val file = File(root, "items/a/thumbnail.jpg").apply { parentFile!!.mkdirs(); writeText("art") }

        assertEquals(file.canonicalPath, thumbnailPath("items/a/thumbnail.jpg", root))
    }

    @Test
    fun absentEscapingLinkedAndUnknownArtworkKeepThePlaceholder() {
        val root = folder.newFolder("library")
        val outside = folder.newFile("outside.jpg").apply { writeText("art") }
        Files.createSymbolicLink(File(root, "linked.jpg").toPath(), outside.toPath())

        assertNull(thumbnailPath(null, root))
        assertNull(thumbnailPath("items/a/thumbnail.jpg", root))
        assertNull(thumbnailPath("../outside.jpg", root))
        assertNull(thumbnailPath(outside.absolutePath, root))
        assertNull(thumbnailPath("linked.jpg", root))
        assertNull(thumbnailPath("linked.jpg", null))
    }
}
