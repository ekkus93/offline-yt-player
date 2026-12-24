package com.ekkus.offlineytplayer.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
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

    @Test
    fun theLightOutlinesStandOutFromTheGround() {
        val ground = Color(0xFFF6F7FA)
        for (tone in tones(LightGlassColors)) {
            assertTrue("$tone", ThemeContrastPolicy.ratio(tone.border.compositeOver(ground), ground) >= 1.5)
        }
    }
}
