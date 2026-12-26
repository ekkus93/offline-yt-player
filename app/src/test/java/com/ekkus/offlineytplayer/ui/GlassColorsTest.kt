package com.ekkus.offlineytplayer.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Glass is see-through, so contrast is checked against each fill composited over the screen ground. */
class GlassColorsTest {
    private val themes = listOf(DarkGlassColors to Color(0xFF0D111A), LightGlassColors to Color(0xFFF6F7FA))

    private fun tones(colors: GlassColors) = listOf(colors.primary, colors.tonal, colors.destructive)

    @Test
    fun contentIsReadableOnEveryButtonRestingAndPressed() {
        for ((colors, ground) in themes) {
            for (tone in tones(colors)) {
                for (fill in listOf(tone.fillTop, tone.fillBottom)) {
                    val face = fill.compositeOver(ground)
                    for (shown in listOf(face, tone.pressed.compositeOver(face))) {
                        assertTrue("$tone", ThemeContrastPolicy.ratio(tone.content, shown) >= ThemeContrastPolicy.NormalTextMinimum)
                    }
                }
            }
        }
    }

    /** Every ground the blue button is laid on: the page, a panel and a subpage's foot. */
    private fun primaryGrounds() = listOf(
        DarkGlassColors to mapOf(
            "page" to DarkColors.background,
            "surface" to DarkColors.surfaceContainer,
            // A settings panel or a selected row: a faint wash of the text color over the page.
            "panel" to DarkColors.onSurface.copy(alpha = 0.05f).compositeOver(DarkColors.background),
            "footer" to DarkColors.surfaceContainerLow,
            "Add footer" to DarkColors.surfaceContainerLowest,
        ),
        LightGlassColors to mapOf(
            "page" to LightColors.background,
            "surface" to LightColors.surfaceContainer,
            "panel" to Color.White.copy(alpha = 0.85f).compositeOver(LightColors.background),
            "row" to LightColors.surfaceContainerLowest,
            "footer" to LightColors.surfaceContainerLow,
        ),
    )

    @Test
    fun theBlueButtonIsReadableOnEveryGroundItSitsOn() {
        val short = mutableListOf<String>()
        for ((colors, grounds) in primaryGrounds()) {
            val tone = colors.primary
            for ((name, ground) in grounds) {
                for ((end, fill) in listOf("top" to tone.fillTop, "bottom" to tone.fillBottom)) {
                    val face = fill.compositeOver(ground)
                    for ((state, shown) in listOf("at rest" to face, "pressed" to tone.pressed.compositeOver(face))) {
                        val ratio = ThemeContrastPolicy.ratio(tone.content, shown)
                        val theme = if (colors === DarkGlassColors) "dark" else "light"
                        if (ratio < ThemeContrastPolicy.NormalTextMinimum) {
                            short += "$theme $name $end $state %.3f".format(ratio)
                        }
                    }
                }
            }
        }
        assertEquals(emptyList<String>(), short)
    }

    @Test
    fun theLightOutlinesStandOutFromTheGround() {
        val ground = Color(0xFFF6F7FA)
        for (tone in tones(LightGlassColors)) {
            assertTrue("$tone", ThemeContrastPolicy.ratio(tone.border.compositeOver(ground), ground) >= 1.5)
        }
    }
}
