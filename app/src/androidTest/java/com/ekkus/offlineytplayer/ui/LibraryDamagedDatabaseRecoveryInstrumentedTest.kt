package com.ekkus.offlineytplayer.ui

import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import android.os.SystemClock
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.MainActivity
import com.ekkus.offlineytplayer.MainActivityDependencyOverrides
import com.ekkus.offlineytplayer.coregateway.CoreSourceAnalysis
import com.ekkus.offlineytplayer.coregateway.CoreSourceQualityChoice
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiCoreGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiDownloadControlGateway
import com.ekkus.offlineytplayer.grantNotificationPermission
import com.ekkus.offlineytplayer.coregateway.StartupReconciliationGate
import java.io.File
import java.io.RandomAccessFile
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Damaged database files, opened by the real core inside [MainActivity], reach the Recovery
 * screen and leave Add reachable. The files are made in the cache directory and only the core
 * gateway is pointed at them; nothing damages or resets the app's own library.
 */
@RunWith(AndroidJUnit4::class)
class LibraryDamagedDatabaseRecoveryInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val directory = File(
        InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
        "damaged-library-test",
    )

    @Before
    fun setUp() {
        directory.deleteRecursively()
        directory.mkdirs()
        StartupReconciliationGate.resetForTesting()
    }

    @After
    fun tearDown() {
        MainActivityDependencyOverrides.clearForInstrumentation()
        directory.deleteRecursively()
    }

    @Test
    fun aFileThatIsNotADatabaseShowsRecovery() {
        val database = File(directory, "unreadable.sqlite3")
        database.writeText("This is not a database. It is a test file.\n".repeat(100))

        assertDamagedLibrary(database)
    }

    @Test
    fun aMalformedFirstPageShowsRecovery() {
        val database = databaseAtVersion(0, "malformed.sqlite3")
        // A sound file header over a first page that is not one.
        overwrite(database, from = 100, to = database.length())

        assertDamagedLibrary(database)
    }

    @Test
    fun damagedPagesInsideARealLibraryShowRecovery() {
        val database = File(directory, "pages.sqlite3")
        GeneratedUniffiCoreGateway.open(database.absolutePath).close()
        overwrite(database, from = PageBytes, to = 3 * PageBytes)

        assertDamagedLibrary(database)
    }

    @Test
    fun anUnsupportedFileFormatShowsRecovery() {
        val database = File(directory, "format.sqlite3")
        GeneratedUniffiCoreGateway.open(database.absolutePath).close()
        // The last byte of the header's schema format number.
        overwrite(database, from = 47, to = 48)

        assertDamagedLibrary(database)
    }

    @Test
    fun aLibraryFromANewerAppAsksForAnUpgradeAndOffersNoReset() {
        launch(databaseAtVersion(999, "newer.sqlite3")) {
            awaitText("Library was created by a newer app version")
            compose.onNodeWithText("Upgrade app").assertIsDisplayed()
            compose.onNodeWithText("Export diagnostics").assertIsDisplayed()
            compose.onNodeWithText("Support").assertIsDisplayed()
            compose.onNodeWithText("Reset local data").assertDoesNotExist()
            compose.onNodeWithText("Retry", substring = true).assertDoesNotExist()
            assertOtherTabsPointToRecovery()
        }
    }

    /** Another process holds the write lock, so the real core really finds the database busy. */
    @Test
    fun aBusyDatabaseOffersRetryAndOpensOnceItIsReleased() {
        val database = File(directory, "busy.sqlite3")
        GeneratedUniffiCoreGateway.open(database.absolutePath).close()
        DatabaseLock(database).use { lock ->
            launch(database) {
                awaitText("The library is busy")
                compose.onNodeWithText("Export diagnostics").assertIsDisplayed()
                compose.onNodeWithText("Support").assertIsDisplayed()
                compose.onNodeWithText("Reset local data").assertDoesNotExist()
                assertOtherTabsPointToRecovery()
                openTab("Open offline library")

                // Still held: Retry ends on the same screen, however often.
                repeat(2) {
                    compose.onNodeWithText("Retry").performClick()
                    awaitNoText("Retry")
                    awaitText("Retry")
                }

                lock.close()
                compose.onNodeWithText("Retry").performClick()
                awaitText("Nothing saved yet")
                compose.onNodeWithText("The library is busy").assertDoesNotExist()
            }
        }
    }

    /**
     * An exclusive lock held by the device's sqlite3 in a process of its own. A lock taken in this
     * process would not do: the file locks of the app's two SQLite copies never conflict.
     */
    private inner class DatabaseLock(database: File) : AutoCloseable {
        private val hold = File(directory, "hold").apply { writeText("") }
        private val held = File(directory, "held")
        private val released = File(directory, "released")

        init {
            val script = File(directory, "lock.sh")
            script.writeText(
                "( echo 'BEGIN EXCLUSIVE;'; echo '.shell touch ${held.absolutePath}'; " +
                    "n=0; while [ -e ${hold.absolutePath} ] && [ \$n -lt 600 ]; do sleep 0.2; n=\$((n+1)); done; " +
                    "echo 'COMMIT;' ) | sqlite3 ${database.absolutePath}\ntouch ${released.absolutePath}\n",
            )
            val packageName = InstrumentationRegistry.getInstrumentation().targetContext.packageName
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("run-as $packageName sh ${script.absolutePath}")
                .close()
            await(held)
        }

        override fun close() {
            hold.delete()
            await(released)
        }

        private fun await(file: File) {
            val deadline = SystemClock.elapsedRealtime() + 15_000
            while (!file.exists() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
            assertTrue("${file.name} did not appear", file.exists())
        }
    }

    private fun assertDamagedLibrary(database: File) = launch(database) {
        awaitText("The library could not be opened")
        compose.onNodeWithText("Export diagnostics").assertIsDisplayed()
        compose.onNodeWithText("Support").assertIsDisplayed()
        compose.onNodeWithText("Reset local data").assertIsDisplayed()
        compose.onNodeWithText("Retry", substring = true).assertDoesNotExist()
        assertOtherTabsPointToRecovery()
    }

    private fun assertOtherTabsPointToRecovery() {
        openTab("Open downloads")
        awaitText(SeeLibraryTab)
        compose.onNodeWithText("Downloads repository failed", substring = true).assertDoesNotExist()
        openTab("Add a video")
        compose.onNode(hasSetTextAction()).performTextInput("https://youtu.be/dQw4w9WgXcQ")
        compose.onNodeWithText("Analyze").performClick()
        awaitText("Download")
        compose.onNodeWithText("Download").performClick()
        awaitText(SeeLibraryTab)
        compose.onNodeWithText("Download scheduler is unavailable.").assertDoesNotExist()
    }

    private fun openTab(name: String) =
        compose.onNodeWithContentDescription(name, useUnmergedTree = true).performClick()

    private fun launch(database: File, assertions: () -> Unit) {
        grantNotificationPermission()
        MainActivityDependencyOverrides.installCoreForInstrumentation {
            GeneratedUniffiCoreGateway.open(database.absolutePath)
        }
        // Analysis needs no network here; the download controls are the real ones on this file.
        MainActivityDependencyOverrides.installForInstrumentation(
            sourceFactory = { FakeSourceAnalysisGateway(analysis = Analysis) },
            controlsFactory = { GeneratedUniffiDownloadControlGateway.open(database.absolutePath) },
        )
        ActivityScenario.launch(MainActivity::class.java).use { assertions() }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun awaitNoText(text: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }
    }

    private fun databaseAtVersion(version: Int, name: String): File {
        val file = File(directory, name)
        SQLiteDatabase.openOrCreateDatabase(file, null).use {
            it.execSQL("CREATE TABLE schema_meta (id INTEGER PRIMARY KEY, version INTEGER NOT NULL)")
            it.execSQL("INSERT INTO schema_meta VALUES (1, $version)")
        }
        return file
    }

    private fun overwrite(database: File, from: Long, to: Long) {
        RandomAccessFile(database, "rw").use {
            it.seek(from)
            it.write(ByteArray((to - from).toInt()) { 0x5A })
        }
    }

    private companion object {
        const val PageBytes = 4096L
        const val SeeLibraryTab = "The library could not be opened. See the Library tab."
        val Analysis = CoreSourceAnalysis(
            sourceUrl = "https://youtu.be/dQw4w9WgXcQ",
            title = "Recovery fixture",
            durationMs = 42_000,
            thumbnailUrl = null,
            qualityLabel = "720p",
            estimatedBytes = 20_000_000,
            qualityOptions = listOf(CoreSourceQualityChoice("720p", 20_000_000, "q720", recommended = true)),
        )
    }
}
