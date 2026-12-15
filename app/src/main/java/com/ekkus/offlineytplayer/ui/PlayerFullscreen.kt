package com.ekkus.offlineytplayer.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * The window side of Player fullscreen (ADR 0006): landscape orientation and hidden system bars
 * while fullscreen, restored afterwards. Tests can pass their own implementation.
 */
internal interface PlayerFullscreenWindow {
    fun enter()
    fun exit()
}

/** Fullscreen through the hosting Activity; does nothing when there is none (previews). */
internal class ActivityPlayerFullscreenWindow(private val context: Context) : PlayerFullscreenWindow {
    private var restoreOrientation: Int? = null
    private var restoreLightStatusBars: Boolean? = null

    override fun enter() {
        val activity = context.findActivity() ?: return
        if (restoreOrientation == null) restoreOrientation = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            // Bars swiped in over the black fullscreen video need light icons in either theme.
            if (restoreLightStatusBars == null) restoreLightStatusBars = isAppearanceLightStatusBars
            isAppearanceLightStatusBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun exit() {
        val activity = context.findActivity() ?: return
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            show(WindowInsetsCompat.Type.systemBars())
            restoreLightStatusBars?.let { isAppearanceLightStatusBars = it }
        }
        restoreLightStatusBars = null
        activity.requestedOrientation = restoreOrientation ?: ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        restoreOrientation = null
    }
}

internal object FullscreenControlsPolicy {
    const val AutoHideDelayMs = 3_000L

    /**
     * Controls hide on their own only while the video plays and nobody is using them. They stay
     * up while paused, while seeking and whenever TalkBack's touch exploration is on.
     */
    fun shouldAutoHide(visible: Boolean, playing: Boolean, seeking: Boolean, touchExploration: Boolean): Boolean =
        visible && playing && !seeking && !touchExploration
}

/** Whether a screen reader is exploring by touch, kept current while composed. */
@Composable
internal fun rememberTouchExplorationEnabled(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var enabled by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return enabled
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
