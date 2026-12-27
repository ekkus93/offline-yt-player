package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// The step that asks before files are deleted, shared by the Audio languages and Subtitles pages.

/** One track the removal step names, and what it says about it. */
internal data class RemovalReviewRow(val trackId: String, val name: String, val detail: String)

/** Rows of one kind under their own [title]. */
internal data class RemovalReviewSection(val title: String, val rows: List<RemovalReviewRow>)

internal const val RemovalReviewTag = "removal-review"

internal fun removalReviewRowTag(section: String, trackId: String) = "$RemovalReviewTag:$section:$trackId"

/** Shown, with confirming off, once what would be deleted or downloaded differs from what was asked. */
internal const val RemovalListChanged = "This list has changed. Cancel, then review it again."

/**
 * The whole warning, in the space between the page's title and its fixed buttons: the question,
 * then every track with its full name, one item each in reading order. It scrolls when it has to.
 */
@Composable
internal fun RemovalReview(
    question: String,
    sections: List<RemovalReviewSection>,
    changed: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.fillMaxWidth().semantics { paneTitle = "Review removal" }.testTag(RemovalReviewTag)
            // Kept outside the scrolling, so lines that scroll away do not run into the title.
            .padding(top = 12.dp)
            .verticalScroll(rememberScrollState())
            .padding(start = ScreenMargin, end = ScreenMargin, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val text = MaterialTheme.typography.bodyMedium
        if (changed) {
            Text(
                RemovalListChanged,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = text,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (question.isNotEmpty()) {
            Text(
                question,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = text,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        sections.filter { it.rows.isNotEmpty() }.forEach { section ->
            Text(
                section.title,
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            section.rows.forEach { row ->
                Column(
                    Modifier.fillMaxWidth().testTag(removalReviewRowTag(section.title, row.trackId))
                        .semantics(mergeDescendants = true) {},
                ) {
                    Text(row.name, style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp))
                    Text(
                        row.detail,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * For the control that opened the removal step: takes focus back when [wanted], which the page
 * sets as the step is dismissed. A button cannot be focused by touch unless it says it can.
 */
@Composable
internal fun returnFocus(wanted: Boolean, onReturned: () -> Unit): Modifier {
    val requester = remember { FocusRequester() }
    val returned by rememberUpdatedState(onReturned)
    LaunchedEffect(wanted) {
        if (wanted) {
            // The control has to be placed before it can be focused.
            withFrameNanos { }
            requester.requestFocus()
            returned()
        }
    }
    return Modifier.focusRequester(requester).focusProperties { canFocus = true }
}

/** Which control opened the removal step: the page's own action, or a track's Remove button. */
internal const val ApplyControl = "apply"
internal const val RowControl = "row:"
internal const val ReplacedControl = "replaced:"
