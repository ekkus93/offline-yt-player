package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.R
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetails
import com.ekkus.offlineytplayer.coregateway.CoreSourceAudioTrack
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.playback.storedAudioLanguageName
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Audio languages of a video already in the Library (ADR 0008): add or remove them later.

/** One row of the page. A stored row is on this phone already; the others can be added. */
internal data class LibraryAudioRow(
    val trackId: String,
    val name: String,
    val bytes: Long?,
    val stored: Boolean,
    val original: Boolean = false,
)

internal const val LibraryOriginalTrackId = "original"

/** The original, then the stored languages, then those the source still offers. */
internal fun libraryAudioRows(
    row: LibraryRowModel,
    details: CoreLibraryDetails?,
    offered: List<CoreSourceAudioTrack>,
    locale: Locale = Locale.getDefault(),
): List<LibraryAudioRow> {
    val stored = row.storedAudio
    fun storedBytes(trackId: String): Long? =
        details?.assets?.firstOrNull { it.assetId.startsWith("audio:") && it.assetId.endsWith(":$trackId") }?.bytes
    val original = LibraryAudioRow(
        trackId = LibraryOriginalTrackId,
        name = storedAudioLanguageName(stored.originalLanguage, stored.originalDisplayName, locale) ?: "Original",
        // The stored original audio file, when it is separate from the video.
        bytes = details?.assets?.firstOrNull { it.assetId == "audio" }?.bytes,
        stored = true,
        original = true,
    )
    val extras = stored.extraTracks.filter { it.trackId.isNotBlank() }.distinctBy { it.trackId }.map {
        LibraryAudioRow(
            trackId = it.trackId,
            name = storedAudioLanguageName(it.language, it.displayName, locale) ?: "Audio track",
            bytes = storedBytes(it.trackId),
            stored = true,
        )
    }
    val have = extras.mapTo(mutableSetOf()) { it.trackId }
    val more = offered.filter { !it.isOriginal && it.trackId !in have }.distinctBy { it.trackId }.map {
        LibraryAudioRow(
            trackId = it.trackId,
            name = storedAudioLanguageName(it.language, it.displayName, locale) ?: "Audio track",
            bytes = it.estimatedBytes,
            stored = false,
        )
    }
    return listOf(original) + extras + more
}

/** "2 languages, 78 MB of audio" for the checked rows; the size only when every one states it. */
internal fun libraryAudioTotal(rows: List<LibraryAudioRow>, checked: Set<String>): String {
    val chosen = rows.filter { it.original || it.trackId in checked }
    val count = if (chosen.size == 1) "1 language" else "${chosen.size} languages"
    if (chosen.any { it.bytes == null }) return count
    return "$count, ${DisplayFormat.bytes(chosen.sumOf { it.bytes ?: 0L })} of audio"
}

/** Names what confirming will delete, or null when nothing is. */
internal fun libraryAudioRemovalWarning(rows: List<LibraryAudioRow>, checked: Set<String>): String? {
    val gone = rows.filter { it.stored && !it.original && it.trackId !in checked }.map { it.name }
    if (gone.isEmpty()) return null
    val verb = if (gone.size == 1) "is" else "are"
    return "${gone.joinToString(", ")} $verb deleted from this phone."
}

private sealed interface Offer {
    data object Looking : Offer
    data class Found(val tracks: List<CoreSourceAudioTrack>) : Offer
    data class Failed(val reason: String) : Offer
}

@Composable
internal fun LibraryAudioPage(
    row: LibraryRowModel,
    details: CoreLibraryDetails?,
    sourceGateway: AppSourceAnalysisGateway?,
    downloadGateway: AppDownloadControlGateway?,
    mutationGateway: () -> AppLibraryMutationGateway?,
    libraryRootPath: String?,
    onBack: () -> Unit,
    onDone: (String?) -> Unit,
) {
    val url = details?.canonicalUrl?.takeIf(String::isNotBlank)
    var offer by remember(row.id) { mutableStateOf<Offer>(Offer.Looking) }
    LaunchedEffect(row.id, url, sourceGateway) {
        offer = when {
            sourceGateway == null || downloadGateway == null -> Offer.Failed("Adding languages is unavailable.")
            url == null -> Offer.Failed("Adding languages needs the video's source link.")
            else -> try {
                val result = withContext(Dispatchers.IO) { sourceGateway.analyze(url) }
                val analysis = result.value
                if (analysis == null) {
                    Offer.Failed(
                        "More languages could not be listed. Adding one needs a connection. " +
                            SourceMetadataPolicy.diagnostic(result.error?.message.orEmpty()),
                    )
                } else {
                    Offer.Found(analysis.audioTracks)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Offer.Failed("More languages could not be listed. Adding one needs a connection.")
            }
        }
    }
    val rows = libraryAudioRows(row, details, (offer as? Offer.Found)?.tracks.orEmpty())
    val storedIds = rows.filter { it.stored && !it.original }.map { it.trackId }.toSet()
    var checked by remember(row.id, storedIds) { mutableStateOf(storedIds) }
    var busy by remember(row.id) { mutableStateOf(false) }
    var failure by remember(row.id) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun apply() {
        val remove = storedIds - checked
        val add = rows.filter { !it.stored && it.trackId in checked }
        if (remove.isEmpty() && add.isEmpty()) {
            onBack()
            return
        }
        busy = true
        failure = null
        scope.launch {
            val problems = mutableListOf<String>()
            val queued = mutableListOf<String>()
            try {
                withContext(Dispatchers.IO) {
                    remove.forEach { trackId ->
                        val gateway = mutationGateway()
                        val root = libraryRootPath
                        val result = if (gateway == null || root == null) {
                            null
                        } else {
                            gateway.removeAudioLanguage(root, row.id, trackId, confirmed = true)
                        }
                        if (result == null || result.error != null || result.value != true) {
                            val name = rows.first { it.trackId == trackId }.name
                            val why = result?.error?.message?.let(SourceMetadataPolicy::diagnostic)
                            problems += "Could not remove $name${why?.let { ": $it" } ?: "."}"
                        }
                    }
                    add.forEach { track ->
                        val result = downloadGateway?.addAudioLanguage(row.id, track.trackId)
                        if (result == null || result.error != null || result.value == null) {
                            val why = result?.error?.message?.let(SourceMetadataPolicy::diagnostic)
                            problems += "Could not add ${track.name}${why?.let { ": $it" } ?: "."}"
                        } else {
                            queued += track.name
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                problems += "The audio languages could not be changed."
            }
            busy = false
            if (problems.isEmpty()) {
                onDone(queued.takeIf { it.isNotEmpty() }?.let { "Downloading ${it.joinToString(", ")} audio. See Downloads." })
            } else {
                failure = (problems + queued.map { "Downloading $it audio." }).joinToString(" ")
            }
        }
    }

    val artwork = rememberLibraryArtwork(row.thumbnailPath)
    val glow = (artwork?.color ?: libraryTint(row.id)).copy(alpha = if (isLightGround()) 0.14f else 0.28f)
    Column(Modifier.fillMaxSize().videoGlow(glow)) {
        LibraryPageBar("Back to video details", onBack)
        Column(Modifier.padding(horizontal = ScreenMargin)) {
            LibraryTitle("Audio languages")
            if (!isLargestText()) {
                Text(
                    SourceMetadataPolicy.title(row.title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            items(rows, key = { it.trackId }) { audio ->
                AudioRow(audio, checked = audio.original || audio.trackId in checked, enabled = !busy) {
                    checked = if (audio.trackId in checked) checked - audio.trackId else checked + audio.trackId
                }
            }
            val note = when (val current = offer) {
                Offer.Looking -> "Looking for more languages…"
                is Offer.Failed -> current.reason
                is Offer.Found -> null
            }
            note?.let {
                item(key = "library-audio-note") {
                    Text(
                        it,
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(start = ScreenMargin, end = ScreenMargin, top = 14.dp, bottom = 20.dp),
        ) {
            Text(
                failure ?: listOfNotNull(libraryAudioTotal(rows, checked), libraryAudioRemovalWarning(rows, checked)).joinToString(". "),
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            LibraryGlassButton(
                "Use these languages",
                onClick = { apply() },
                tone = LibraryButtonTone.Primary,
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                minHeight = 54.dp,
            )
        }
    }
}

/** The soft glow in the video's color at the top of the ground. */
private fun Modifier.videoGlow(color: Color): Modifier = drawBehind {
    drawRect(
        Brush.radialGradient(
            colors = listOf(color, color.copy(alpha = 0f)),
            center = Offset(size.width / 2f, 0f),
            radius = size.width,
        ),
    )
}

@Composable
private fun AudioRow(audio: LibraryAudioRow, checked: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val surface = if (checked) Modifier.libraryPanel(shape) else Modifier
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).then(surface).clip(shape)
            .toggleable(value = checked, enabled = enabled && !audio.original, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(audio.name, style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp))
            val detail = when {
                audio.original -> "Original, always kept"
                audio.bytes != null -> DisplayFormat.bytes(audio.bytes)
                audio.stored -> "On this phone"
                else -> "Size unknown"
            }
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = if (audio.original) colors.onTertiaryContainer else colors.onSurfaceVariant,
            )
        }
        val box = RoundedCornerShape(6.dp)
        val fill = when {
            audio.original -> colors.tertiary
            checked -> colors.primary
            else -> Color.Transparent
        }
        Box(
            Modifier.size(24.dp).background(fill, box).then(
                if (checked) Modifier else Modifier.border(1.5.dp, colors.outline, box),
            ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(
                    painterResource(if (audio.original) R.drawable.ic_offline_pin else R.drawable.ic_check),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = if (audio.original) colors.onTertiary else colors.onPrimary,
                )
            }
        }
    }
}
