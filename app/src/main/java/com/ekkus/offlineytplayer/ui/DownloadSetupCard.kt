package com.ekkus.offlineytplayer.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import androidx.compose.ui.graphics.shadow.Shadow as DropShadow

// What the Add screen shows about an analyzed video: artwork, title, quality, the rows that open
// the language and subtitle pages, and the thumbnail loader.

/** How many segments the quality row holds. With more choices, the last one opens the Quality page. */
private const val SetupVisibleQualityChoices = 4

internal const val UnknownDurationLabel = "Unknown duration"

/** Decimal units, matching the Library ("412 MB"); tiny sizes stay in plain bytes. */
internal fun setupProviderLabel(provider: String?): String? {
    // Check for blank first: the diagnostic redactor turns blank input into "Unknown error".
    val clean = provider?.takeIf { it.isNotBlank() }?.let(SourceMetadataPolicy::diagnostic)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        clean.equals("youtube", ignoreCase = true) -> "YouTube"
        clean.equals("direct-link", ignoreCase = true) -> "Direct link"
        else -> clean.replaceFirstChar { it.uppercase() }
    }
}

/**
 * The qualities shown as segments: all of them when they fit, else one fewer than the row holds,
 * leaving room for "More". The selected quality is always among them.
 */
internal fun visibleQualityChoices(options: List<String>, selected: String): List<String> {
    if (options.size <= SetupVisibleQualityChoices) return options
    val head = options.take(SetupVisibleQualityChoices - 1)
    return if (selected in head || selected !in options) head else head.dropLast(1) + selected
}

/** Sizes of the analyzed block; [compact] is for a short screen, so nothing needs scrolling. */
private class SetupMetrics(compact: Boolean, large: Boolean) {
    val artworkWidth = if (large) 96.dp else if (compact) 112.dp else 150.dp
    val artworkHeight = if (large) 56.dp else if (compact) 64.dp else 86.dp
    val gapAboveArtwork = if (compact) 10.dp else 20.dp
    val gapAboveQuality = if (compact) 10.dp else 24.dp
    val gapAboveRows = if (compact) 10.dp else 18.dp
    val rowHeight = if (compact) 48.dp else 56.dp
}

/**
 * The analyzed video and its choices. At the largest text sizes there is no artwork and Quality
 * is a row like the others.
 */
@Composable
internal fun AddSetupContent(
    setup: DownloadSetupState,
    artwork: SetupThumbnail,
    glow: Color,
    compact: Boolean,
    enabled: Boolean,
    onSetupChange: (DownloadSetupState) -> Unit,
    onQuality: () -> Unit,
    onLanguages: () -> Unit,
    onSubtitles: () -> Unit,
) {
    val large = isLargeText()
    val largest = isLargestText()
    val metrics = SetupMetrics(compact, large)
    val title = SourceMetadataPolicy.title(SourceMetadataPolicy.diagnostic(setup.title))
    val details = listOfNotNull(
        setupProviderLabel(setup.sourceProvider),
        AddPresentation.durationText(setup.durationLabel),
    ).joinToString(", ")

    Column(Modifier.fillMaxWidth()) {
        Spacer(Modifier.height(metrics.gapAboveArtwork))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!largest) {
                SetupArtwork(
                    artwork,
                    Modifier
                        .size(metrics.artworkWidth, metrics.artworkHeight)
                        .dropShadow(
                            RoundedCornerShape(AddButtonCorner),
                            DropShadow(radius = 20.dp, color = glow.copy(alpha = 0.6f), offset = DpOffset(0.dp, 10.dp)),
                        )
                        .clip(RoundedCornerShape(AddButtonCorner)),
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge.let {
                        if (large) it.copy(fontSize = 18.sp, lineHeight = 22.sp)
                        else it.copy(fontSize = 22.sp, lineHeight = 26.sp)
                    },
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = if (large || compact) 2 else 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    details,
                    modifier = Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(metrics.gapAboveQuality))
        if (largest) {
            AddRowGroup(
                listOf(AddRow("Quality", AddWorkflowPolicy.displayLabel(setup.qualityLabel), onQuality)),
                stacked = true,
                enabled = enabled,
                minHeight = metrics.rowHeight,
            )
        } else {
            Text(
                "Quality",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            QualitySegments(setup, large, enabled, onSetupChange, onQuality)
        }

        val choice = setup.audioLanguageChoice()
        val rows = listOfNotNull(
            AddRow(
                "Audio languages",
                AddPresentation.audioValue(choice),
                onLanguages,
                shortValue = AddPresentation.audioShortValue(AddPresentation.audioNames(choice)),
            ).takeIf { choice.visible },
            AddRow("Subtitles", AddPresentation.subtitleValue(setup), onSubtitles)
                .takeIf { setup.subtitleOptions.isNotEmpty() },
        )
        if (rows.isNotEmpty()) {
            Spacer(Modifier.height(if (largest) 5.dp else metrics.gapAboveRows))
            AddRowGroup(rows, stacked = large, enabled = enabled, minHeight = metrics.rowHeight)
        }
    }
}

private class Segment(
    val label: String,
    val description: String?,
    val selected: Boolean,
    val weight: Float,
    val onClick: () -> Unit,
)

/** One joined row of qualities, or two by two at large text. */
@Composable
private fun QualitySegments(
    setup: DownloadSetupState,
    twoByTwo: Boolean,
    enabled: Boolean,
    onSetupChange: (DownloadSetupState) -> Unit,
    onMore: () -> Unit,
) {
    val visible = visibleQualityChoices(setup.qualityOptions, setup.qualityLabel)
    val segments = visible.map { quality ->
        val full = AddWorkflowPolicy.displayLabel(quality)
        val short = AddPresentation.qualityShortLabel(full)
        Segment(
            label = short,
            description = full.takeIf { it != short },
            selected = quality == setup.qualityLabel,
            // "Audio only" is the one label wider than a resolution.
            weight = if (full.equals("Audio only", ignoreCase = true)) 1.35f else 1f,
        ) { onSetupChange(setupWithQuality(setup, quality)) }
    } + listOfNotNull(
        Segment("More", "More qualities", selected = false, weight = 1f, onClick = onMore)
            .takeIf { setup.qualityOptions.size > visible.size },
    )

    val rows = if (twoByTwo) segments.chunked(2) else listOf(segments)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        rows.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEachIndexed { index, segment ->
                    val start = if (index == 0 || segment.selected) AddButtonCorner else AddGroupInnerCorner
                    val end = if (index == row.lastIndex || segment.selected) AddButtonCorner else AddGroupInnerCorner
                    AddGlassButton(
                        onClick = segment.onClick,
                        modifier = Modifier
                            .weight(segment.weight)
                            .describedAs(segment.description)
                            .semantics { selected = segment.selected },
                        primary = segment.selected,
                        enabled = enabled,
                        shape = RoundedCornerShape(topStart = start, topEnd = end, bottomEnd = end, bottomStart = start),
                        minHeight = 48.dp,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                    ) {
                        AddButtonText(segment.label, small = true, strong = segment.selected)
                    }
                }
            }
        }
    }
}

/** The thumbnail when one decodes, otherwise a tinted gradient placeholder. */
@Composable
private fun SetupArtwork(artwork: SetupThumbnail, modifier: Modifier = Modifier) {
    val thumbnail = artwork.bitmap
    if (thumbnail == null) {
        val description = if (artwork.loading) "Loading preview" else "Preview unavailable"
        BoxWithConstraints(
            modifier.background(SetupPlaceholderBase).semantics { contentDescription = description },
        ) {
            val w = constraints.maxWidth.toFloat()
            val h = constraints.maxHeight.toFloat()
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(
                        listOf(SetupPlaceholderGlowA, Color.Transparent),
                        center = Offset(w * 0.3f, h * 0.35f),
                        radius = maxOf(w, h) * 0.5f,
                    ),
                ),
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(
                        listOf(SetupPlaceholderGlowB, Color.Transparent),
                        center = Offset(w * 0.8f, h * 0.75f),
                        radius = maxOf(w, h) * 0.45f,
                    ),
                ),
            )
        }
    } else {
        Image(
            bitmap = thumbnail.asImageBitmap(),
            contentDescription = "Video thumbnail",
            modifier = modifier,
            contentScale = ContentScale.Crop,
        )
    }
}

private val SetupPlaceholderBase = Color(0xFF2A3550)

private val SetupPlaceholderGlowA = Color(0xFF5B76B5)

private val SetupPlaceholderGlowB = Color(0xFF276F68)

/** Fetches an accepted thumbnail URL, blocking; tests replace it to stay off the network. */
internal val LocalSetupThumbnailLoader = staticCompositionLocalOf<(String) -> Bitmap?> { ::loadBoundedSetupThumbnail }

/** The artwork of the analyzed video: its bitmap once decoded, or whether that is still pending. */
internal class SetupThumbnail(val bitmap: Bitmap?, val loading: Boolean)

/** Thumbnails already decoded, so artwork once shown comes back without another fetch. */
private val shownThumbnails = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
}

/**
 * The video's thumbnail, loaded off the main thread. It is kept in memory, so leaving Add or
 * recreating the screen does not lose it when the network has gone; a failed load is tried
 * again the next time the screen is composed.
 */
@Composable
internal fun rememberSetupThumbnail(thumbnailUrl: String?): SetupThumbnail {
    val accepted = SetupThumbnailPolicy.acceptedUrl(thumbnailUrl)
    val load = LocalSetupThumbnailLoader.current
    return key(accepted) {
        val kept = accepted?.let(shownThumbnails::get)
        produceState(SetupThumbnail(kept, loading = accepted != null && kept == null)) {
            if (accepted == null || kept != null) return@produceState
            val bitmap = withContext(Dispatchers.IO) { load(accepted) }
            if (bitmap != null) shownThumbnails.put(accepted, bitmap)
            value = SetupThumbnail(bitmap, loading = false)
        }.value
    }
}

/** The glow behind a screen about this video, from its thumbnail's colors. */
@Composable
internal fun rememberSetupGlow(thumbnail: Bitmap?): Color = remember(thumbnail) {
    val pixels = thumbnail?.let { bitmap ->
        IntArray(GlowSamples * GlowSamples) { index ->
            bitmap.getPixel(
                (index % GlowSamples) * bitmap.width / GlowSamples,
                (index / GlowSamples) * bitmap.height / GlowSamples,
            )
        }
    }
    pixels?.let(AddPresentation::glowArgb)?.let { Color(it) } ?: DefaultGlow
}

private const val GlowSamples = 16

/** The mockups' glow, used before there is a video. */
private val DefaultGlow = Color(0xFFC2567A)

private fun loadBoundedSetupThumbnail(url: String): Bitmap? = runCatching {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.instanceFollowRedirects = false
    connection.connectTimeout = SetupThumbnailPolicy.ConnectTimeoutMs
    connection.readTimeout = SetupThumbnailPolicy.ReadTimeoutMs
    connection.requestMethod = "GET"
    try {
        connection.connect()
        if (connection.responseCode !in 200..299) return@runCatching null
        val declared = connection.contentLengthLong
        if (declared > SetupThumbnailPolicy.MaxBytes) return@runCatching null
        val bytes = connection.inputStream.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                if (output.size() + read > SetupThumbnailPolicy.MaxBytes) return@runCatching null
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        }
        decodeBoundedSetupThumbnail(bytes)
    } finally {
        connection.disconnect()
    }
}.getOrNull()

/** Reject decoded-image bombs before allocating pixel memory. HTTP byte limits alone are insufficient. */
internal fun decodeBoundedSetupThumbnail(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (!SetupThumbnailDecodePolicy.acceptsDimensions(bounds.outWidth, bounds.outHeight)) return null

    val bitmap = BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 },
    ) ?: return null
    if (!SetupThumbnailDecodePolicy.acceptsDimensions(bitmap.width, bitmap.height)) {
        bitmap.recycle()
        return null
    }
    return bitmap
}

internal fun sourceSubtitleLabel(label: String?, language: String, autoGenerated: Boolean): String {
    val base = label?.takeIf { it.isNotBlank() } ?: language
    return if (autoGenerated) "$base (auto)" else base
}

internal fun setupWithQuality(setup: DownloadSetupState, qualityLabel: String): DownloadSetupState = setup.copy(
    qualityLabel = qualityLabel,
    selectedQualityChoiceId = AddWorkflowPolicy.selectedQuality(setup.qualityChoiceIdsByLabel, qualityLabel).choiceId,
    readyForDownload = AddWorkflowPolicy.selectedQuality(setup.qualityChoiceIdsByLabel, qualityLabel).readyForDownload,
).withEstimatedSizeLabel()
