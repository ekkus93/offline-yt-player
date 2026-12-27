package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.core.FfiErrorKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every error kind the core can give a failed download, with the line its row shows and the
 * reason its details add. The owner decided on 2026-12-25 that a failure the app does not
 * recognize shows the generic line, with the redacted reason in the details.
 */
class DownloadFailureTableTest {
    private data class Failure(val message: String, val line: String, val reason: String?)

    private fun generic(message: String) = Failure(message, Generic, message)

    private val table: Map<FfiErrorKind, Failure> = mapOf(
        FfiErrorKind.INVALID_INPUT to generic("this audio language has an unsafe file path and cannot be repaired"),
        FfiErrorKind.UNSUPPORTED_SOURCE to generic("This source is not supported"),
        FfiErrorKind.NETWORK_UNAVAILABLE to
            Failure("Unable to connect to download server", "Stopped: no connection", null),
        FfiErrorKind.NETWORK_TIMEOUT to Failure("Network request timed out", "Stopped: no connection", null),
        FfiErrorKind.HTTP_STATUS to generic("Download server returned HTTP 404 Not Found"),
        FfiErrorKind.SOURCE_CHANGED to generic("The link now leads to different media"),
        FfiErrorKind.NO_COMPATIBLE_FORMAT to generic("Selected audio language is unavailable"),
        FfiErrorKind.SELECTION_UNAVAILABLE to Failure(
            "The source no longer offers the requested format",
            "Stopped: remove this, then add it again to choose",
            "What you chose can't be matched now",
        ),
        FfiErrorKind.INSUFFICIENT_STORAGE to
            Failure("storage error: No space left on device", "Stopped: not enough storage space", null),
        FfiErrorKind.INTEGRITY_FAILURE to generic("Downloaded file did not match its expected size"),
        FfiErrorKind.MISSING_ASSET to generic("This audio language was removed from the video"),
        FfiErrorKind.CORRUPT_ASSET to generic("Saved file could not be read"),
        FfiErrorKind.PERSISTENCE to generic("database error: database is locked"),
        FfiErrorKind.CANCELED to generic("download changed while resolving its source"),
        FfiErrorKind.INTERNAL to generic("storage error: Permission denied (os error 13)"),
    )

    private fun failed(kind: String?, error: String?) = DownloadRowModel(
        "id", "Title", DownloadUiState.Failed, 40, "40 / 100 MB", error, errorKind = kind,
    )

    private fun language(row: DownloadRowModel) =
        row.copy(audioLanguage = DownloadRowAudioLanguage("item", "fr", "fr.4", "French"))

    private fun reasonOf(row: DownloadRowModel): String? =
        DownloadScreenPolicy.detail(row).substringAfter(" · Reason: ", "").ifEmpty { null }

    @Test
    fun everyKindIsInTheTable() {
        assertEquals(FfiErrorKind.entries.toSet(), table.keys)
    }

    @Test
    fun everyKindGivesItsLineAndItsDetails() {
        table.forEach { (kind, failure) ->
            val row = failed(kind.toString(), failure.message)
            assertEquals(kind.name, failure.line, DownloadPresentationPolicy.statusLine(row))
            assertEquals(kind.name, failure.reason, reasonOf(row))
        }
    }

    /** The two refusals of worker/language.rs that leave a file as it is. */
    @Test
    fun aRepairConflictReadsAsGenericWithTheCoresSentenceInTheDetails() {
        listOf(
            "This audio file changed after its repair was requested. It was left " +
                "as it is; retry to repair what is there now.",
            "Another file is already where this audio language would be saved. It was left as it is.",
        ).forEach { message ->
            val row = language(failed(FfiErrorKind.PERSISTENCE.toString(), message))
            assertEquals("French audio stopped: something went wrong", DownloadPresentationPolicy.statusLine(row))
            assertEquals(message, reasonOf(row))
        }
    }

    @Test
    fun aFailureWithNoKindOrWordsIsGenericWithNoReason() {
        val row = failed(null, null)
        assertEquals(Generic, DownloadPresentationPolicy.statusLine(row))
        assertNull(reasonOf(row))
    }

    @Test
    fun anUnclassifiedReasonKeepsNoAddressPathOrSignature() {
        listOf(
            "Server rejected https://cdn.example/videoplayback?expire=1&sig=SECRET1",
            "Server rejected https://cdn.example/videoplayback/expire/1/sig/SECRET1/file.mp4",
            "Server rejected (https://user:SECRET1@cdn.example/v/SECRET1#SECRET1)",
            "Server rejected //cdn.example/v/SECRET1?token=SECRET1",
            "Server rejected https%3A%2F%2Fcdn.example%2Fv%3Fsig%3DSECRET1",
            "Cannot open /data/user/0/com.ekkus.offlineytplayer/files/SECRET1/video.mp4: denied",
            "Cannot open file:///data/user/0/SECRET1/video.mp4",
            "Rejected request with signature=SECRET1&lsig=SECRET1 and access_token=SECRET1",
        ).forEach { message ->
            val row = failed(FfiErrorKind.HTTP_STATUS.toString(), message)
            val detail = DownloadScreenPolicy.detail(row)
            assertFalse(detail, detail.contains("SECRET1"))
            assertFalse(detail, detail.contains("/data/"))
            assertFalse(detail, detail.contains("videoplayback"))
            assertEquals(Generic, DownloadPresentationPolicy.statusLine(row))
        }
        assertEquals(
            "Server rejected https://cdn.example/[REDACTED]",
            reasonOf(failed(null, "Server rejected https://cdn.example/v/abc")),
        )
        // Ordinary words with a slash are not paths.
        assertEquals("audio/video mismatch at 3/4", reasonOf(failed(null, "audio/video mismatch at 3/4")))
    }

    /** The app's own folder has "offline" in its name, which used to read as a lost connection. */
    @Test
    fun theWordsOfAPathOrAddressDoNotClassifyAFailure() {
        listOf(
            "Cannot open /data/user/0/com.ekkus.offlineytplayer/files/video.mp4: denied",
            "Server rejected https://network.example/connection/timeout",
        ).forEach { message ->
            assertEquals(message, Generic, DownloadPresentationPolicy.friendlyError(message))
        }
    }

    @Test
    fun anUnclassifiedReasonIsBounded() {
        val long = reasonOf(failed(null, "x".repeat(10_000)))
        assertEquals("x".repeat(512), long)
        // Too long to scan at all: nothing of it is shown.
        val oversized = reasonOf(failed(null, "SECRET1 ".repeat(20_000)))
        assertEquals("Unknown error", oversized)
        assertTrue(DownloadScreenPolicy.detail(failed(null, "x".repeat(10_000))).length < 700)
    }

    private companion object {
        const val Generic = "Stopped: something went wrong"
    }
}
