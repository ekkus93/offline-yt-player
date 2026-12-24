package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The bottom navigation: the screen's own ground under a hairline rule. At the largest text sizes
 * only the current destination shows its name; the others keep theirs for TalkBack.
 */
@Composable
internal fun ProgramNavigationBar(
    destination: AppDestination,
    onDestinationSelected: (AppDestination) -> Unit,
    downloadsAttention: Int,
) {
    val largest = isLargestText()
    Column(
        Modifier
            .fillMaxWidth()
            // Painted before the inset, so the system navigation area sits on the same ground.
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.fillMaxWidth().selectableGroup().padding(horizontal = if (largest) 8.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppDestination.entries.forEach { item ->
                val attention = if (item == AppDestination.Downloads) downloadsAttention else 0
                val select = { onDestinationSelected(item) }
                when {
                    !largest -> LabeledDestination(item, destination == item, attention, select)
                    destination == item -> CurrentDestinationPill(item, attention, select)
                    else -> IconDestination(item, attention, select)
                }
            }
        }
    }
}

@Composable
private fun RowScope.LabeledDestination(item: AppDestination, selected: Boolean, attention: Int, onClick: () -> Unit) {
    Column(
        Modifier
            .weight(1f)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = 72.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        DestinationIcon(item, selected, attention)
        Spacer(Modifier.height(5.dp))
        Text(
            item.label,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, lineHeight = 16.sp),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CurrentDestinationPill(item: AppDestination, attention: Int, onClick: () -> Unit) {
    Row(
        Modifier
            .padding(vertical = 8.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .selectable(selected = true, role = Role.Tab, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DestinationIcon(item, selected = true, attention = attention)
        Spacer(Modifier.width(8.dp))
        Text(
            item.label,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, lineHeight = 16.sp),
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
    }
}

@Composable
private fun RowScope.IconDestination(item: AppDestination, attention: Int, onClick: () -> Unit) {
    Box(
        Modifier
            .weight(1f)
            .selectable(selected = false, role = Role.Tab, onClick = onClick)
            .heightIn(min = 64.dp),
        contentAlignment = Alignment.Center,
    ) {
        DestinationIcon(item, selected = false, attention = attention)
    }
}

/** Navigation icon; the Downloads destination carries an error badge counting downloads that need attention. */
@Composable
private fun DestinationIcon(item: AppDestination, selected: Boolean, attention: Int) {
    val tint: Color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val icon = @Composable {
        Icon(
            painterResource(if (selected) item.selectedIcon else item.icon),
            contentDescription = item.accessibilityLabel,
            modifier = Modifier.size(22.dp),
            tint = tint,
        )
    }
    if (attention <= 0) {
        icon()
        return
    }
    val description = if (attention == 1) "1 download needs attention" else "$attention downloads need attention"
    BadgedBox(
        badge = {
            Badge(Modifier.clearAndSetSemantics { contentDescription = description }) {
                Text(if (attention > 9) "9+" else "$attention")
            }
        },
    ) { icon() }
}
