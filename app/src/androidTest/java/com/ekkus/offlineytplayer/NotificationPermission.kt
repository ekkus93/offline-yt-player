package com.ekkus.offlineytplayer

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue

/**
 * MainActivity asks for POST_NOTIFICATIONS on Android 13+, and a fresh install without `-g`
 * then shows the system dialog over the app. Call this before launching the Activity.
 */
internal fun grantNotificationPermission() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return

    val permissionGrant = instrumentation.uiAutomation.executeShellCommand(
        "pm grant ${context.packageName} ${Manifest.permission.POST_NOTIFICATIONS}",
    )
    ParcelFileDescriptor.AutoCloseInputStream(permissionGrant).use { it.readBytes() }
    assertTrue(
        "POST_NOTIFICATIONS was not granted, so its dialog would cover the launched Activity",
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
    )
}
