package com.ekkus.offlineytplayer.ui

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import com.ekkus.offlineytplayer.settings.AppearanceSetting
import kotlin.math.abs
import kotlin.math.max
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The player replaces the app's Scaffold, so it must paint the theme background and content
 * colour itself. Emulator 2026-12-15: without that the window background showed through, the
 * title was black on dark grey, and the light theme kept white status-bar icons.
 */
@RunWith(AndroidJUnit4::class)
class PlayerSurfaceAndSystemBarsInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun theStatusBarIconsFollowTheAppTheme() {
        var preference by mutableStateOf(AppearanceSetting.Light)
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            OfflineYTPlayerTheme(preference) { Box {} }
        }
        compose.waitForIdle()
        assertEquals(true, lightStatusBarIcons(view))

        preference = AppearanceSetting.Dark
        compose.waitForIdle()
        assertEquals(false, lightStatusBarIcons(view))
    }

    @Test
    fun theLightPlayerPaintsTheThemeBackgroundAndAReadableTitle() = assertPlayerSurface(AppearanceSetting.Light)

    @Test
    fun theDarkPlayerPaintsTheThemeBackgroundAndAReadableTitle() = assertPlayerSurface(AppearanceSetting.Dark)

    // No Surface around the screen here, unlike the golden host: the production AppShell
    // shows the player without one.
    private fun assertPlayerSurface(theme: AppearanceSetting) {
        var background = Color.Unspecified
        compose.setContent {
            OfflineYTPlayerTheme(theme) {
                background = MaterialTheme.colorScheme.background
                PortraitPlayerScreen(
                    asset = LocalPlaybackAsset(videoPath = "/data/local/tmp/missing-video.mp4", title = "Harbor Sunrise"),
                    settings = AppSettingsSnapshot(appearance = theme),
                    onUpdateSettings = {},
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Harbor Sunrise").assertExists()
        compose.waitForIdle()

        // The left edge at mid-height is outside every padded row of the portrait layout.
        val root = compose.onRoot().captureToImage().toPixelMap()
        val edge = root[1, root.height / 2]
        assertTrue("player background $edge is not the theme background $background", close(edge, background))

        val title = compose.onNodeWithText("Harbor Sunrise").captureToImage()
        assertTrue("title text has too little contrast against $background", maxContrast(title, background) >= ThemeContrastPolicy.NormalTextMinimum)
    }

    private fun lightStatusBarIcons(view: View): Boolean {
        var light = false
        compose.runOnUiThread {
            val window = requireNotNull(view.context.findActivity()).window
            light = WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars
        }
        return light
    }

    private fun close(a: Color, b: Color): Boolean =
        abs(a.red - b.red) < 0.02f && abs(a.green - b.green) < 0.02f && abs(a.blue - b.blue) < 0.02f

    private fun maxContrast(image: ImageBitmap, background: Color): Double {
        val pixels = image.toPixelMap()
        var best = 1.0
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            best = max(best, ThemeContrastPolicy.ratio(pixels[x, y], background))
        }
        return best
    }
}
