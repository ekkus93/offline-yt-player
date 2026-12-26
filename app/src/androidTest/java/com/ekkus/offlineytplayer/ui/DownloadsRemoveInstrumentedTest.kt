package com.ekkus.offlineytplayer.ui

import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Removing a finished download takes its row and partial files away for good: the real app, its
 * own database and core, and downloads seeded the way the core stores them.
 */
@RunWith(AndroidJUnit4::class)
class DownloadsRemoveInstrumentedTest : LibraryAudioLanguagesTestBase() {
    @Test
    fun anUnreachableServerReadsAsNoConnection() {
        seed("broken", "Broken video", "Failed")
        openApp().use {
            openDownloads("Broken video")
            compose.onNodeWithText("Stopped: no connection").assertExists()
        }
    }

    @Test
    fun removingAFailedRowDeletesItsPartialFileAndSurvivesReopening() = removeAndReopen("Failed")

    @Test
    fun removingACanceledRowDeletesItsPartialFileAndSurvivesReopening() = removeAndReopen("Canceled")

    private fun removeAndReopen(state: String) {
        val partial = seed("broken", "Broken video", state)
        seed("kept", "Kept video", "Paused")
        openApp().use {
            openDownloads("Broken video")
            compose.onNodeWithText("Remove").performClick()
            compose.waitUntil(10_000) { !exists(hasText("Broken video")) }
        }
        assertFalse("the partial file is left behind", partial.exists())
        openApp().use {
            openDownloads("Kept video")
            compose.onNodeWithText("Broken video").assertDoesNotExist()
        }
    }

    private fun openDownloads(title: String) {
        val tab = hasContentDescription(AppDestination.Downloads.accessibilityLabel)
        compose.waitUntil(20_000) { exists(tab) }
        compose.onNode(tab).performClick()
        compose.waitUntil(20_000) { exists(hasText(title)) }
    }

    /** Writes a download in [state] with a partial file, and returns that file. */
    private fun seed(job: String, title: String, state: String): File {
        val partial = File(context.filesDir, "items/$job/.video.mp4.partial")
        checkNotNull(partial.parentFile).mkdirs()
        partial.writeText("half a video")
        val plan = """{"source":{"provider":"fixture","media_id":"$job","canonical_url":null},"title":"$title",""" +
            """"quality":{"choice_id":"720p","label":"720p","estimated_bytes":100,"video_height":720,""" +
            """"audio_only":false,"compatibility":"Preferred"},"assets":[{"asset_id":"video","kind":"Video",""" +
            """"url":"http://127.0.0.1:1/a.mp4","relative_path":"items/$job/video.mp4","expected_bytes":null,""" +
            """"expected_sha256":null,"mime_type":"video/mp4"}]}"""
        val error = """{"kind":"NetworkUnavailable","message":"Unable to connect to download server","retryable":true}"""
        SQLiteDatabase.openDatabase(database.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS download_work_items (" +
                    "job_id TEXT PRIMARY KEY, plan_json TEXT NOT NULL, created_at_epoch_ms INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS download_presentations (job_id TEXT PRIMARY KEY, display_title TEXT NOT NULL)",
            )
            db.execSQL(
                "INSERT INTO download_jobs (job_id, state_json, bytes_downloaded, total_bytes, attempt, " +
                    "retry_at_epoch_ms, error_json) VALUES(?, ?, 12, 100, 1, NULL, ?)",
                arrayOf<Any?>(job, "\"$state\"", error.takeIf { state == "Failed" }),
            )
            db.execSQL("INSERT INTO download_work_items VALUES(?, ?, 1)", arrayOf<Any>(job, plan))
            db.execSQL("INSERT INTO download_presentations VALUES(?, ?)", arrayOf<Any>(job, title))
        }
        return partial
    }
}
