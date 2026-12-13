package com.ekkus.offlineytplayer.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidShellPolicyTest {
    @Test
    fun manifestLocksMainActivityToPortraitAndNoLandscapeResourcesExist() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:name=\".MainActivity\""))
        assertTrue(manifest.contains("android:screenOrientation=\"portrait\""))
        // Player fullscreen (ADR 0006) rotates at runtime: MainActivity must handle the rotation
        // itself so the Activity, the playback session and the Player's state survive it.
        val configChanges = Regex("android:configChanges=\"([^\"]*)\"").find(manifest)?.groupValues?.get(1).orEmpty().split('|')
        for (change in listOf("orientation", "screenSize", "screenLayout", "smallestScreenSize")) {
            assertTrue("MainActivity must handle $change itself: $configChanges", change in configChanges)
        }

        val landscapeDirectories = File("src/main/res")
            .walkTopDown()
            .filter { it.isDirectory && it.name.contains("land", ignoreCase = true) }
            .map { it.relativeTo(File("src/main/res")).path }
            .toList()
        assertTrue("Landscape resources are not allowed: $landscapeDirectories", landscapeDirectories.isEmpty())
    }

    @Test
    fun debugTestHostActivitiesAreLockedToPortraitLikeTheProductionUi() {
        // Screen tests run in these hosts, not in MainActivity. Unlocked, they follow the
        // device's rotation, so a phone held sideways (or a landscape app left in front)
        // turned a portrait screen test into a landscape one on real hardware.
        val manifest = File("src/debug/AndroidManifest.xml").readText()
        val activities = Regex("<activity\\b[^>]*>", RegexOption.DOT_MATCHES_ALL).findAll(manifest)
            .associateBy { Regex("android:name=\"([^\"]+)\"").find(it.value)?.groupValues?.get(1) }
        for (host in listOf(".ui.FullscreenTestHostActivity", "androidx.activity.ComponentActivity")) {
            val declaration = activities[host]?.value
            assertTrue("Debug manifest must declare $host", declaration != null)
            assertTrue(
                "$host must be locked to portrait: $declaration",
                declaration!!.contains("android:screenOrientation=\"portrait\""),
            )
        }
    }

    @Test
    fun fullscreenControlsAutoHideOnlyWhilePlayingUntouchedWithoutTouchExploration() {
        assertTrue(FullscreenControlsPolicy.shouldAutoHide(visible = true, playing = true, seeking = false, touchExploration = false))
        assertFalse(FullscreenControlsPolicy.shouldAutoHide(visible = false, playing = true, seeking = false, touchExploration = false))
        assertFalse(FullscreenControlsPolicy.shouldAutoHide(visible = true, playing = false, seeking = false, touchExploration = false))
        assertFalse(FullscreenControlsPolicy.shouldAutoHide(visible = true, playing = true, seeking = true, touchExploration = false))
        assertFalse(FullscreenControlsPolicy.shouldAutoHide(visible = true, playing = true, seeking = false, touchExploration = true))
    }

    @Test
    fun midnightTransitTokensMeetBasicContrastAndTouchTargets() {
        assertTrue(
            ThemeContrastPolicy.ratio(MidnightTransit.TextPrimary, MidnightTransit.Background) >=
                ThemeContrastPolicy.NormalTextMinimum,
        )
        assertTrue(
            ThemeContrastPolicy.ratio(MidnightTransit.TextSecondary, MidnightTransit.Surface) >=
                ThemeContrastPolicy.NormalTextMinimum,
        )
        assertTrue(
            ThemeContrastPolicy.ratio(MidnightTransit.Primary, MidnightTransit.Background) >=
                ThemeContrastPolicy.LargeTextAndUiMinimum,
        )
        assertEquals(48, MidnightTransit.MinimumTouchTarget.value.toInt())
        assertFalse(MidnightTransit.Error == MidnightTransit.Warning)
    }
}
