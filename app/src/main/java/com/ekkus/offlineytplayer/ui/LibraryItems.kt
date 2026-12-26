package com.ekkus.offlineytplayer.ui

import android.graphics.Bitmap
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material3.LocalTextStyle
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.R
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.shadow.Shadow as DropShadow

// The Library's videos: the featured one, the grid and the list, and their artwork.

/** The grid or list under the featured video. A tap on an item opens its details. */
@Composable
internal fun LibraryItems(
    layout: LibraryLayout,
    rows: List<LibraryRowModel>,
    onDetails: (LibraryRowModel) -> Unit,
    modifier: Modifier = Modifier,
    topPadding: Dp = 18.dp,
    header: (@Composable () -> Unit)? = null,
) {
    val largest = isLargestText()
    val contentPadding = PaddingValues(start = ScreenMargin, end = ScreenMargin, top = topPadding, bottom = 16.dp)
    if (layout == LibraryLayout.Grid && !largest) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = modifier.fillMaxWidth(),
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(22.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            gridItems(rows, key = { it.id }) { LibraryGridItem(it, onDetails) }
        }
    } else {
        LazyColumn(modifier.fillMaxWidth(), contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            header?.let { item(key = "library-featured") { it() } }
            items(rows, key = { it.id }) { LibraryListItem(it, onDetails) }
        }
    }
}

/** The most recent partly watched, playable item. */
internal fun List<LibraryRowModel>.continueWatchingCandidate(): LibraryRowModel? =
    firstOrNull { it.resumePositionMs > 0 && LibraryPlaybackRoute.assetFor(it) != null &&
        (it.durationMs == null || it.resumePositionMs < it.durationMs) }

/** The video that fills the top of the screen: the one to continue, else the first that plays. */
internal fun List<LibraryRowModel>.featuredCandidate(): LibraryRowModel? =
    continueWatchingCandidate() ?: firstOrNull { LibraryPlaybackRoute.assetFor(it) != null }

internal fun LibraryRowModel.watchedFraction(): Float? =
    durationMs?.takeIf { it > 0 && resumePositionMs > 0 }?.let { (resumePositionMs.toFloat() / it).coerceIn(0f, 1f) }

/** Test tags: a thumbnail with a file, and its decoded image once loaded (decoding is async). */
internal const val LibraryThumbnailTag = "library-thumbnail"

internal const val LibraryThumbnailLoadedTag = "library-thumbnail-loaded"

/** A decoded thumbnail and its average color, used for its shadow or glow. */
internal class LibraryArtworkImage(val image: ImageBitmap, val color: Color)

@Composable
internal fun rememberLibraryArtwork(path: String?, targetEdge: Int? = null): LibraryArtworkImage? {
    val artwork by produceState<LibraryArtworkImage?>(null, path) {
        value = path?.let {
            withContext(Dispatchers.IO) {
                val decoded = if (targetEdge == null) decodeLibraryThumbnail(it) else decodeLibraryThumbnail(it, targetEdge)
                decoded?.let { bitmap ->
                    val average = Bitmap.createScaledBitmap(bitmap, 1, 1, true).getPixel(0, 0)
                    LibraryArtworkImage(bitmap.asImageBitmap(), Color(average))
                }
            }
        }
    }
    return artwork
}

internal fun libraryTint(id: String): Color = ThumbnailTints[(id.hashCode() and Int.MAX_VALUE) % ThumbnailTints.size]

/**
 * Library artwork: the downloaded thumbnail when there is one, over a stable tinted tile per
 * item. [modifier] sets its size and shape.
 */
@Composable
internal fun LibraryArtwork(item: LibraryRowModel, artwork: LibraryArtworkImage?, modifier: Modifier) {
    val tagged = if (item.thumbnailPath != null) Modifier.testTag(LibraryThumbnailTag) else Modifier
    Box(modifier.then(tagged).background(libraryTint(item.id))) {
        artwork?.let {
            Image(it.image, contentDescription = null, modifier = Modifier.fillMaxSize().testTag(LibraryThumbnailLoadedTag), contentScale = ContentScale.Crop)
        }
    }
}

/** A small rounded thumbnail. */
@Composable
internal fun LibraryThumbnail(item: LibraryRowModel, modifier: Modifier, corner: Dp = 12.dp, shadow: Boolean = false) {
    val artwork = rememberLibraryArtwork(item.thumbnailPath)
    val shape = RoundedCornerShape(corner)
    val lifted = if (shadow) {
        val color = (artwork?.color ?: libraryTint(item.id)).copy(alpha = 0.6f)
        modifier.dropShadow(shape, DropShadow(radius = 16.dp, color = color, offset = DpOffset(0.dp, 8.dp)))
    } else {
        modifier
    }
    LibraryArtwork(item, artwork, lifted.clip(shape))
}

/** How far a video has been watched, in teal. */
@Composable
internal fun LibraryProgress(fraction: Float, modifier: Modifier = Modifier) {
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
    val watched = MaterialTheme.colorScheme.tertiary
    Box(
        modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).drawBehind {
            drawRect(track)
            val width = size.width * fraction
            val left = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) size.width - width else 0f
            drawRect(watched, topLeft = Offset(left, 0f), size = Size(width, size.height))
        },
    )
}

/**
 * The featured video's languages and size on one line. When they do not fit, the languages are
 * counted, as on Add ("English + 3 more"), so that the size stays in view.
 */
@Composable
private fun FeaturedFacts(item: LibraryRowModel, modifier: Modifier) {
    val full = libraryMetaLine(item, featured = true)
    val short = libraryShortMetaLine(item)
    val style = MaterialTheme.typography.bodyMedium
    val measurer = rememberTextMeasurer()
    val base = LocalTextStyle.current
    BoxWithConstraints(modifier) {
        val fits = measurer.measure(full, base.merge(style), softWrap = false, maxLines = 1).size.width <=
            constraints.maxWidth
        Text(
            if (fits || short == null) full else short,
            style = style,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (fits || short == null) 1 else 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The featured video's words and actions: the continue label, title, facts, progress, then the
 * play button beside the button that opens its details.
 */
@Composable
internal fun LibraryFeaturedText(
    item: LibraryRowModel,
    onPlay: (LocalPlaybackAsset) -> Unit,
    onDetails: (LibraryRowModel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val large = isLargeText()
    val largest = isLargestText()
    val asset = LibraryPlaybackRoute.assetFor(item)
    val resuming = item.resumePositionMs > 0 && (item.durationMs == null || item.resumePositionMs < item.durationMs)
    Column(modifier) {
        if (resuming) {
            Text(
                libraryContinueLabel(item),
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
        Text(
            SourceMetadataPolicy.title(item.title),
            modifier = Modifier.padding(top = 4.dp).libraryOpensDetails(item, onDetails),
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = if (large) 26.sp else 36.sp,
                lineHeight = if (large) 30.sp else 40.sp,
                letterSpacing = if (large) 0.sp else (-0.6).sp,
            ),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (!largest) FeaturedFacts(item, Modifier.padding(top = if (large) 4.dp else 8.dp))
        item.watchedFraction()?.takeIf { resuming }?.let {
            LibraryProgress(it, Modifier.padding(top = if (large) 8.dp else 16.dp))
        }
        Row(
            Modifier.fillMaxWidth().padding(top = if (large) 10.dp else 18.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ProgramPrimaryButton(
                text = if (resuming) "Continue" else "Play",
                icon = androidx.compose.ui.res.painterResource(R.drawable.ic_play_arrow_fill1),
                onClick = { asset?.let(onPlay) },
                // Names the action "Play" for TalkBack and for the tests that play a video.
                modifier = Modifier.weight(1f).semantics { onClick(label = "Play", action = null) },
                enabled = asset != null,
            )
            ProgramSquareIconButton(
                icon = androidx.compose.ui.res.painterResource(R.drawable.ic_more_vert),
                contentDescription = "Video details",
                onClick = { onDetails(item) },
            )
        }
    }
}

/** A tap opens the item's details, where it can be played, renamed and removed. */
internal fun Modifier.libraryOpensDetails(item: LibraryRowModel, onDetails: (LibraryRowModel) -> Unit): Modifier =
    clickable(onClickLabel = "Details") { onDetails(item) }

/** The title, the facts under it and, when the item cannot play, why. */
@Composable
private fun LibraryItemText(item: LibraryRowModel, modifier: Modifier = Modifier, factsTop: Dp = 3.dp) {
    val largest = isLargestText()
    val style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp)
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier) {
        Text(
            SourceMetadataPolicy.title(item.title),
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = if (largest) 26.sp else 18.sp,
                lineHeight = if (largest) 30.sp else 22.sp,
            ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(libraryMetaLine(item, featured = false), modifier = Modifier.padding(top = factsTop), style = style, color = color)
        LibraryPlaybackRoute.unavailableReason(item)?.let { Text(it, style = style, color = color) }
    }
}

/** One panel of the list layout. At the largest text sizes there is no artwork beside the title. */
@Composable
private fun LibraryListItem(item: LibraryRowModel, onDetails: (LibraryRowModel) -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().libraryPanel(shape).clip(shape).libraryOpensDetails(item, onDetails).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!isLargestText()) LibraryThumbnail(item, Modifier.width(84.dp).height(52.dp), corner = 8.dp)
        LibraryItemText(item, Modifier.weight(1f))
    }
}

@Composable
private fun LibraryGridItem(item: LibraryRowModel, onDetails: (LibraryRowModel) -> Unit) {
    Column(Modifier.fillMaxWidth().libraryOpensDetails(item, onDetails)) {
        LibraryThumbnail(item, Modifier.fillMaxWidth().aspectRatio(16f / 9f), shadow = true)
        LibraryItemText(item, Modifier.padding(top = 10.dp))
    }
}

/** A gradient behind artwork text: clear above, solid ground from [solidFrom] down. */
internal fun Modifier.libraryFade(ground: Color, reach: Dp = 110.dp, solidFrom: Dp = 44.dp): Modifier = drawBehind {
    val top = -reach.toPx()
    val solid = solidFrom.toPx()
    val span = solid - top
    drawRect(
        brush = Brush.verticalGradient(
            0f to ground.copy(alpha = 0f),
            (-top / span) * 0.6f to ground.copy(alpha = 0.6f),
            (-top / span) to ground.copy(alpha = 0.9f),
            1f to ground,
            startY = top,
            endY = solid,
        ),
        topLeft = Offset(0f, top),
        size = Size(size.width, solid - top + 2.dp.toPx()), // covers the artwork edge row
    )
    if (size.height > solid) drawRect(ground, topLeft = Offset(0f, solid), size = Size(size.width, size.height - solid))
}

/** The Library side margin. */
internal val ScreenMargin = 24.dp
