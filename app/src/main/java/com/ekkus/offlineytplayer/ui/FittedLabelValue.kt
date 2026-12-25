package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private val ValueGap = 12.dp

/**
 * A row's label and a value that has a short form, measured at the current text size. Beside the
 * label the value is [full] when that fits on one line, else [short]. The value goes under the
 * label when [stacked], or when not even [short] fits beside it; there [stacked] rows show [full]
 * if it fits the width. Nothing is ever cut: [short] wraps if it is wider than the row.
 */
@Composable
internal fun RowScope.FittedLabelValue(
    label: String,
    labelStyle: TextStyle,
    full: String,
    short: String,
    valueStyle: TextStyle,
    valueColor: Color,
    stacked: Boolean,
) {
    val measurer = rememberTextMeasurer()
    val base = LocalTextStyle.current
    val gap = with(LocalDensity.current) { ValueGap.roundToPx() }
    BoxWithConstraints(Modifier.weight(1f)) {
        fun widthOf(text: String, style: TextStyle) =
            measurer.measure(text, base.merge(style), softWrap = false, maxLines = 1).size.width
        val width = constraints.maxWidth
        val beside = width - widthOf(label, labelStyle) - gap
        val fullBeside = widthOf(full, valueStyle) <= beside
        if (!stacked && (fullBeside || widthOf(short, valueStyle) <= beside)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = labelStyle)
                Text(
                    if (fullBeside) full else short,
                    modifier = Modifier.weight(1f).padding(start = ValueGap),
                    style = valueStyle,
                    color = valueColor,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                )
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                Text(label, style = labelStyle)
                val whole = stacked && widthOf(full, valueStyle) <= width
                Text(if (whole) full else short, Modifier.fillMaxWidth(), style = valueStyle, color = valueColor)
            }
        }
    }
}
