package com.ekkus.offlineytplayer.ui

import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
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
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiCoreGateway
import com.ekkus.offlineytplayer.grantNotificationPermission
import com.ekkus.offlineytplayer.coregateway.StartupReconciliationGate
import java.io.File
import java.io.RandomAccessFile
import org.junit.After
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
            assertAddReachable()
        }
    }

    private fun assertDamagedLibrary(database: File) = launch(database) {
        awaitText("The library could not be opened")
        compose.onNodeWithText("Export diagnostics").assertIsDisplayed()
        compose.onNodeWithText("Support").assertIsDisplayed()
        compose.onNodeWithText("Reset local data").assertIsDisplayed()
        assertAddReachable()
    }

    private fun assertAddReachable() {
        compose.onNodeWithContentDescription("Add a video", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Analyze").assertIsDisplayed()
    }

    private fun launch(database: File, assertions: () -> Unit) {
        grantNotificationPermission()
        MainActivityDependencyOverrides.installCoreForInstrumentation {
            GeneratedUniffiCoreGateway.open(database.absolutePath)
        }
        ActivityScenario.launch(MainActivity::class.java).use { assertions() }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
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
    }
}
