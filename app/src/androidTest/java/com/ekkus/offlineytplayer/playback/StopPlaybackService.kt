package com.ekkus.offlineytplayer.playback

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue

/**
 * Stops the process-wide playback service between tests and waits for its teardown.
 *
 * A bare `stopService` from the test thread can crash the app. While the player has media, Media3
 * calls `startForegroundService` then `startForeground` on the main thread; a stop that lands
 * first leaves a new service waiting for a `startForeground` that the old instance cannot give,
 * and stopping that one is fatal (ForegroundServiceDidNotStartInTimeException). So the player is
 * emptied first, which ends Media3's foreground starts, and the stop runs on the main thread.
 */
internal fun stopPlaybackServiceIfRunning() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    if (playbackService(context) == null) return
    val controller = MediaController.Builder(
        context,
        SessionToken(context, ComponentName(context, PlaybackSessionService::class.java)),
    ).buildAsync().get(10, TimeUnit.SECONDS)
    try {
        instrumentation.runOnMainSync {
            controller.stop()
            controller.clearMediaItems()
        }
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        while (playbackService(context)?.foreground == true) {
            assertTrue("PlaybackSessionService did not leave the foreground", SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(50)
        }
    } finally {
        instrumentation.runOnMainSync { controller.release() }
    }
    instrumentation.waitForIdleSync()
    val released = CountDownLatch(1)
    PlaybackSessionService.teardownObserver = PlaybackSessionTeardownObserver { step ->
        if (step == PlaybackSessionTeardownStep.SESSION_RELEASED) released.countDown()
    }
    try {
        instrumentation.runOnMainSync {
            context.stopService(Intent(context, PlaybackSessionService::class.java))
        }
        assertTrue("PlaybackSessionService did not stop", released.await(15, TimeUnit.SECONDS))
    } finally {
        PlaybackSessionService.teardownObserver = null
    }
}

@Suppress("DEPRECATION") // getRunningServices still reports the caller's own services.
private fun playbackService(context: Context): ActivityManager.RunningServiceInfo? =
    context.getSystemService(ActivityManager::class.java)
        .getRunningServices(Int.MAX_VALUE)
        .firstOrNull { it.service.className == PlaybackSessionService::class.java.name }
