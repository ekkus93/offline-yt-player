package com.ekkus.offlineytplayer.ui

import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import com.ekkus.offlineytplayer.R
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.TextUnit
import androidx.compose.runtime.produceState
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration

// The Library's videos: the one to continue, the grid and the list, and each item's actions.

@Composable
internal fun LibraryItems(
    layout: LibraryLayout,
    rows: List<LibraryRowModel>,
    continueWatching: LibraryRowModel?,
    onPlay: (LocalPlaybackAsset) -> Unit,
    onDetails: (LibraryRowModel) -> Unit,
    onRename: (LibraryRowModel) -> Unit,
    onRemove: (LibraryRowModel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val largest = isLargestText()
    // The video to continue leads the screen, so it is not repeated below.
    val others = if (continueWatching == null) rows else rows.filter { it.id != continueWatching.id }
    val grid = layout == LibraryLayout.Grid && !largest
    val contentPadding = PaddingValues(
        start = ScreenMargin,
        end = ScreenMargin,
        top = if (largest) 2.dp else 18.dp,
        bottom = 16.dp,
    )
    val header: @Composable (LibraryRowModel) -> Unit = { item ->
        Column {
            LibraryContinueItem(item, onPlay, onDetails, onRename, onRemove)
            if (others.isNotEmpty()) {
                Spacer(Modifier.height(if (grid) 24.dp else 12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                // The grid adds its own row spacing below the rule.
                if (grid) Spacer(Modifier.height(2.dp))
            }
        }
    }
    if (grid) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = modifier.fillMaxWidth(),
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            continueWatching?.let { item ->
                item(key = "library-continue", span = { GridItemSpan(maxLineSpan) }) { header(item) }
            }
            gridItems(others, key = { it.id }) { LibraryGridItem(it, onPlay, onDetails, onRename, onRemove) }
        }
    } else {
        LazyColumn(modifier.fillMaxWidth(), contentPadding = contentPadding) {
            continueWatching?.let { item -> item(key = "library-continue") { header(item) } }
            items(others, key = { it.id }) {
                LibraryListItem(it, onPlay, onDetails, onRename, onRemove)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

/** The most recent partly watched, playable item, shown as the Continue watching card. */
internal fun List<LibraryRowModel>.continueWatchingCandidate(): LibraryRowModel? =
    firstOrNull { it.resumePositionMs > 0 && LibraryPlaybackRoute.assetFor(it) != null &&
        (it.durationMs == null || it.resumePositionMs < it.durationMs) }

internal fun LibraryRowModel.watchedFraction(): Float? =
    durationMs?.takeIf { it > 0 && resumePositionMs > 0 }?.let { (resumePositionMs.toFloat() / it).coerceIn(0f, 1f) }

/** Test tags: a thumbnail with a file, and its decoded image once loaded (decoding is async). */
internal const val LibraryThumbnailTag = "library-thumbnail"

internal const val LibraryThumbnailLoadedTag = "library-thumbnail-loaded"

/**
 * Library artwork: the downloaded thumbnail when there is one, over a stable tinted tile per
 * item, with the watched progress along its lower edge.
 */
@Composable
private fun LibraryThumbnail(item: LibraryRowModel, modifier: Modifier) {
    val tints = ThumbnailTints
    val tint = tints[(item.id.hashCode() and Int.MAX_VALUE) % tints.size]
    val tagged = if (item.thumbnailPath != null) Modifier.testTag(LibraryThumbnailTag) else Modifier
    Box(modifier.then(tagged).clip(MaterialTheme.shapes.small).background(tint)) {
        item.thumbnailPath?.let { path ->
            val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, path) {
                value = withContext(Dispatchers.IO) { decodeLibraryThumbnail(path)?.asImageBitmap() }
            }
            bitmap?.let {
                Image(it, contentDescription = null, modifier = Modifier.fillMaxSize().testTag(LibraryThumbnailLoadedTag), contentScale = ContentScale.Crop)
            }
        }
        item.watchedFraction()?.let { fraction ->
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.22f)))
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(fraction).height(3.dp).background(MaterialTheme.colorScheme.tertiary))
        }
    }
}

/** The "More actions" button and its menu. [onArtwork] puts it on a dark disc so it shows on any picture. */
@Composable
private fun LibraryActionsMenu(
    item: LibraryRowModel,
    onDetails: (LibraryRowModel) -> Unit,
    onRename: (LibraryRowModel) -> Unit,
    onRemove: (LibraryRowModel) -> Unit,
    modifier: Modifier = Modifier,
    onArtwork: Boolean = false,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { expanded = true }, modifier = Modifier.size(MidnightTransit.MinimumTouchTarget)) {
            val disc = if (onArtwork) {
                Modifier.size(32.dp).background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f), CircleShape)
            } else {
                Modifier.size(32.dp)
            }
            Box(disc, contentAlignment = Alignment.Center) {
                Icon(
                    painterResource(R.drawable.ic_more_vert),
                    contentDescription = "More actions for ${SourceMetadataPolicy.title(item.title)}",
                    modifier = Modifier.size(20.dp),
                    tint = if (onArtwork) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("Details") },
                leadingIcon = { Icon(painterResource(R.drawable.ic_info), contentDescription = null) },
                onClick = { expanded = false; onDetails(item) },
            )
            DropdownMenuItem(
                text = { Text("Rename") },
                leadingIcon = { Icon(painterResource(R.drawable.ic_edit), contentDescription = null) },
                onClick = { expanded = false; onRename(item) },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Remove", color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                onClick = { expanded = false; onRemove(item) },
            )
        }
    }
}

/** A tap plays the item when it can play. */
@Composable
private fun Modifier.libraryPlayable(item: LibraryRowModel, onPlay: (LocalPlaybackAsset) -> Unit): Modifier {
    val asset = LibraryPlaybackRoute.assetFor(item)
    return clip(MaterialTheme.shapes.small)
        .clickable(enabled = asset != null, onClickLabel = "Play") { asset?.let(onPlay) }
}

/** The title, the facts under it and, when the item cannot play, why. */
@Composable
private fun LibraryItemTitle(item: LibraryRowModel, fontSize: TextUnit, lineHeight: TextUnit, modifier: Modifier = Modifier) {
    Text(
        SourceMetadataPolicy.title(item.title),
        modifier = modifier,
        style = MaterialTheme.typography.titleLarge.copy(fontSize = fontSize, lineHeight = lineHeight),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun LibraryItemFacts(item: LibraryRowModel, featured: Boolean, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp)
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier) {
        Text(libraryMetaLine(item, featured), style = style, color = color)
        LibraryPlaybackRoute.unavailableReason(item)?.let { Text(it, style = style, color = color) }
    }
}

/** The video being watched, leading the screen with wide artwork. */
@Composable
private fun LibraryContinueItem(
    item: LibraryRowModel,
    onPlay: (LocalPlaybackAsset) -> Unit,
    onDetails: (LibraryRowModel) -> Unit,
    onRename: (LibraryRowModel) -> Unit,
    onRemove: (LibraryRowModel) -> Unit,
) {
    val largest = isLargestText()
    Box {
        Column(Modifier.fillMaxWidth().libraryPlayable(item, onPlay).padding(top = if (largest) 12.dp else 0.dp)) {
            LibraryThumbnail(item, Modifier.fillMaxWidth().height(if (largest) 120.dp else 176.dp))
            Text(
                libraryContinueLabel(item),
                modifier = Modifier.padding(top = if (largest) 8.dp else 12.dp),
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            LibraryItemTitle(
                item,
                if (largest) 26.sp else 25.sp,
                30.sp,
                Modifier.padding(top = if (largest) 0.dp else 3.dp),
            )
            if (!largest) LibraryItemFacts(item, featured = true, Modifier.padding(top = 5.dp))
        }
        LibraryActionsMenu(
            item,
            onDetails,
            onRename,
            onRemove,
            Modifier.align(Alignment.TopEnd).padding(top = if (largest) 12.dp else 0.dp),
            onArtwork = true,
        )
    }
}

/** One row of the list layout. At the largest text sizes there is no artwork beside the title. */
@Composable
private fun LibraryListItem(
    item: LibraryRowModel,
    onPlay: (LocalPlaybackAsset) -> Unit,
    onDetails: (LibraryRowModel) -> Unit,
    onRename: (LibraryRowModel) -> Unit,
    onRemove: (LibraryRowModel) -> Unit,
) {
    if (isLargestText()) {
        // The actions button shares the facts' line, so the title keeps the full width.
        Box {
            Column(Modifier.fillMaxWidth().libraryPlayable(item, onPlay).padding(vertical = 12.dp)) {
                LibraryItemTitle(item, 26.sp, 30.sp)
                LibraryItemFacts(item, featured = false, Modifier.padding(end = MidnightTransit.MinimumTouchTarget))
            }
            LibraryActionsMenu(item, onDetails, onRename, onRemove, Modifier.align(Alignment.BottomEnd).padding(bottom = 6.dp))
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).libraryPlayable(item, onPlay).padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Scale the artwork with the screen so compact profiles keep a readable title column.
                val screenWidth = LocalConfiguration.current.screenWidthDp.dp
                LibraryThumbnail(item, Modifier.width((screenWidth * 0.28f).coerceIn(MinListThumbnailWidth, ListThumbnailWidth)).aspectRatio(16f / 9f))
                Column(Modifier.weight(1f)) {
                    LibraryItemTitle(item, 18.sp, 22.sp)
                    LibraryItemFacts(item, featured = false, Modifier.padding(top = 3.dp))
                }
            }
            LibraryActionsMenu(item, onDetails, onRename, onRemove)
        }
    }
}

@Composable
private fun LibraryGridItem(
    item: LibraryRowModel,
    onPlay: (LocalPlaybackAsset) -> Unit,
    onDetails: (LibraryRowModel) -> Unit,
    onRename: (LibraryRowModel) -> Unit,
    onRemove: (LibraryRowModel) -> Unit,
) {
    Box {
        Column(Modifier.fillMaxWidth().libraryPlayable(item, onPlay)) {
            LibraryThumbnail(item, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
            LibraryItemTitle(item, 18.sp, 22.sp, Modifier.padding(top = 9.dp))
            LibraryItemFacts(item, featured = false, Modifier.padding(top = 3.dp))
        }
        LibraryActionsMenu(item, onDetails, onRename, onRemove, Modifier.align(Alignment.TopEnd), onArtwork = true)
    }
}

/** The Library side margin. */
internal val ScreenMargin = 24.dp

private val ListThumbnailWidth = 120.dp

private val MinListThumbnailWidth = 80.dp
