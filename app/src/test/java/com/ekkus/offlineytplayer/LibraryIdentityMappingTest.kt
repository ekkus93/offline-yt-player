package com.ekkus.offlineytplayer

import com.ekkus.offlineytplayer.coregateway.*
import com.ekkus.offlineytplayer.ui.LibraryScreenState
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryIdentityMappingTest {
    private fun item(id: String) = CoreLibraryItem(id, CoreSourceIdentity("fixture", id, null), "Fixture", 1000, "720p", 1, 0, true)
    private fun asset(id: String) = CoreLibraryPlaybackAsset(id, "fixture.mp4", null, true, null)
    private fun map(items: List<CoreLibraryItem>, assets: List<CoreLibraryPlaybackAsset>) =
        CoreGatewayResult(value = items, error = null).toLibraryScreenState(
            File("."), CoreGatewayResult(value = assets, error = null),
        )

    // Deletes each temp file or directory tree without following symbolic links, so a
    // link a test planted can never lead cleanup outside the tree it belongs to.
    private fun deleteTree(vararg roots: File) {
        for (root in roots) {
            val path = root.toPath()
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) continue
            Files.walk(path).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }

    @Test fun duplicateLibraryIdsFailClosed() {
        assertTrue(map(listOf(item("same"), item("same")), listOf(asset("same"))) is LibraryScreenState.Failed)
    }

    @Test fun blankLibraryIdsFailClosed() {
        assertTrue(map(listOf(item(" ")), listOf(asset(" "))) is LibraryScreenState.Failed)
    }

    @Test fun duplicatePlaybackIdsFailClosed() {
        assertTrue(map(listOf(item("one")), listOf(asset("one"), asset("one"))) is LibraryScreenState.Failed)
    }

    @Test fun blankPlaybackIdsFailClosed() {
        assertTrue(map(listOf(item("one")), listOf(asset("one"), asset(" "))) is LibraryScreenState.Failed)
    }

    @Test fun relativeTraversalPlaybackPathFailsClosed() {
        val escaped = CoreLibraryPlaybackAsset("one", "../outside.mp4", null, true, null)
        assertTrue(map(listOf(item("one")), listOf(escaped)) is LibraryScreenState.Failed)
    }

    @Test fun absolutePlaybackPathFailsClosed() {
        val escaped = CoreLibraryPlaybackAsset("one", "/tmp/outside.mp4", null, true, null)
        assertTrue(map(listOf(item("one")), listOf(escaped)) is LibraryScreenState.Failed)
    }

    @Test fun symlinkEscapingLibraryRootFailsClosed() {
        val root = java.nio.file.Files.createTempDirectory("playback-root").toFile()
        val outside = java.nio.file.Files.createTempFile("playback-outside", ".mp4").toFile()
        val link = File(root, "link.mp4")
        try {
            java.nio.file.Files.createSymbolicLink(link.toPath(), outside.toPath())
            val result = CoreGatewayResult(value = listOf(item("one")), error = null)
                .toLibraryScreenState(root, CoreGatewayResult(value = listOf(
                    CoreLibraryPlaybackAsset("one", "link.mp4", null, true, null),
                ), error = null))
            assertTrue(result is LibraryScreenState.Failed)
        } finally {
            deleteTree(root, outside)
        }
    }

    @Test fun linkedFileInsideLibraryCannotBorrowAnotherItemsPlayback() {
        val root = java.nio.file.Files.createTempDirectory("playback-linked-file").toFile()
        val owned = File(root, "owned.mp4")
        val linked = File(root, "borrowed.mp4")
        try {
            owned.writeBytes(byteArrayOf(1, 2, 3))
            java.nio.file.Files.createSymbolicLink(linked.toPath(), owned.toPath())
            val mapped = CoreGatewayResult(value = listOf(item("one")), error = null)
                .toLibraryScreenState(root, CoreGatewayResult(value = listOf(
                    CoreLibraryPlaybackAsset("one", "borrowed.mp4", null, true, null),
                ), error = null))
            assertTrue(mapped is LibraryScreenState.Failed)
            assertTrue(owned.readBytes().contentEquals(byteArrayOf(1, 2, 3)))
        } finally {
            deleteTree(root)
        }
    }

    @Test fun linkedParentInsideLibraryCannotBorrowAnotherItemsPlayback() {
        val root = java.nio.file.Files.createTempDirectory("playback-linked-parent").toFile()
        val items = File(root, "items")
        val owned = File(items, "owner")
        val linked = File(items, "other")
        val video = File(owned, "video.mp4")
        try {
            owned.mkdirs()
            video.writeBytes(byteArrayOf(4, 5, 6))
            java.nio.file.Files.createSymbolicLink(linked.toPath(), owned.toPath())
            val mapped = CoreGatewayResult(value = listOf(item("one")), error = null)
                .toLibraryScreenState(root, CoreGatewayResult(value = listOf(
                    CoreLibraryPlaybackAsset("one", "items/other/video.mp4", null, true, null),
                ), error = null))
            assertTrue(mapped is LibraryScreenState.Failed)
            assertTrue(video.readBytes().contentEquals(byteArrayOf(4, 5, 6)))
        } finally {
            deleteTree(root)
        }
    }

    @Test fun symlinkedLibraryRootCannotResolveExternalPlaybackAssets() {
        val container = java.nio.file.Files.createTempDirectory("playback-root-container").toFile()
        val externalRoot = java.nio.file.Files.createTempDirectory("playback-external-root").toFile()
        val linkedRoot = File(container, "library-link")
        val externalAsset = File(externalRoot, "video.mp4")
        try {
            externalAsset.writeBytes(byteArrayOf(10, 20, 30))
            java.nio.file.Files.createSymbolicLink(linkedRoot.toPath(), externalRoot.toPath())
            val mapped = CoreGatewayResult(value = listOf(item("one")), error = null)
                .toLibraryScreenState(linkedRoot, CoreGatewayResult(value = listOf(
                    CoreLibraryPlaybackAsset("one", "video.mp4", null, true, null),
                ), error = null))
            assertTrue(mapped is LibraryScreenState.Failed)
            assertTrue(safeLocalPlaybackPath(linkedRoot, "video.mp4") == null)
            assertTrue(externalAsset.readBytes().contentEquals(byteArrayOf(10, 20, 30)))
        } finally {
            deleteTree(container, externalRoot)
        }
    }

    @Test fun regularFileCannotServeAsPlaybackLibraryRoot() {
        val root = java.nio.file.Files.createTempFile("playback-root-file", ".tmp").toFile()
        try {
            assertTrue(safeLocalPlaybackPath(root, "video.mp4") == null)
        } finally {
            deleteTree(root)
        }
    }

    @Test fun validNestedPlaybackPathStaysWithinLibraryRoot() {
        val root = java.nio.file.Files.createTempDirectory("playback-root").toFile()
        val media = File(root, "items/one/video.mp4")
        try {
            assertTrue(media.parentFile!!.mkdirs())
            media.writeBytes(byteArrayOf(1, 2, 3))
            val path = "items/one/video.mp4"
            val result = CoreGatewayResult(value = listOf(item("one")), error = null)
                .toLibraryScreenState(root, CoreGatewayResult(value = listOf(
                    CoreLibraryPlaybackAsset("one", path, null, true, null),
                ), error = null))
            assertTrue(result is LibraryScreenState.Ready)
            assertTrue(safeLocalPlaybackPath(root, path) == media.canonicalPath)
        } finally {
            deleteTree(root)
        }
    }

    @Test fun validDistinctIdsRemainReady() {
        val root = java.nio.file.Files.createTempDirectory("playback-valid-file").toFile()
        val media = File(root, "fixture.mp4")
        try {
            media.writeBytes(byteArrayOf(1, 2, 3))
            val mapped = CoreGatewayResult(value = listOf(item("one")), error = null)
                .toLibraryScreenState(root, CoreGatewayResult(value = listOf(asset("one")), error = null))
            assertTrue(mapped is LibraryScreenState.Ready)
        } finally {
            deleteTree(root)
        }
    }

    @Test fun missingPersistedPlaybackFileFailsClosed() {
        val root = java.nio.file.Files.createTempDirectory("playback-missing-file").toFile()
        try {
            assertTrue(safeLocalPlaybackPath(root, "fixture.mp4") == null)
            val mapped = CoreGatewayResult(value = listOf(item("one")), error = null)
                .toLibraryScreenState(root, CoreGatewayResult(value = listOf(asset("one")), error = null))
            assertTrue(mapped is LibraryScreenState.Failed)
        } finally {
            deleteTree(root)
        }
    }

    @Test fun directoryCannotBePresentedAsPlayableMedia() {
        val root = java.nio.file.Files.createTempDirectory("playback-directory-media").toFile()
        val directory = File(root, "fixture.mp4")
        try {
            assertTrue(directory.mkdir())
            assertTrue(safeLocalPlaybackPath(root, "fixture.mp4") == null)
            val mapped = CoreGatewayResult(value = listOf(item("one")), error = null)
                .toLibraryScreenState(root, CoreGatewayResult(value = listOf(asset("one")), error = null))
            assertTrue(mapped is LibraryScreenState.Failed)
        } finally {
            deleteTree(root)
        }
    }
}
