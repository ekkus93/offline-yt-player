package com.ekkus.offlineytplayer.ui

import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.coregateway.CoreDownloadSnapshot
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiCoreGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiDownloadControlGateway
import com.ekkus.offlineytplayer.toDownloadsScreenState
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Downloads rows show the thumbnail the phone already holds. The rows are built by the
 * production mapping from local files only; there is no gateway or network behind them.
 */
@RunWith(AndroidJUnit4::class)
class DownloadsThumbnailInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    private val root = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "download-art-test")

    @Before
    fun prepare() {
        root.deleteRecursively()
        check(root.mkdirs())
    }

    @After
    fun remove() {
        root.deleteRecursively()
    }

    private fun image(name: String, width: Int, height: Int): String {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.RED)
        File(root, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        return name
    }

    private fun snapshot(id: String, thumbnail: String?) = CoreDownloadSnapshot(
        jobId = id,
        state = CoreDownloadState.DOWNLOADING,
        bytesDownloaded = 1,
        totalBytes = 2,
        attempt = 1,
        retryAtEpochMs = null,
        lastError = null,
        thumbnailRelativePath = thumbnail,
    )

    @Test
    fun aRowShowsValidArtworkAndOtherwiseKeepsItsPlaceholder() {
        File(root, "broken.jpg").writeText("not an image")
        val snapshots = listOf(
            snapshot("valid", image("valid.png", 1280, 720)),
            snapshot("absent", "absent.png"),
            snapshot("broken", "broken.jpg"),
            // Too large to decode at all.
            snapshot("huge", image("huge.png", 4_100, 100)),
        )
        val state = CoreGatewayResult(value = snapshots, error = null)
            .toDownloadsScreenState(snapshots.associate { it.jobId to "Video ${it.jobId}" }, libraryRoot = root)
        compose.setContent { OfflineYTPlayerTheme { DownloadsScreen(state = state) } }

        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag(DownloadThumbnailLoadedTag + "valid", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        val art = compose.onNodeWithTag(DownloadThumbnailLoadedTag + "valid", useUnmergedTree = true)
        art.assertIsDisplayed()
        val pixels = art.captureToImage().toPixelMap()
        assertEquals(androidx.compose.ui.graphics.Color.Red, pixels[pixels.width / 2, pixels.height / 2])
        for (id in listOf("absent", "broken", "huge")) {
            compose.onNodeWithText("Video $id").assertIsDisplayed()
            compose.onAllNodesWithTag(DownloadThumbnailLoadedTag + id, useUnmergedTree = true)
                .fetchSemanticsNodes().let { assertTrue("$id has no artwork", it.isEmpty()) }
        }
    }

    @Test
    fun theNativeQueueNamesThePlannedThumbnail() {
        val database = File(root, "library.sqlite").absolutePath
        GeneratedUniffiCoreGateway.open(database).use { gateway ->
            GeneratedUniffiDownloadControlGateway.open(database).use { controls ->
                assertEquals(true, controls.enqueueAsync("job-art").get(10, TimeUnit.SECONDS).value)
                SQLiteDatabase.openDatabase(database, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS download_work_items (" +
                            "job_id TEXT PRIMARY KEY, plan_json TEXT NOT NULL, created_at_epoch_ms INTEGER NOT NULL)",
                    )
                    db.execSQL(
                        "INSERT INTO download_work_items VALUES(?, ?, 1)",
                        arrayOf<Any>("job-art", PLAN_WITH_THUMBNAIL),
                    )
                }

                val queued = checkNotNull(gateway.listDownloadQueueAsync().get(10, TimeUnit.SECONDS).value)

                assertEquals("items/a/thumbnails/thumbnail.jpg", queued.single().thumbnailRelativePath)
            }
        }
    }

    @Test
    fun rowArtworkIsDecodedFarBelowItsFileSize() {
        val path = File(root, image("large.png", 1920, 1080)).absolutePath

        val decoded = checkNotNull(decodeLibraryThumbnail(path, DownloadThumbnailTargetEdge))

        assertEquals(480 to 270, decoded.width to decoded.height)
        assertNull(decodeLibraryThumbnail(File(root, "missing.png").absolutePath, DownloadThumbnailTargetEdge))
    }

    private companion object {
        const val PLAN_WITH_THUMBNAIL =
            """{"source":{"provider":"fixture","media_id":"a","canonical_url":null},"title":"Art",""" +
                """"quality":{"choice_id":"720p","label":"720p","estimated_bytes":1,"video_height":720,""" +
                """"audio_only":false,"compatibility":"Preferred"},"assets":[{"asset_id":"thumbnail",""" +
                """"kind":"Thumbnail","url":"http://127.0.0.1/a.jpg",""" +
                """"relative_path":"items/a/thumbnails/thumbnail.jpg","expected_bytes":null,""" +
                """"expected_sha256":null,"mime_type":"image/jpeg"}]}"""
    }
}
