package com.ekkus.offlineytplayer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Box
import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import com.ekkus.offlineytplayer.coregateway.CoreAudioInventoryTrack
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryDetailsGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.CoreLibraryDetails
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.LocalPlaybackPolicy
import com.ekkus.offlineytplayer.playback.LocalSubtitleTrack
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import com.ekkus.offlineytplayer.resilience.CorruptionRecoveryPolicy
import com.ekkus.offlineytplayer.resilience.RecoveryUiAction
import com.ekkus.offlineytplayer.resilience.RecoveryUiState
import com.ekkus.offlineytplayer.settings.AppSettingsMutation
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import com.ekkus.offlineytplayer.settings.LibraryLayoutSetting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import com.ekkus.offlineytplayer.R
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Spacer
import com.ekkus.offlineytplayer.coregateway.CoreSubtitleInventoryTrack
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow

// Models and small pieces shared by the Library and Downloads screens (split from LibraryDownloads.kt).
internal enum class LibraryLayout { List, Grid }

internal enum class DownloadUiState { Active, Paused, Failed, Completed, Canceled }

internal data class LibraryRowModel(
    val id: String,
    val title: String,
    val detail: String,
    val completed: Boolean = true,
    val videoPath: String? = null,
    val audioPath: String? = null,
    val subtitleTracks: List<LocalSubtitleTrack> = emptyList(),
    val resumePositionMs: Long = 0,
    val durationMs: Long? = null,
    val thumbnailPath: String? = null,
    val totalBytes: Long? = null,
    val quality: String? = null,
    /** No video is stored: [videoPath] is the audio file itself. */
    val audioOnly: Boolean = false,
    val storedAudio: StoredAudioLanguages = StoredAudioLanguages(),
    /** Every extra language stored or downloading, playable or not; null when it could not be read. */
    val audioInventory: List<CoreAudioInventoryTrack>? = emptyList(),
    /** Every subtitle track stored or downloading, shown or not; null when it could not be read. */
    val subtitleInventory: List<CoreSubtitleInventoryTrack>? = emptyList(),
)

internal data class DownloadRowModel(
    val id: String,
    val title: String,
    val state: DownloadUiState,
    val percent: Int?,
    val size: String,
    val error: String? = null,
    /** The core's kind for [error], as the gateway names it. */
    val errorKind: String? = null,
    /** False when a failed download left nothing that Retry could run. */
    val retryable: Boolean = true,
    val stateLabel: String = state.name,
    val speedLabel: String = "Speed unavailable",
    val etaLabel: String = "ETA unavailable",
    /** Non-null while the core holds the download in RETRY_WAIT: why it is not moving. */
    val waitingLabel: String? = null,
    /** Waiting its turn on an allowed network: nothing is transferring yet. */
    val queued: Boolean = false,
    /** Non-null when this is the download of one extra audio language. */
    val audioLanguage: DownloadRowAudioLanguage? = null,
    /** Non-null when this download adds subtitles to a video: the track's name. */
    val subtitleName: String? = null,
    /** A thumbnail file inside the library, already checked; null shows the placeholder. */
    val thumbnailPath: String? = null,
)

internal sealed class LibraryScreenState {
    object Loading : LibraryScreenState()
    data class Ready(val rows: List<LibraryRowModel>) : LibraryScreenState()
    data class Unavailable(val reason: String) : LibraryScreenState()
    /** [temporary]: the core says the failure passes by itself. */
    data class Failed(val message: String, val temporary: Boolean = false) : LibraryScreenState()
}

internal sealed class DownloadsScreenState {
    object Loading : DownloadsScreenState()
    data class Ready(val rows: List<DownloadRowModel>) : DownloadsScreenState()
    data class Unavailable(val reason: String) : DownloadsScreenState()
    data class Failed(val message: String, val temporary: Boolean = false) : DownloadsScreenState()
}

internal val ThumbnailTints = listOf(Color(0xFF2A3550), Color(0xFF3A2F45), Color(0xFF203A3A), Color(0xFF45392A), Color(0xFF2E3A2A))

@Composable internal fun ColumnScope.RepositoryStatus(text: String) {
    Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) { Text(text) }
}

/** Icon + label button padding, narrow enough for two-column grid cards. */
internal val IconButtonPaddingCompact = PaddingValues(start = 10.dp, top = 8.dp, end = 12.dp, bottom = 8.dp)

/** Narrow horizontal padding so three row actions fit side by side at 320 dp. */
internal val CompactButtonPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
