package com.ekkus.offlineytplayer.downloads

import android.app.ActivityManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiCoreGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiDownloadControlGateway
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The pre-API-34 fallback service stops itself from its worker thread once the queue is empty,
 * while another thread may be asking it to start again. These tests force that ordering: the main
 * thread is held, so the second start stays undelivered while the worker finishes and settles.
 */
@RunWith(AndroidJUnit4::class)
class DownloadForegroundStopRaceInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = File(context.filesDir, DATABASE_NAME)
    private val scheduler = AndroidDownloadExecutionScheduler(context, sdkInt = 33)
    private val service = AtomicReference<Service?>()

    @Before
    fun prepare() {
        deleteRuntimeState()
        DownloadForegroundService.connectivityObserverFactoryForTesting = { serviceContext, onChanged ->
            service.set(serviceContext as Service)
            onChanged(DownloadConnectivity.Unmetered)
            Closeable { }
        }
    }

    @After
    fun cleanRuntimeState() {
        context.stopService(Intent(context, DownloadForegroundService::class.java))
        DownloadForegroundService.connectivityObserverFactoryForTesting = null
        deleteRuntimeState()
    }

    /**
     * A download enqueued and scheduled just as the previous one settles must still run. The
     * enqueue is placed after the settlement's queue read, which is the window in question.
     */
    @Test
    fun downloadScheduledWhileTheServiceStopsIsStillRun() {
        val first = "stop-race-first"
        val second = "stop-race-second"
        GatedFixtureServer().use { firstServer ->
            GatedFixtureServer().use { secondServer ->
                secondServer.release()
                startDownload(first, firstServer)
                holdingMainThread {
                    assertTrue(scheduler.schedule(DownloadScheduleRequest(second)).accepted)
                    firstServer.release()
                    waitForState(first, CoreDownloadState.COMPLETED)
                    waitForServiceToStop()
                    enqueue(second, secondServer)
                }
                waitForState(second, CoreDownloadState.COMPLETED)
            }
        }
    }

    /**
     * A start that arrives between the settlement leaving the foreground and stopping the
     * service is owed a startForeground(). Leaving the foreground here, before the second start,
     * gives the platform that order. Without the owed call Android kills the process.
     */
    @Test
    fun startArrivingAfterTheServiceLeftTheForegroundDoesNotCrashTheApp() {
        val first = "stop-race-background"
        GatedFixtureServer().use { server ->
            startDownload(first, server)
            holdingMainThread {
                requireNotNull(service.get()).stopForeground(Service.STOP_FOREGROUND_REMOVE)
                assertTrue(scheduler.schedule(DownloadScheduleRequest(first)).accepted)
                server.release()
                waitForState(first, CoreDownloadState.COMPLETED)
                waitForServiceToStop()
            }
            // A crash is delivered through the main thread, so give it time to arrive.
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            SystemClock.sleep(3_000)
        }
    }

    /** A notification action is a start too, but brings no work that should keep the service. */
    @Test
    fun cancelArrivingWhileTheServiceStopsStillLetsItStop() {
        val first = "stop-race-cancel"
        GatedFixtureServer().use { server ->
            startDownload(first, server)
            holdingMainThread {
                context.startService(
                    Intent(context, DownloadForegroundService::class.java)
                        .setAction(DownloadForegroundService.ACTION_CANCEL)
                        .putExtra(DownloadForegroundService.EXTRA_QUEUE_ITEM_ID, first),
                )
                server.release()
                waitForState(first, CoreDownloadState.COMPLETED)
                // Give the settlement time to ask for the stop while the cancel is undelivered.
                SystemClock.sleep(1_000)
            }
            waitForServiceToStop()
            assertTrue("service kept running with an empty queue", !serviceRunning())
        }
    }

    private fun startDownload(jobId: String, server: GatedFixtureServer) {
        enqueue(jobId, server)
        assertTrue(scheduler.schedule(DownloadScheduleRequest(jobId)).accepted)
        assertTrue("worker never requested the fixture", server.awaitRequest())
    }

    private fun holdingMainThread(block: () -> Unit) {
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            held.countDown()
            release.await(20, TimeUnit.SECONDS)
        }
        assertTrue("main thread was not held", held.await(10, TimeUnit.SECONDS))
        try {
            block()
        } finally {
            release.countDown()
        }
    }

    /**
     * Returns once the platform has brought the service down, or after a settlement has had time
     * to run without stopping it. Kept well under the startForeground() deadline.
     */
    private fun waitForServiceToStop() {
        val deadline = SystemClock.elapsedRealtime() + 3_000L
        while (serviceRunning() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
    }

    @Suppress("DEPRECATION") // getRunningServices still reports the caller's own services.
    private fun serviceRunning(): Boolean =
        context.getSystemService(ActivityManager::class.java)
            .getRunningServices(Int.MAX_VALUE)
            .any { it.service.className == DownloadForegroundService::class.java.name }

    private fun waitForState(jobId: String, expected: CoreDownloadState) {
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        var last: CoreDownloadState? = null
        GeneratedUniffiCoreGateway.open(database.absolutePath).use { core ->
            while (SystemClock.elapsedRealtime() < deadline) {
                val queue = core.listDownloadQueue()
                assertNull(queue.error)
                last = queue.value?.firstOrNull { it.jobId == jobId }?.state
                if (last == expected) return
                SystemClock.sleep(50)
            }
        }
        assertEquals("state of $jobId", expected, last)
    }

    private fun enqueue(jobId: String, server: GatedFixtureServer) {
        GeneratedUniffiDownloadControlGateway.open(database.absolutePath).use { controls ->
            // The work plan is written first: once the job is queued a settlement may claim it.
            createWorkTables()
            seedDurableWork(jobId, server.mediaUrl)
            val result = controls.enqueue(jobId)
            assertNull(result.error)
            assertEquals(true, result.value)
        }
    }

    private fun createWorkTables() = openDatabase().use { db ->
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS download_work_items (" +
                "job_id TEXT PRIMARY KEY, plan_json TEXT NOT NULL, created_at_epoch_ms INTEGER NOT NULL)",
        )
    }

    private fun openDatabase(): SQLiteDatabase =
        SQLiteDatabase.openDatabase(database.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)

    private fun seedDurableWork(jobId: String, mediaUrl: String) {
        val planJson = """
            {
              "source": {
                "provider": "direct-fixture",
                "media_id": "$jobId",
                "canonical_url": "https://fixture.invalid/$jobId"
              },
              "title": "Stop race fixture",
              "quality": {
                "choice_id": "fixture-720p",
                "label": "720p",
                "estimated_bytes": $PAYLOAD_BYTES,
                "video_height": 720,
                "audio_only": false,
                "compatibility": "Preferred"
              },
              "assets": [
                {
                  "asset_id": "video",
                  "kind": "Video",
                  "url": "$mediaUrl",
                  "relative_path": "items/$jobId/video.mp4",
                  "expected_bytes": $PAYLOAD_BYTES,
                  "expected_sha256": null,
                  "mime_type": "video/mp4"
                }
              ]
            }
        """.trimIndent()
        openDatabase().use { db ->
            db.insertOrThrow(
                "download_work_items",
                null,
                ContentValues().apply {
                    put("job_id", jobId)
                    put("plan_json", planJson)
                    put("created_at_epoch_ms", 1_700_000_000_000L)
                },
            )
        }
    }

    private fun deleteRuntimeState() {
        context.filesDir.listFiles()?.forEach { file ->
            if (file.name == "items" || file.name.startsWith(DATABASE_NAME)) file.deleteRecursively()
        }
    }

    /** Serves one small file, and holds the response until [release]. */
    private class GatedFixtureServer : AutoCloseable {
        private val requested = CountDownLatch(1)
        private val gate = CountDownLatch(1)
        private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val mediaUrl = "http://127.0.0.1:${server.localPort}/video.mp4"
        private val worker = thread(name = "stop-race-fixture-server") {
            // close() ends the accept() with an exception.
            runCatching {
                while (true) {
                    server.accept().use { socket ->
                        val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        while (!input.readLine().isNullOrEmpty()) {}
                        requested.countDown()
                        gate.await(30, TimeUnit.SECONDS)
                        val output = socket.getOutputStream()
                        output.write(
                            (
                                "HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\n" +
                                    "Content-Length: $PAYLOAD_BYTES\r\nConnection: close\r\n\r\n"
                                ).toByteArray(Charsets.US_ASCII),
                        )
                        output.write(ByteArray(PAYLOAD_BYTES))
                        output.flush()
                    }
                }
            }
        }

        fun awaitRequest(): Boolean = requested.await(15, TimeUnit.SECONDS)

        fun release() = gate.countDown()

        override fun close() {
            release()
            server.close()
            worker.join(5_000)
        }
    }

    private companion object {
        const val DATABASE_NAME = "offline-yt-player.sqlite3"
        const val PAYLOAD_BYTES = 16 * 1024
    }
}
