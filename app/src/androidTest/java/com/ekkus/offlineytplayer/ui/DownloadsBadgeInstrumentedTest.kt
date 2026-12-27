package com.ekkus.offlineytplayer.ui

import android.content.ContentValues
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.then
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ekkus.offlineytplayer.settings.AppearanceSetting
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.hypot
import kotlin.math.roundToInt
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Downloads badge must leave its icon readable, stay whole inside the bar, keep clear of the
 * tab names and the other tabs, and be spoken with its tab, for 1, 9 and more than 9 failed
 * downloads, at three text sizes, in both themes, on a 320 by 640 dp screen and on the device's
 * own. Measured from node bounds, so no pixel hash is involved. Each measurement is logged under
 * the tag NEXT17.
 *
 * With `-e downloadsBadgeCapture true` it also leaves pictures for a person to review in
 * Downloads/offline-yt-player-badge, and measures how much of the icon's drawn shape the badge
 * hides. Off by default.
 */
@RunWith(AndroidJUnit4::class)
class DownloadsBadgeInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    private data class Case(
        val forced: Boolean,
        val count: Int,
        val fontScale: Float,
        val dark: Boolean,
        val destination: AppDestination,
    ) {
        val size get() = if (forced) "320x640" else "native"
        val fileName get() = "$count-$fontScale-${if (dark) "dark" else "light"}"
        override fun toString() = "$size $fileName selected=${destination.name}"
    }

    private var case by mutableStateOf(Case(true, 1, 1f, false, AppDestination.Library))
    private var badgeShown by mutableStateOf(true)
    private var density = 1f
    private lateinit var host: View

    private val capture = InstrumentationRegistry.getArguments().getString("downloadsBadgeCapture") == "true"

    @Test
    fun badgeLeavesTheIconReadableAndTheCountSpoken() {
        compose.setContent {
            host = LocalView.current
            val override = DeviceConfigurationOverride.FontScale(case.fontScale).let {
                if (case.forced) DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp)) then it else it
            }
            DeviceConfigurationOverride(override) {
                density = LocalDensity.current.density
                OfflineYTPlayerTheme(if (case.dark) AppearanceSetting.Dark else AppearanceSetting.Light) {
                    Screen()
                }
            }
        }
        val problems = mutableListOf<String>()
        for (dark in listOf(false, true)) {
            val colors = if (dark) DarkColors else LightColors
            val ratio = ThemeContrastPolicy.ratio(colors.onError, colors.error)
            Log.i(Tag, "contrast dark=$dark badgeText/badge=$ratio")
            if (ratio < ThemeContrastPolicy.NormalTextMinimum) problems.add("badge text contrast is $ratio, dark=$dark")
        }
        for (forced in listOf(true, false)) {
            for (dark in listOf(false, true)) {
                for (fontScale in listOf(1f, 1.3f, 2f)) {
                    // Every current destination: the pill's width changes what is left for the others.
                    for (destination in AppDestination.entries) {
                        for (count in listOf(1, 9, 12)) {
                            case = Case(forced, count, fontScale, dark, destination)
                            badgeShown = true
                            compose.waitForIdle()
                            val measured = check(case, problems)
                            // Settings' pill is the widest, which leaves the other tabs least.
                            val crowded = destination == AppDestination.Settings && fontScale == 2f
                            if (capture && (destination == AppDestination.Downloads || destination == AppDestination.Library || crowded)) {
                                keepPictures(measured, problems)
                            }
                        }
                    }
                }
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Composable
    private fun Screen() {
        val state = DownloadsScreenState.Ready(
            List(case.count) {
                DownloadRowModel(
                    id = "failed-$it",
                    title = "Broken video ${it + 1}",
                    state = DownloadUiState.Failed,
                    percent = 0,
                    size = "0 B of 269 KB",
                    error = "Download server returned HTTP 404 Not Found",
                )
            },
        )
        Box(Modifier.fillMaxSize().testTag(ScreenTag)) {
            FixedRegionScaffold(
                title = case.destination.label,
                destination = case.destination,
                onDestinationSelected = {},
                downloadsAttention = if (badgeShown) state.attentionCount() else 0,
            ) { padding ->
                if (case.destination == AppDestination.Downloads) {
                    Box(Modifier.fillMaxSize().padding(padding)) { DownloadsScreen(state) }
                }
            }
        }
    }

    private data class Measured(val screen: Rect, val bar: Rect, val icon: Rect, val badge: Rect)

    private fun check(case: Case, problems: MutableList<String>): Measured {
        val spoken = if (case.count == 1) "1 download needs attention" else "${case.count} downloads need attention"
        val downloads = AppDestination.Downloads.accessibilityLabel
        val iconNode = compose.onNode(hasContentDescription(downloads), useUnmergedTree = true).fetchSemanticsNode()
        val badgeNode = compose.onNode(hasContentDescription(spoken), useUnmergedTree = true).fetchSemanticsNode()
        val tabNode = generateSequence(iconNode) { it.parent }.first { SemanticsProperties.Selected in it.config }
        val barNode = checkNotNull(tabNode.parent)
        val tabs = barNode.children.filter { SemanticsProperties.Selected in it.config }
        val screen = compose.onNodeWithTag(ScreenTag).fetchSemanticsNode().wholeBounds()
        val bar = barNode.wholeBounds()
        val tab = tabNode.wholeBounds()
        val icon = iconNode.wholeBounds()
        val badge = badgeNode.wholeBounds()
        val inPill = case.fontScale > 1.3f && case.destination == AppDestination.Downloads
        fun dp(pixels: Float) = "%.1f".format(pixels / density)
        fun problem(text: String) {
            val found = "$case: $text (icon=$icon badge=$badge tab=$tab bar=$bar)"
            // The assertion message is cut short when there are many, so each is logged too.
            Log.w(Tag, "PROBLEM $found")
            problems.add(found)
        }

        val across = (minOf(icon.right, badge.right) - maxOf(icon.left, badge.left)).coerceAtLeast(0f)
        val down = (minOf(icon.bottom, badge.bottom) - maxOf(icon.top, badge.top)).coerceAtLeast(0f)
        val share = across * down / (icon.width * icon.height)
        if (share > 0.2f) problem("the badge covers ${(share * 100).toInt()}% of the icon")
        // What ProgramNavigation intends: 6 dp by 8 dp of the corner; in the pill 5 dp down, and
        // as far along the top as it must to stay 4 dp past the icon. A tab that is only an icon
        // may also push it along the top, to keep 1 dp inside the tab.
        val mayAcross = when {
            inPill -> maxOf(6 * density, badge.width - 4 * density)
            case.fontScale > 1.3f -> maxOf(6 * density, icon.right - (tab.right - density - badge.width))
            else -> 6 * density
        }
        val mayDown = (if (inPill) 5 else 8) * density
        if (across > mayAcross + 1.5f || down > mayDown + 1.5f) problem("the badge reaches ${dp(across)} by ${dp(down)} dp into the icon")

        if (!tab.holds(icon)) problem("the icon leaves its tab")
        if (iconNode.boundsInRoot != icon) problem("the icon is clipped to ${iconNode.boundsInRoot}")
        if (!bar.holds(badge)) problem("the badge leaves the bar")
        if (!screen.holds(badge)) problem("the badge leaves the screen $screen")
        if (badgeNode.boundsInRoot != badge) problem("the badge is clipped to ${badgeNode.boundsInRoot}")
        // The pill is clipped to 12 dp round corners, which node bounds do not show.
        if (inPill && !roundedHolds(tab, 12 * density, badge)) problem("the pill's round corner cuts the badge")

        if (tabs.size != AppDestination.entries.size) problem("the bar has ${tabs.size} tabs")
        var smallest = Size(Float.MAX_VALUE, Float.MAX_VALUE)
        tabs.forEach {
            smallest = Size(minOf(smallest.width, it.size.width.toFloat()), minOf(smallest.height, it.size.height.toFloat()))
            if (it.size.width < 48 * density - 1 || it.size.height < 48 * density - 1) {
                problem("a tab is only ${dp(it.size.width.toFloat())} by ${dp(it.size.height.toFloat())} dp")
            }
            if (it.id != tabNode.id && gap(it.wholeBounds(), badge) <= 0f) {
                problem("the badge reaches the tab at ${it.wholeBounds()}")
            }
        }

        var nameGap = Float.MAX_VALUE
        val names = mutableListOf<String>()
        tabs.forEach { each ->
            each.descendants().filter { SemanticsProperties.Text in it.config }.forEach { node ->
                val text = node.config[SemanticsProperties.Text].joinToString { it.text }
                if (AppDestination.entries.none { it.label == text }) return@forEach
                names.add(text)
                val bounds = node.wholeBounds()
                if (bounds.overlaps(badge)) problem("the badge covers the name $text at $bounds")
                nameGap = minOf(nameGap, gap(bounds, badge))
                val layouts = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                val layout = layouts.single()
                // Not hasVisualOverflow: the layout rebuilt for semantics reports it for names that
                // are drawn whole. The line itself has to fit the room the name was given.
                if (layout.lineCount != 1 || layout.isLineEllipsized(0) ||
                    layout.getLineRight(0) - layout.getLineLeft(0) > node.size.width + 1f ||
                    layout.getLineBottom(0) > node.size.height + 1f
                ) {
                    problem("the name $text is cut off")
                }
                if (!each.wholeBounds().holds(bounds) || node.boundsInRoot != bounds) problem("the name $text leaves its tab")
            }
        }
        val wanted = if (case.fontScale > 1.3f) listOf(case.destination.label) else AppDestination.entries.map { it.label }
        if (names != wanted) problem("the names shown are $names, not $wanted")

        // What TalkBack is given: one node, the tab itself, with its name and the exact count.
        val merged = compose.onAllNodes(hasContentDescription(spoken)).fetchSemanticsNodes()
        if (merged.size != 1) {
            problem("${merged.size} nodes speak the count")
        } else {
            val node = merged.single()
            if (node.config.getOrNull(SemanticsProperties.Role) != Role.Tab) problem("the count is spoken apart from its tab")
            val said = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            if (said != listOf(downloads, spoken)) problem("the tab speaks $said")
            val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            if (texts.any { it != AppDestination.Downloads.label }) problem("the tab also offers the text $texts")
        }

        val edge = minOf(badge.left - bar.left, badge.top - bar.top, bar.right - badge.right, bar.bottom - badge.bottom)
        Log.i(
            Tag,
            "$case icon=${dp(icon.width)}x${dp(icon.height)} badge=${dp(badge.width)}x${dp(badge.height)} " +
                "over=${dp(across)}x${dp(down)} share=${"%.1f".format(share * 100)}% tab=${dp(tab.width)}x${dp(tab.height)} " +
                "smallestTab=${dp(smallest.width)}x${dp(smallest.height)} barEdge=${dp(edge)} " +
                "nameGap=${if (nameGap == Float.MAX_VALUE) "-" else dp(nameGap)} density=$density",
        )
        return Measured(screen, bar, icon, badge)
    }

    /** The screen and its navigation bar, and the share of the icon's drawn pixels the badge hides. */
    private fun keepPictures(measured: Measured, problems: MutableList<String>) {
        val shown = photograph()
        val folder = if (case.destination == AppDestination.Downloads) {
            case.size
        } else {
            "${case.size}-${case.destination.label.lowercase()}-selected"
        }
        save(folder, case.fileName, shown)
        val top = (measured.bar.top - measured.screen.top).toInt()
        save("$folder-bar", case.fileName, Bitmap.createBitmap(shown, 0, top, shown.width, shown.height - top))

        logWhatAndroidExposes()

        badgeShown = false
        compose.waitForIdle()
        val bare = photograph()
        val icon = measured.icon.translate(-measured.screen.topLeft)
        val badge = measured.badge.translate(-measured.screen.topLeft)
        // Only the badge was taken away, so any other difference in the bar means that one of the
        // two pictures is of an earlier frame.
        val around = badge.inflate(3f)
        var elsewhere = 0
        for (y in (measured.bar.top - measured.screen.top).toInt() until (measured.bar.bottom - measured.screen.top).toInt()) {
            for (x in 0 until shown.width) {
                if (!around.contains(Offset(x + 0.5f, y + 0.5f)) && apart(shown.getPixel(x, y), bare.getPixel(x, y)) > 8) elsewhere++
            }
        }
        if (elsewhere > 0) problems.add("$case: a stale picture, $elsewhere pixels differ away from the badge")
        if (elsewhere > 0) Log.w(Tag, "PROBLEM $case: stale picture, $elsewhere pixels")
        // A corner of the icon's box holds no part of either drawing, so it is the ground.
        val ground = bare.getPixel(icon.left.toInt(), icon.top.toInt())
        var drawn = 0
        var hidden = 0
        for (y in icon.top.toInt() until icon.bottom.toInt()) {
            for (x in icon.left.toInt() until icon.right.toInt()) {
                if (apart(bare.getPixel(x, y), ground) < 48) continue
                drawn++
                if (capsuleHolds(badge, Offset(x + 0.5f, y + 0.5f))) hidden++
            }
        }
        Log.i(Tag, "$case drawnIconHidden=${"%.1f".format(hidden * 100f / drawn)}% drawnPixels=$drawn")
        badgeShown = true
        compose.waitForIdle()
    }

    /** What an accessibility service reads about the count, from Android's own node tree. */
    private fun logWhatAndroidExposes() {
        val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow ?: return
        fun walk(node: AccessibilityNodeInfo) {
            val said = node.contentDescription?.toString().orEmpty()
            val text = node.text?.toString().orEmpty()
            if ("attention" in said || text == "${case.count}" || text == "9+") {
                Log.i(Tag, "$case a11y description='$said' text='$text' focusable=${node.isFocusable} clickable=${node.isClickable} selected=${node.isSelected}")
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(::walk)
        }
        walk(root)
    }

    /** The screen's box as the device shows it. captureToImage times out here after a few frames. */
    private fun photograph(): Bitmap {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        // The display trails the semantics: wait until a frame drawn from here on is committed,
        // then give the compositor a moment to show it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val committed = CountDownLatch(1)
            instrumentation.runOnMainSync {
                host.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
                host.invalidate()
            }
            check(committed.await(10, TimeUnit.SECONDS)) { "no frame was drawn for $case" }
        }
        Thread.sleep(FrameWaitMillis)
        val display = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val box = compose.onNodeWithTag(ScreenTag).fetchSemanticsNode()
        val at = box.positionInWindow
        return Bitmap.createBitmap(display, at.x.roundToInt(), at.y.roundToInt(), box.size.width, box.size.height)
            .copy(Bitmap.Config.ARGB_8888, false)
    }

    private fun apart(first: Int, second: Int): Int =
        listOf(0, 8, 16).maxOf { kotlin.math.abs((first shr it and 0xff) - (second shr it and 0xff)) }

    private fun save(folder: String, name: String, bitmap: Bitmap) {
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/offline-yt-player-badge/$folder")
            // Published only once written, so a pull never sees half a picture.
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        checkNotNull(resolver.openOutputStream(uri)).use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
    }

    /** A badge is a capsule: its ends are half circles. */
    private fun capsuleHolds(badge: Rect, point: Offset): Boolean {
        val radius = badge.height / 2
        val x = point.x.coerceIn(badge.left + radius, maxOf(badge.left + radius, badge.right - radius))
        return hypot(point.x - x, point.y - badge.center.y) <= radius
    }

    /** Whether the capsule [badge] lies inside [outer] with its corners rounded by [corner]. */
    private fun roundedHolds(outer: Rect, corner: Float, badge: Rect): Boolean {
        if (!outer.holds(badge)) return false
        val radius = badge.height / 2
        return listOf(badge.left + radius, badge.right - radius).all { x ->
            val y = badge.center.y
            val cornerX = x.coerceIn(outer.left + corner, outer.right - corner)
            val cornerY = y.coerceIn(outer.top + corner, outer.bottom - corner)
            cornerX == x || cornerY == y || hypot(x - cornerX, y - cornerY) + radius <= corner + 0.5f
        }
    }

    private fun gap(first: Rect, second: Rect): Float = hypot(
        maxOf(0f, first.left - second.right, second.left - first.right),
        maxOf(0f, first.top - second.bottom, second.top - first.bottom),
    )

    private fun Rect.holds(inner: Rect) =
        inner.left >= left - 0.5f && inner.top >= top - 0.5f && inner.right <= right + 0.5f && inner.bottom <= bottom + 0.5f

    private fun SemanticsNode.descendants(): List<SemanticsNode> = children + children.flatMap { it.descendants() }

    private fun SemanticsNode.wholeBounds() =
        Rect(positionInRoot, Size(size.width.toFloat(), size.height.toFloat()))

    private companion object {
        const val Tag = "NEXT17"
        const val ScreenTag = "badge-screen"
        const val FrameWaitMillis = 400L
    }
}
