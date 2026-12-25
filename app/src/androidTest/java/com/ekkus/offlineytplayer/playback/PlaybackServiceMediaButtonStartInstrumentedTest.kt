package com.ekkus.offlineytplayer.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A foreground-service start of the stopped playback service with nothing to play. The platform
 * kills the app process, and this instrumentation with it, unless startForeground() follows.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackServiceMediaButtonStartInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun pauseButtonForegroundStartOfAStoppedServiceDoesNotCrashTheApp() {
        val intent = Intent(Intent.ACTION_MEDIA_BUTTON)
            .setClass(context, PlaybackSessionService::class.java)
            .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
        PendingIntent.getForegroundService(context, 0, intent, PendingIntent.FLAG_IMMUTABLE).send()
        try {
            // The platform's startForeground deadline is 30 s, plus a margin before it acts.
            SystemClock.sleep(45_000L)
        } finally {
            instrumentation.runOnMainSync {
                context.stopService(Intent(context, PlaybackSessionService::class.java))
            }
        }
    }
}
