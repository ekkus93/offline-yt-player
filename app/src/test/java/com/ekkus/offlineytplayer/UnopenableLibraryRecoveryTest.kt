package com.ekkus.offlineytplayer

import com.ekkus.offlineytplayer.resilience.CorruptionRecoveryPolicy
import com.ekkus.offlineytplayer.resilience.RecoveryCondition
import java.lang.reflect.InvocationTargetException
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A damaged library file must lead to the recovery screen. The gateways open the core by
 * reflection, so the core's failure arrives wrapped in an InvocationTargetException.
 */
class UnopenableLibraryRecoveryTest {
    @Test
    fun theCoreFailureSurvivesTheReflectionWrapper() {
        val wrapped = InvocationTargetException(RuntimeException("database disk image is malformed"))

        assertEquals(
            RecoveryCondition.CorruptDatabase,
            CorruptionRecoveryPolicy.classify("startup", wrapped.safeUiMessage()),
        )
    }

    @Test
    fun aFileThatIsNotADatabaseIsADamagedLibrary() {
        assertEquals(
            RecoveryCondition.CorruptDatabase,
            CorruptionRecoveryPolicy.classify("startup", "details=database error: file is not a database"),
        )
    }
}
