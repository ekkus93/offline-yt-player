package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.settings.AppearanceSetting
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Downloads badge must leave its icon readable, stay whole inside the bar, keep clear of the
 * tab's name and be spoken with it. Measured from node bounds, so no pixel hash is involved.
 */
@RunWith(AndroidJUnit4::class)
class DownloadsBadgeInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    private data class Case(val count: Int, val fontScale: Float, val destination: AppDestination)

    @Test
    fun badgeLeavesTheIconReadableAndTheCountSpoken() {
        var case by mutableStateOf(Case(1, 1f, AppDestination.Library))
        var density = 1f
        compose.setContent {
            val deviceDensity = LocalDensity.current.density
            density = deviceDensity
            CompositionLocalProvider(LocalDensity provides Density(deviceDensity, case.fontScale)) {
                OfflineYTPlayerTheme(AppearanceSetting.Light) {
                    // The narrowest supported screen.
                    Box(Modifier.requiredWidth(320.dp)) {
                        ProgramNavigationBar(case.destination, {}, downloadsAttention = case.count)
                    }
                }
            }
        }
        val problems = mutableListOf<String>()
        for (fontScale in listOf(1f, 1.3f, 2f)) {
            for (destination in listOf(AppDestination.Library, AppDestination.Downloads)) {
                for (count in listOf(1, 9, 12)) {
                    case = Case(count, fontScale, destination)
                    compose.waitForIdle()
                    check(case, density, problems)
                }
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    private fun check(case: Case, density: Float, problems: MutableList<String>) {
        val spoken = if (case.count == 1) "1 download needs attention" else "${case.count} downloads need attention"
        fun node(description: String) =
            compose.onNode(hasContentDescription(description), useUnmergedTree = true).fetchSemanticsNode()
        val icon = node(AppDestination.Downloads.accessibilityLabel).wholeBounds()
        val badgeNode = node(spoken)
        val badge = badgeNode.wholeBounds()
        fun problem(text: String) = problems.add("$case: $text (icon=$icon badge=$badge)")

        val covered = icon.intersect(badge).let { if (it.width > 0 && it.height > 0) it.width * it.height else 0f }
        val share = covered / (icon.width * icon.height)
        if (share > 0.2f) problem("the badge covers ${(share * 100).toInt()}% of the icon")
        if (badgeNode.boundsInRoot != badge) problem("the badge is clipped to ${badgeNode.boundsInRoot}")

        val tabs = compose.onAllNodes(isSelectable()).fetchSemanticsNodes()
        tabs.forEach {
            if (it.size.width < 48 * density - 1 || it.size.height < 48 * density - 1) {
                problem("a tab is only ${it.size} pixels")
            }
        }
        val tab = tabs.single { spoken in it.descriptions() }
        if (AppDestination.Downloads.accessibilityLabel !in tab.descriptions()) problem("the tab name is not spoken with the count")
        compose.onAllNodes(androidx.compose.ui.test.hasText(AppDestination.Downloads.label), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .forEach {
                if (it.wholeBounds().overlaps(badge)) problem("the badge covers the name at ${it.wholeBounds()}")
            }
    }

    private fun SemanticsNode.descriptions() = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    private fun SemanticsNode.wholeBounds() =
        Rect(positionInRoot, androidx.compose.ui.geometry.Size(size.width.toFloat(), size.height.toFloat()))
}
