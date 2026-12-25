package com.ekkus.offlineytplayer.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.R
import com.ekkus.offlineytplayer.coregateway.AppLibraryDetailsGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Runs on an I/O thread. Null when the video's details cannot be read. */
private fun loadFacts(gateway: AppLibraryDetailsGateway?, row: LibraryRowModel): List<DiagnosticFact>? =
    try {
        gateway?.getDetails(row.id)
            ?.takeIf { it.error == null }
            ?.value
            ?.takeIf { it.itemId == row.id }
            ?.let { diagnosticFacts(it, row) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

/** A list row and its distance from the start of the list's content when it was tapped. */
private class HeldRow(val id: String, val index: Int, val offset: Int) {
    /** The list's position once the tap was laid out: its first item and the offset into it. */
    var placed: Pair<Int, Int>? = null
}

/** The Library's videos, each opening in place to show its source and files. */
@Composable
internal fun SettingsDiagnosticsPage(
    libraryState: LibraryScreenState,
    detailsGatewayProvider: () -> AppLibraryDetailsGateway?,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val rows = (libraryState as? LibraryScreenState.Ready)?.rows.orEmpty()
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    // The row just tapped and where it was, until its details have loaded or the list is scrolled.
    var held by remember { mutableStateOf<HeldRow?>(null) }
    fun position() = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
    LaunchedEffect(held) {
        val row = held ?: return@LaunchedEffect
        withFrameNanos {}
        row.placed = position()
    }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) held = null }
    }

    /**
     * Keeps a tapped row where it was. Left alone, the list keeps its place in the first visible
     * item, so closing a tall open video there would carry the list past the rows below it.
     */
    fun hold(row: HeldRow) = listState.requestScrollToItem(row.index, -row.offset)

    Column(Modifier.fillMaxSize()) {
        SettingsPageHeader(
            "Diagnostics",
            onBack,
            subtitle = AboutMetadataProvider.current().diagnostics.takeUnless { isLargeText() },
        )
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (rows.isEmpty()) {
                item {
                    Text(
                        if (libraryState is LibraryScreenState.Ready) "No videos saved yet." else "The library is not available.",
                        Modifier.padding(horizontal = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                val outer = 14.dp
                val inner = 5.dp
                val top = if (index == 0) outer else inner
                val bottom = if (index == rows.lastIndex) outer else inner
                DiagnosticsVideo(
                    row,
                    open = openId == row.id,
                    shape = RoundedCornerShape(top, top, bottom, bottom),
                    detailsGatewayProvider = detailsGatewayProvider,
                    onLoaded = {
                        held?.takeIf { it.id == row.id }?.let {
                            // Accessibility services scroll without a drag, so a list that has
                            // moved since the tap stays where it is.
                            if (it.placed == null || it.placed == position()) hold(it)
                            held = null
                        }
                    },
                ) {
                    val opening = openId != row.id
                    val layout = listState.layoutInfo
                    val tapped = layout.visibleItemsInfo.firstOrNull { it.key == row.id }?.let {
                        // A row cut off by the top edge comes fully into view.
                        HeldRow(row.id, index, it.offset.coerceAtLeast(layout.viewportStartOffset))
                    }
                    openId = if (opening) row.id else null
                    held = tapped?.takeIf { opening }
                    tapped?.let(::hold)
                }
            }
        }
        SettingsActionArea {
            ProgramNoRippleButton(
                "Export diagnostics",
                {
                    exporting = true
                    scope.launch {
                        try {
                            val gateway = detailsGatewayProvider()
                            val report = withContext(Dispatchers.IO) {
                                diagnosticsReport(rows.map { it.title to loadFacts(gateway, it) })
                            }
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "Offline YT Player diagnostics")
                                putExtra(Intent.EXTRA_TEXT, report)
                            }
                            context.startActivity(Intent.createChooser(send, "Export diagnostics"))
                        } finally {
                            exporting = false
                        }
                    }
                },
                Modifier.fillMaxWidth(),
                enabled = rows.isNotEmpty() && !exporting,
            )
        }
    }
}

@Composable
private fun DiagnosticsVideo(
    row: LibraryRowModel,
    open: Boolean,
    shape: RoundedCornerShape,
    detailsGatewayProvider: () -> AppLibraryDetailsGateway?,
    onLoaded: () -> Unit,
    onToggle: () -> Unit,
) {
    SettingsPanel(shape = shape) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .clickable(role = Role.Button, onClick = onToggle)
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                row.title,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
                maxLines = if (isLargeText()) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                painterResource(R.drawable.ic_keyboard_arrow_down),
                contentDescription = null,
                modifier = Modifier.size(20.dp).rotate(if (open) 180f else 0f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (open) {
            var loading by remember(row) { mutableStateOf(true) }
            var facts by remember(row) { mutableStateOf<List<DiagnosticFact>?>(null) }
            LaunchedEffect(row) {
                val gateway = detailsGatewayProvider()
                facts = withContext(Dispatchers.IO) { loadFacts(gateway, row) }
                loading = false
                // The row is its full height in the next layout: hold it there once more, as
                // near the end of the list it was too short to stay where it was tapped.
                onLoaded()
            }
            Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                val shown = facts
                when {
                    loading -> Text("Loading details…", style = MaterialTheme.typography.bodyMedium)
                    shown == null -> Text("Details unavailable.", style = MaterialTheme.typography.bodyMedium)
                    else -> shown.forEach { DiagnosticsFactRow(it) }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsFactRow(fact: DiagnosticFact) {
    val style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp)
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = 5.dp)
    if (isLargeText()) {
        Column(modifier) {
            Text(fact.label, style = style, color = quiet)
            Text(fact.value, style = style)
        }
    } else {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(fact.label, style = style, color = quiet)
            Text(fact.value, Modifier.weight(1f), style = style, textAlign = TextAlign.End)
        }
    }
}
