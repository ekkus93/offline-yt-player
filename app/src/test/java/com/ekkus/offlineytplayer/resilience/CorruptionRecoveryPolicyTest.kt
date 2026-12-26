package com.ekkus.offlineytplayer.resilience

import com.ekkus.offlineytplayer.core.FfiCoreServiceOpenException
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import java.lang.reflect.InvocationTargetException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CorruptionRecoveryPolicyTest {
    @Test fun startupReconciliationCoversRequiredFailureClasses() {
        assertTrue(CorruptionRecoveryPolicy.startupConditions.contains(RecoveryCondition.MissingAsset))
        assertTrue(CorruptionRecoveryPolicy.startupConditions.contains(RecoveryCondition.CorruptDatabase))
        assertTrue(CorruptionRecoveryPolicy.startupConditions.contains(RecoveryCondition.CorruptMedia))
        assertTrue(CorruptionRecoveryPolicy.startupConditions.contains(RecoveryCondition.UnsupportedSchema))
        assertTrue(CorruptionRecoveryPolicy.startupConditions.contains(RecoveryCondition.IncompleteMigration))
        assertTrue(CorruptionRecoveryPolicy.startupConditions.contains(RecoveryCondition.IncompleteTransfer))
    }

    @Test fun eachFailureClassHasDeterministicRecovery() {
        assertEquals(RecoveryAction.RemoveStaleReference, CorruptionRecoveryPolicy.actionFor(RecoveryCondition.MissingAsset))
        assertEquals(RecoveryAction.QuarantineDatabase, CorruptionRecoveryPolicy.actionFor(RecoveryCondition.CorruptDatabase))
        assertEquals(RecoveryAction.MarkMediaUnavailable, CorruptionRecoveryPolicy.actionFor(RecoveryCondition.CorruptMedia))
        assertEquals(RecoveryAction.UpgradeApplication, CorruptionRecoveryPolicy.actionFor(RecoveryCondition.UnsupportedSchema))
        assertEquals(RecoveryAction.RollBackMigration, CorruptionRecoveryPolicy.actionFor(RecoveryCondition.IncompleteMigration))
        assertEquals(RecoveryAction.ResumeOrDiscardTransfer, CorruptionRecoveryPolicy.actionFor(RecoveryCondition.IncompleteTransfer))
    }

    @Test fun recoveryPolicyDoesNotSilentlyDestroyUserData() {
        RecoveryAction.entries.forEach { assertFalse(CorruptionRecoveryPolicy.isDestructiveWithoutExplicitRecovery(it)) }
    }

    @Test fun realCoreFailureShapesBecomeActionableUiState() {
        assertEquals(RecoveryCondition.UnsupportedSchema, CorruptionRecoveryPolicy.classify("Persistence", "library database is newer than this application"))
        assertEquals(RecoveryCondition.CorruptMedia, CorruptionRecoveryPolicy.classify("IntegrityFailure", "asset hash mismatch"))
        assertEquals(RecoveryCondition.MissingAsset, CorruptionRecoveryPolicy.classify("MissingAsset", "media file is missing"))
        assertEquals(RecoveryCondition.CorruptDatabase, CorruptionRecoveryPolicy.classify("Persistence", "database disk image is malformed"))
        RecoveryCondition.entries.forEach { condition ->
            val state = CorruptionRecoveryPolicy.uiState(condition)
            assertTrue(state.title.isNotBlank())
            assertTrue(state.message.isNotBlank())
            assertTrue(state.actions.isNotEmpty())
        }
    }

    /** The messages the core really gives for a database file it cannot use. */
    @Test fun aFileThatIsNotADatabaseIsADamagedLibrary() {
        assertEquals(
            RecoveryCondition.CorruptDatabase,
            CorruptionRecoveryPolicy.classify("startup", "details=database error: file is not a database"),
        )
        assertEquals(
            RecoveryCondition.CorruptDatabase,
            CorruptionRecoveryPolicy.classify("startup", "details=database error: database disk image is malformed"),
        )
        assertEquals(
            RecoveryCondition.CorruptDatabase,
            CorruptionRecoveryPolicy.classify("startup", "details=database error: unsupported file format"),
        )
        assertEquals(
            RecoveryCondition.UnsupportedSchema,
            CorruptionRecoveryPolicy.classify("startup", "details=library database is newer than this application"),
        )
        // A passing fault is told by the core's flag, never by its text, and must not offer a reset.
        assertNull(CorruptionRecoveryPolicy.classify("startup", "details=database error: database is locked"))
    }

    @Test fun eachStartupConditionOffersExactlyItsActions() {
        fun actions(condition: RecoveryCondition) = CorruptionRecoveryPolicy.uiState(condition).actions
        assertEquals(
            listOf(RecoveryUiAction.ExportDiagnostics, RecoveryUiAction.OpenSupport, RecoveryUiAction.ResetLocalData),
            actions(RecoveryCondition.CorruptDatabase),
        )
        assertEquals(
            listOf(RecoveryUiAction.UpgradeApplication, RecoveryUiAction.ExportDiagnostics, RecoveryUiAction.OpenSupport),
            actions(RecoveryCondition.UnsupportedSchema),
        )
        assertEquals(
            listOf(RecoveryUiAction.Retry, RecoveryUiAction.ExportDiagnostics, RecoveryUiAction.OpenSupport),
            actions(RecoveryCondition.TemporarilyUnavailable),
        )
    }

    @Test fun aBusyDatabaseIsTemporaryByTheCoresFlagAndKind() {
        val busy = CoreGatewayError("PERSISTENCE", "database error: database is locked", retryable = true)
        assertTrue(CorruptionRecoveryPolicy.isTemporary(busy))
        assertFalse(CorruptionRecoveryPolicy.isTemporary(busy.copy(retryable = false)))
        assertFalse(CorruptionRecoveryPolicy.isTemporary(busy.copy(kind = "NETWORK_TIMEOUT")))
        assertFalse(CorruptionRecoveryPolicy.isTemporary(busy.copy(kind = "startup_unavailable")))

        val opening = FfiCoreServiceOpenException.Busy("database error: database is locked")
        assertTrue(CorruptionRecoveryPolicy.isTemporary(opening))
        assertTrue(CorruptionRecoveryPolicy.isTemporary(InvocationTargetException(opening)))
        assertFalse(CorruptionRecoveryPolicy.isTemporary(FfiCoreServiceOpenException.Persistence("file is not a database")))
        assertFalse(CorruptionRecoveryPolicy.isTemporary(null as Throwable?))

        assertEquals(
            RecoveryCondition.TemporarilyUnavailable,
            CorruptionRecoveryPolicy.startupCondition("Startup reconciliation failed: database error: database is locked", temporary = true),
        )
    }

    @Test fun theOtherTabsPointToRecoveryOnlyWhenTheLibraryCannotBeOpened() {
        assertTrue(CorruptionRecoveryPolicy.blocksTheLibrary("details=database error: file is not a database", temporary = false))
        assertTrue(CorruptionRecoveryPolicy.blocksTheLibrary("details=library database is newer than this application", temporary = false))
        assertTrue(CorruptionRecoveryPolicy.blocksTheLibrary("details=database error: database is locked", temporary = true))
        assertFalse(CorruptionRecoveryPolicy.blocksTheLibrary("Download presentation metadata is unavailable.", temporary = false))
        assertFalse(CorruptionRecoveryPolicy.blocksTheLibrary("asset hash mismatch", temporary = false))
    }

    @Test fun destructiveResetIsOnlyOfferedForDamagedDatabaseAndNeverAutomatic() {
        assertTrue(CorruptionRecoveryPolicy.uiState(RecoveryCondition.CorruptDatabase).actions.contains(RecoveryUiAction.ResetLocalData))
        assertFalse(CorruptionRecoveryPolicy.uiState(RecoveryCondition.MissingAsset).actions.contains(RecoveryUiAction.ResetLocalData))
        assertFalse(CorruptionRecoveryPolicy.uiState(RecoveryCondition.CorruptMedia).actions.contains(RecoveryUiAction.ResetLocalData))
        assertFalse(CorruptionRecoveryPolicy.uiState(RecoveryCondition.UnsupportedSchema).actions.contains(RecoveryUiAction.ResetLocalData))
        assertNotNull(CorruptionRecoveryPolicy.uiState("Persistence", "database is corrupt"))
    }
}
