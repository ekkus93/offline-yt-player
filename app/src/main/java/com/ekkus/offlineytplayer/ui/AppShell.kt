package com.ekkus.offlineytplayer.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.ekkus.offlineytplayer.coregateway.AppAudioSelectionGateway
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryDetailsGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.DownloadSelectionOptions
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiAudioSelectionGateway
import com.ekkus.offlineytplayer.coregateway.SourceAnalysisState
import com.ekkus.offlineytplayer.coregateway.SourceAnalysisUseCase
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.playback.AudioLanguagePolicy
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.settings.AppSettingsMutation
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import com.ekkus.offlineytplayer.settings.AppearanceSetting
import com.ekkus.offlineytplayer.settings.LibraryLayoutSetting
import com.ekkus.offlineytplayer.settings.ManagedCleanup
import com.ekkus.offlineytplayer.settings.ManagedStorageOperations
import com.ekkus.offlineytplayer.settings.ManagedStorageSummary
import com.ekkus.offlineytplayer.settings.StorageSettingsManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import androidx.annotation.DrawableRes
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import com.ekkus.offlineytplayer.R
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ElevatedCard
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.Surface
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.height
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.IconButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role

internal enum class AppDestination(
    val label: String,
    val accessibilityLabel: String,
    @param:DrawableRes val icon: Int,
    @param:DrawableRes val selectedIcon: Int,
) {
    Library("Library", "Open offline library", R.drawable.ic_video_library, R.drawable.ic_video_library_fill1),
    Downloads("Downloads", "Open downloads", R.drawable.ic_download, R.drawable.ic_download_fill1),
    Add("Add", "Add a video", R.drawable.ic_add_circle, R.drawable.ic_add_circle_fill1),
    Settings("Settings", "Open settings", R.drawable.ic_settings, R.drawable.ic_settings_fill1),
}

@Composable
internal fun OfflineYTPlayerApp(
    initialSharedUrl: String? = null,
    // Changes with every share the activity receives (see MainActivity.onNewIntent).
    shareRequestId: Long = 0L,
    libraryState: LibraryScreenState = LibraryScreenState.Unavailable(
        "Library repository is not connected yet; no empty-library claim is being made.",
    ),
    downloadsState: DownloadsScreenState = DownloadsScreenState.Unavailable(
        "Downloads repository is not connected yet; no empty-queue claim is being made.",
    ),
    downloadControlGateway: AppDownloadControlGateway? = null,
    downloadSchedulerStarting: Boolean = false,
    sourceAnalysisGateway: AppSourceAnalysisGateway? = null,
    sourceGatewayStartupError: String? = null,
    libraryDetailsGatewayProvider: () -> AppLibraryDetailsGateway? = { null },
    libraryMutationGatewayProvider: () -> AppLibraryMutationGateway? = { null },
    libraryRootPath: String? = null,
    onLibraryQueryChanged: (String) -> Unit,
    settingsSnapshot: AppSettingsSnapshot = AppSettingsSnapshot(),
    onUpdateSettings: (AppSettingsMutation.() -> Unit) -> Unit,
    audioSelectionGatewayFactory: (databasePath: String) -> AppAudioSelectionGateway = GeneratedUniffiAudioSelectionGateway::open,
) {
    OfflineYTPlayerTheme(settingsSnapshot.appearance) {
        var destination by rememberSaveable {
            mutableStateOf(if (initialSharedUrl == null) AppDestination.Library else AppDestination.Add)
        }
        // Bottom destinations are real navigation transitions: Android Back must
        // restore the prior destination, including when launched from ACTION_SEND.
        // Store only stable destination names to survive activity recreation.
        var backStack by rememberSaveable {
            mutableStateOf(arrayListOf<String>())
        }
        val destinationStateHolder = rememberSaveableStateHolder()
        var playbackAsset by rememberSaveable(stateSaver = LocalPlaybackAssetSaver) { mutableStateOf<LocalPlaybackAsset?>(null) }
        val audioChoices = rememberAudioChoiceMemory(libraryState, audioSelectionGatewayFactory)
        // The share already shown. Saved, so a recreated activity does not replay it.
        var handledShareRequestId by rememberSaveable { mutableStateOf(shareRequestId) }

        fun navigate(next: AppDestination) {
            if (destination == next) return
            backStack = ArrayList((backStack + destination.name).takeLast(32))
            destination = next
        }

        // A link shared while the app is open closes the player and opens Add for that link;
        // Back returns to where the user was.
        LaunchedEffect(shareRequestId) {
            if (shareRequestId == handledShareRequestId || initialSharedUrl == null) return@LaunchedEffect
            destinationStateHolder.removeState("Add#$handledShareRequestId")
            handledShareRequestId = shareRequestId
            playbackAsset = null
            navigate(AppDestination.Add)
        }

        BackHandler(enabled = playbackAsset != null || backStack.isNotEmpty()) {
            if (playbackAsset != null) {
                playbackAsset = null
            } else {
                val previous = backStack.lastOrNull()
                backStack = ArrayList(backStack.dropLast(1))
                destination = AppDestination.entries.firstOrNull { it.name == previous }
                    ?: AppDestination.Library
            }
        }

        val activePlaybackAsset = playbackAsset
        if (activePlaybackAsset != null) {
            PortraitPlayerScreen(
                activePlaybackAsset,
                settingsSnapshot,
                onUpdateSettings,
                rememberedAudioLanguageId = AudioLanguagePolicy.openingEntry(activePlaybackAsset).id,
                onAudioLanguageSelected = audioChoices.save,
            ) {
                playbackAsset = null
            }
        } else {
            FixedRegionScaffold(destination.label, destination, ::navigate, downloadsAttention = downloadsState.attentionCount()) { padding ->
                // Each share gets its own Add state: the saved state of an earlier link (or of
                // the same link, edited) must not come back when a new share opens Add.
                val stateKey = if (destination == AppDestination.Add) "Add#$handledShareRequestId" else destination.name
                destinationStateHolder.SaveableStateProvider(stateKey) {
                    DestinationContent(
                        destination, padding, initialSharedUrl, libraryState, downloadsState,
                        downloadControlGateway, downloadSchedulerStarting, sourceAnalysisGateway, sourceGatewayStartupError, libraryDetailsGatewayProvider,
                        libraryMutationGatewayProvider, libraryRootPath, onLibraryQueryChanged,
                        settingsSnapshot, onUpdateSettings,
                        { navigate(AppDestination.Add) }, { playbackAsset = audioChoices.opening(it) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class) @Composable internal fun FixedRegionScaffold(title: String, destination: AppDestination, onDestinationSelected: (AppDestination) -> Unit, downloadsAttention: Int = 0, content: @Composable (PaddingValues) -> Unit) { Scaffold(modifier = Modifier.fillMaxSize(), contentWindowInsets = WindowInsets.safeDrawing, topBar = { if (destination == AppDestination.Settings) TopAppBar(title = { Text(title) }) }, bottomBar = { NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) { AppDestination.entries.forEach { item -> NavigationBarItem(selected = destination == item, onClick = { onDestinationSelected(item) }, icon = { DestinationIcon(item, selected = destination == item, attention = if (item == AppDestination.Downloads) downloadsAttention else 0) }, label = { Text(item.label, style = MaterialTheme.typography.labelMedium, fontSize = navLabelFontSize(), fontWeight = if (destination == item) FontWeight.Bold else FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }) } } }, content = content) }

/** Navigation icon; the Downloads destination carries an error badge counting downloads that need attention. */
@Composable private fun DestinationIcon(item: AppDestination, selected: Boolean, attention: Int) {
    val icon = @Composable { Icon(painterResource(if (selected) item.selectedIcon else item.icon), contentDescription = item.accessibilityLabel) }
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

@Composable private fun DestinationContent(destination: AppDestination, padding: PaddingValues, initialSharedUrl: String?, libraryState: LibraryScreenState, downloadsState: DownloadsScreenState, downloadControlGateway: AppDownloadControlGateway?, downloadSchedulerStarting: Boolean, sourceAnalysisGateway: AppSourceAnalysisGateway?, sourceGatewayStartupError: String?, libraryDetailsGatewayProvider: () -> AppLibraryDetailsGateway?, libraryMutationGatewayProvider: () -> AppLibraryMutationGateway?, libraryRootPath: String?, onLibraryQueryChanged: (String) -> Unit, settingsSnapshot: AppSettingsSnapshot, onUpdateSettings: (AppSettingsMutation.() -> Unit) -> Unit, onAdd: () -> Unit, onPlay: (LocalPlaybackAsset) -> Unit) { Box(Modifier.fillMaxSize().padding(padding)) { when (destination) { AppDestination.Library -> LibraryScreen(onAdd, onPlay, libraryState, settingsSnapshot, onUpdateSettings, libraryDetailsGatewayProvider, libraryMutationGatewayProvider, libraryRootPath, onLibraryQueryChanged); AppDestination.Downloads -> DownloadsScreen(downloadsState, downloadControlGateway); AppDestination.Add -> AddScreen(PaddingValues(), initialSharedUrl, sourceAnalysisGateway, sourceGatewayStartupError, downloadControlGateway, settingsSnapshot, downloadSchedulerStarting); AppDestination.Settings -> SettingsScreen(PaddingValues(), settingsSnapshot, onUpdateSettings) } } }

/** labelMedium size, but never larger than 13 dp on screen, so "Downloads" fits a 320 dp bar at large font scales. */
@Composable
private fun navLabelFontSize(): TextUnit {
    val base = MaterialTheme.typography.labelMedium.fontSize
    return with(LocalDensity.current) { minOf(base.toDp().value, 13f).dp.toSp() }
}
