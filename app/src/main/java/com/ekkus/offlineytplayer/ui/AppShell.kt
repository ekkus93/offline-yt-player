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
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryDetailsGateway
import com.ekkus.offlineytplayer.coregateway.AppLibraryMutationGateway
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.DownloadSelectionOptions
import com.ekkus.offlineytplayer.coregateway.SourceAnalysisState
import com.ekkus.offlineytplayer.coregateway.SourceAnalysisUseCase
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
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
internal enum class SettingsSection(val label: String) { Downloads("Downloads"), Playback("Playback"), Storage("Storage"), Appearance("Appearance"), About("About") }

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
        var playbackAsset by remember { mutableStateOf<LocalPlaybackAsset?>(null) }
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
            PortraitPlayerScreen(activePlaybackAsset, settingsSnapshot, onUpdateSettings) {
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
                        { navigate(AppDestination.Add) }, { playbackAsset = it },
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
@Composable
private fun SettingsScreen(
    padding: PaddingValues,
    settings: AppSettingsSnapshot,
    onUpdateSettings: (AppSettingsMutation.() -> Unit) -> Unit,
) {
    var section by rememberSaveable { mutableStateOf<SettingsSection?>(null) }
    BackHandler(enabled = section != null) { section = null }
    if (section == null) {
        SettingsHub(padding) { section = it }
    } else {
        SettingsPage(padding, section!!, settings, onUpdateSettings) { section = null }
    }
}
@Composable
internal fun SettingsHub(padding: PaddingValues, onOpen: (SettingsSection) -> Unit) {
    // At large font scales the category summaries and intro are dropped so all five
    // categories stay reachable without scrolling on the compact portrait profile.
    val compact = LocalDensity.current.fontScale > SettingsHubCompactFontScale
    Column(
        Modifier.fillMaxSize().padding(padding).padding(MidnightTransit.ScreenSpacing).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
    ) {
        if (!compact) {
            Text(
                "Tune downloads, playback, storage and appearance.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ActionListGroup {
            SettingsSection.entries.forEachIndexed { index, section ->
                if (index > 0) ActionListDivider(startInset = 72.dp)
                ActionListRow(
                    section.label,
                    settingsSectionIcon(section),
                    supporting = settingsSectionSummary(section).takeUnless { compact },
                    emphasizedIcon = true,
                ) { onOpen(section) }
            }
        }
    }
}

private const val SettingsHubCompactFontScale = 1.15f

@DrawableRes
private fun settingsSectionIcon(section: SettingsSection): Int = when (section) {
    SettingsSection.Downloads -> R.drawable.ic_download
    SettingsSection.Playback -> R.drawable.ic_play_circle
    SettingsSection.Storage -> R.drawable.ic_hard_drive
    SettingsSection.Appearance -> R.drawable.ic_palette
    SettingsSection.About -> R.drawable.ic_info
}

internal fun settingsSectionSummary(section: SettingsSection): String = when (section) {
    SettingsSection.Downloads -> "Network, quality and concurrency"
    SettingsSection.Playback -> "Speed and resume position"
    SettingsSection.Storage -> "Space used and cleanup"
    SettingsSection.Appearance -> "Theme and library layout"
    SettingsSection.About -> "Version and licences"
}
@Composable internal fun SettingsPage(padding: PaddingValues, section: SettingsSection, settings: AppSettingsSnapshot, onUpdateSettings: (AppSettingsMutation.() -> Unit) -> Unit, onBack: () -> Unit) { Column(Modifier.fillMaxSize().padding(padding).padding(MidnightTransit.ScreenSpacing).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing)) { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { FilledTonalButton(onClick = onBack, modifier = Modifier.sizeIn(minHeight = MidnightTransit.MinimumTouchTarget), contentPadding = IconButtonPadding) { Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Back") }; Text(section.label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold) }; when (section) { SettingsSection.Downloads -> ActionListGroup {
                ActionListRow("Default quality: ${settings.defaultQuality}", R.drawable.ic_tune) { onUpdateSettings { defaultQuality = if (settings.defaultQuality == "Best compatible") "Audio only" else "Best compatible" } }
                ActionListDivider()
                ActionListToggleRow("Wi-Fi only", R.drawable.ic_wifi, settings.wifiOnlyDownloads) { checked -> onUpdateSettings { wifiOnlyDownloads = checked } }
                ActionListDivider()
                ActionListRow("Concurrent downloads: ${settings.maxConcurrentDownloads}", R.drawable.ic_download) { onUpdateSettings { maxConcurrentDownloads = if (settings.maxConcurrentDownloads >= 4) 1 else settings.maxConcurrentDownloads + 1 } }
                ActionListDivider()
                ActionListRow("Subtitles: ${settings.subtitleDefault}", R.drawable.ic_subtitles) { onUpdateSettings { subtitleDefault = if (settings.subtitleDefault == "Preferred language") "None" else "Preferred language" } }
                ActionListDivider()
                ActionListValueRow("Retry", "Automatic runtime policy", R.drawable.ic_refresh)
            }; SettingsSection.Playback -> ActionListGroup {
                ActionListToggleRow("Remember position", R.drawable.ic_play_circle, settings.rememberPlaybackPosition) { checked -> onUpdateSettings { rememberPlaybackPosition = checked } }
                ActionListDivider()
                ActionListRow("Default speed: ${settings.playbackSpeed}×", R.drawable.ic_speed) { onUpdateSettings { playbackSpeed = DisplayFormat.nextSpeed(settings.playbackSpeed) } }
            }; SettingsSection.Storage -> StorageSettingsPage(); SettingsSection.Appearance -> ActionListGroup {
                ActionListRow("Theme: ${settings.appearance.name}", R.drawable.ic_palette) { onUpdateSettings { appearance = nextAppearanceSetting(settings.appearance) } }
                ActionListDivider()
                ActionListRow("Library layout: ${settings.libraryLayout.name}", R.drawable.ic_grid_view) { onUpdateSettings { libraryLayout = if (settings.libraryLayout == LibraryLayoutSetting.List) LibraryLayoutSetting.Grid else LibraryLayoutSetting.List } }
            }; SettingsSection.About -> AboutSettingsPage() } } }
@Composable
internal fun StorageSettingsPage(operations: ManagedStorageOperations? = null) {
    val context = LocalContext.current
    val manager = remember(context) { StorageSettingsManager.open(context) }
    val storage = operations ?: manager
    val scope = rememberCoroutineScope()
    var summary by remember(storage) { mutableStateOf<ManagedStorageSummary?>(null) }
    var loading by remember(storage) { mutableStateOf(true) }
    var scanAttempt by remember(storage) { mutableStateOf(0) }
    var busy by remember(storage) { mutableStateOf(false) }
    var pendingCleanup by remember(storage) { mutableStateOf<ManagedCleanup?>(null) }
    var cleanupError by remember(storage) { mutableStateOf<String?>(null) }

    LaunchedEffect(storage, scanAttempt) {
        loading = true
        try {
            summary = withContext(Dispatchers.IO) { storage.summarize() }
            cleanupError = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            summary = null
            cleanupError = "Storage details unavailable."
        } finally {
            loading = false
        }
    }

    if (loading) {
        Text("Loading storage…")
    } else {
        summary?.let { current ->
            ActionListGroup {
                ActionListStatRow("Managed media", DisplayFormat.bytes(current.mediaBytes))
                ActionListDivider(startInset = 16.dp)
                ActionListStatRow("Database", DisplayFormat.bytes(current.databaseBytes))
                ActionListDivider(startInset = 16.dp)
                ActionListStatRow("Incomplete", DisplayFormat.bytes(current.partialBytes))
                ActionListDivider(startInset = 16.dp)
                ActionListStatRow("Cache", DisplayFormat.bytes(current.cacheBytes))
                ActionListDivider(startInset = 16.dp)
                ActionListStatRow("Free", DisplayFormat.bytes(current.freeBytes))
            }
        }
    }
    if (!loading && summary == null && !busy) {
        OutlinedButton(
            onClick = { scanAttempt += 1 },
            modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
        ) { Text("Retry storage scan") }
    }
    if (busy) Text("Cleaning storage…")

    val pending = pendingCleanup
    val canAct = !busy && !loading && summary != null
    if (pending == null) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
        ) {
            OutlinedButton(
                onClick = { pendingCleanup = ManagedCleanup.Cache },
                enabled = canAct,
                modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                contentPadding = StorageButtonPadding,
            ) { Text("Clear cache", maxLines = 1) }
            OutlinedButton(
                onClick = { pendingCleanup = ManagedCleanup.Incomplete },
                enabled = canAct,
                modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                contentPadding = StorageButtonPadding,
            ) { Text("Clean incomplete", maxLines = 1) }
        }
    } else {
        Text(
            "Confirm destructive cleanup of " +
                if (pending == ManagedCleanup.Cache) "cache files?" else "incomplete transfer files?",
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
        ) {
            OutlinedButton(
                onClick = { if (!busy) pendingCleanup = null },
                enabled = !busy,
                modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
            ) { Text("Cancel") }
            Button(
                onClick = {
                    if (!canAct) return@Button
                    busy = true
                    cleanupError = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { storage.cleanup(pending) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            cleanupError = "Cleanup failed; some files may remain."
                        }
                        try {
                            summary = withContext(Dispatchers.IO) { storage.summarize() }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            summary = null
                            if (cleanupError == null) cleanupError = "Storage details unavailable."
                        } finally {
                            busy = false
                            pendingCleanup = null
                        }
                    }
                },
                enabled = canAct,
                modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
            ) { Text("Confirm") }
        }
    }
    cleanupError?.let { Text(it) }
}
@Composable private fun SettingValue(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Text(
            value,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
        )
    }
}
internal fun nextAppearanceSetting(current: AppearanceSetting): AppearanceSetting = when (current) { AppearanceSetting.System -> AppearanceSetting.Light; AppearanceSetting.Light -> AppearanceSetting.Dark; AppearanceSetting.Dark -> AppearanceSetting.System }

/** Material 3 icon-button padding, narrowed so two icon buttons fit side by side at 320 dp. */
private val IconButtonPadding = PaddingValues(start = 12.dp, top = 8.dp, end = 16.dp, bottom = 8.dp)
private val TrailingIconButtonPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 12.dp, bottom = 8.dp)
private val AddFieldRadius = 16.dp
private val SetupCardRadius = 28.dp
private val SetupThumbnailMaxHeight = 186.dp
/** Smallest thumbnail worth drawing; below this the card drops it for the inline badge. */
private val SetupThumbnailMinHeight = 110.dp
private const val SetupVisibleQualityChoices = 4
private const val HowItWorksMaxFontScale = 1.15f
/** Label + spacing + 44 dp step circle + label, with a little slack. */
private val HowItWorksMinHeight = 108.dp
/** Narrow padding so "Clean incomplete" stays on one line beside "Clear cache" at 320 dp. */
private val StorageButtonPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)

/**
 * Empty-state guide for the Add screen: three steps, centred in the leftover height.
 * It is guidance only, so it is omitted rather than clipped when the leftover height
 * (status bar, wrapped help text, font scale) cannot hold all of it.
 */
@Composable
private fun AddHowItWorks(modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        if (maxHeight >= HowItWorksMinHeight) AddHowItWorksContent()
    }
}

@Composable
private fun AddHowItWorksContent() {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("How it works", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            AddHowItWorksStep(R.drawable.ic_link, "Copy a link")
            AddHowItWorksStep(R.drawable.ic_tune, "Pick quality")
            AddHowItWorksStep(R.drawable.ic_video_library, "Watch offline")
        }
    }
}

@Composable
private fun AddHowItWorksStep(@DrawableRes icon: Int, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(icon),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AddScreen(
    padding: PaddingValues,
    initialSharedUrl: String?,
    sourceGateway: AppSourceAnalysisGateway?,
    sourceGatewayStartupError: String?,
    downloadControlGateway: AppDownloadControlGateway?,
    settings: AppSettingsSnapshot,
    downloadSchedulerStarting: Boolean = false,
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val sourceAnalysisUseCase = remember(sourceGateway) { sourceGateway?.let(::SourceAnalysisUseCase) }
    var url by rememberSaveable(initialSharedUrl) { mutableStateOf(initialSharedUrl.orEmpty()) }
    var setup by rememberSaveable(initialSharedUrl) { mutableStateOf<DownloadSetupState?>(null) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var analyzing by remember { mutableStateOf(false) }
    // A Download tap made before startup published the scheduler; run it once it arrives.
    // Saved, so leaving Add (or recreating the activity) does not drop the tap.
    var awaitingScheduler by rememberSaveable { mutableStateOf<DownloadSetupState?>(null) }
    var scheduling by remember { mutableStateOf(awaitingScheduler != null) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var statusIsError by rememberSaveable { mutableStateOf(false) }
    var analysisJob by remember { mutableStateOf<Job?>(null) }

    fun cancelSupersededAnalysis() {
        sourceAnalysisUseCase?.cancelActive()
        analysisJob?.cancel()
        analysisJob = null
        analyzing = false
    }

    DisposableEffect(sourceAnalysisUseCase) {
        onDispose {
            sourceAnalysisUseCase?.cancelActive()
            analysisJob?.cancel()
        }
    }

    if (advanced) {
        val activeSetup = setup
        if (activeSetup != null) {
            AdvancedDownloadOptions(
                padding,
                activeSetup,
                { appliedSetup ->
                    setup = appliedSetup
                    advanced = false
                    status = "Download options applied."
                    statusIsError = false
                },
            ) { advanced = false }
            return
        }
    }

    Column(
        Modifier.fillMaxSize().padding(padding).padding(MidnightTransit.ScreenSpacing),
        verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
    ) {
        // ADR 0005: the subtitle, settings pill and how-it-works guide only decorate an
        // empty Add screen. Once a video is analyzed they would starve the setup card (and
        // its fixed Download action) of height on the compact portrait profile.
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "Add a video",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "Paste a link, pick a quality, watch offline.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (sourceGateway == null && sourceGatewayStartupError != null) {
            Text(sourceGatewayStartupError, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        val errorStatus = status?.takeIf { statusIsError }
        val supportingText: (@Composable () -> Unit)? = when {
            errorStatus != null -> {
                {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(painterResource(R.drawable.ic_error), contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(errorStatus)
                    }
                }
            }
            setup == null -> {
                { Text("Supports YouTube video links and direct links to .mp4, .m4v, .webm, .m4a or .mp3 files. Playlists and channel pages are not supported.") }
            }
            else -> null
        }
        OutlinedTextField(
            value = url,
            onValueChange = {
                url = it
                cancelSupersededAnalysis()
                setup = null
                status = null
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Video URL") },
            leadingIcon = { Icon(painterResource(R.drawable.ic_link), contentDescription = null) },
            trailingIcon = if (url.isNotEmpty()) {
                {
                    IconButton(
                        onClick = {
                            url = ""
                            cancelSupersededAnalysis()
                            setup = null
                            status = null
                        },
                        enabled = !scheduling,
                    ) {
                        Icon(painterResource(R.drawable.ic_close), contentDescription = "Clear link")
                    }
                }
            } else {
                null
            },
            supportingText = supportingText,
            isError = errorStatus != null,
            singleLine = true,
            shape = RoundedCornerShape(AddFieldRadius),
            enabled = !scheduling,
        )
        if (setup == null) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
            ) {
                FilledTonalButton(
                    onClick = {
                        val pasted = AddWorkflowPolicy.boundedClipboardText(clipboard.getText()?.text)
                        val acceptedText = pasted.acceptedText
                        if (acceptedText == null) {
                            status = pasted.statusMessage
                            statusIsError = true
                        } else {
                            cancelSupersededAnalysis()
                            url = acceptedText
                            setup = null
                            status = pasted.statusMessage
                            statusIsError = false
                        }
                    },
                    enabled = !scheduling,
                    modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                    contentPadding = IconButtonPadding,
                ) {
                    Icon(painterResource(R.drawable.ic_content_paste), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Paste")
                }
                Button(
                    onClick = {
                        val useCase = sourceAnalysisUseCase
                        if (useCase == null) {
                            status = sourceGatewayStartupError ?: "Video source resolver is not ready. Try reopening the app."
                            statusIsError = true
                            return@Button
                        }
                        cancelSupersededAnalysis()
                        val started = useCase.begin(url)
                        if (started !is SourceAnalysisState.Loading) {
                            status = sourceAnalysisStatusMessage(started)
                            statusIsError = true
                            setup = null
                            return@Button
                        }
                        analyzing = true
                        setup = null
                        status = "Resolving source…"
                        statusIsError = false
                        analysisJob = scope.launch {
                            val resolved = withContext(Dispatchers.IO) {
                                useCase.analyzeBlocking(started.ticket)
                            }
                            if (resolved is SourceAnalysisState.Superseded) return@launch
                            analyzing = false
                            analysisJob = null
                            if (resolved !is SourceAnalysisState.Resolved) {
                                status = sourceAnalysisStatusMessage(resolved)
                                statusIsError = true
                                return@launch
                            }
                            val analysis = resolved.analysis
                            val qualityLabels = AddWorkflowPolicy.qualityLabels(
                                analysis.qualityOptions.map { it.label },
                                analysis.qualityLabel,
                            )
                            val preferredQualityLabel = AddWorkflowPolicy.preferredQualityLabel(
                                qualityLabels,
                                settings.defaultQuality,
                                analysis.qualityLabel,
                            )
                            val keyedQuality = qualityLabels.zip(analysis.qualityOptions)
                            val qualityChoiceIdsByLabel =
                                keyedQuality.associate { (label, option) -> label to option.choiceId }
                            val qualityEstimatedBytesByLabel =
                                keyedQuality.associate { (label, option) -> label to option.estimatedBytes }
                            val qualitySeparateAudioByLabel =
                                keyedQuality.associate { (label, option) -> label to option.separateAudio }
                            val subtitleLabels = AddWorkflowPolicy.selectionKeys(
                                analysis.subtitleOptions.map { option ->
                                    sourceSubtitleLabel(option.label, option.language, option.autoGenerated)
                                },
                            )
                            val subtitleTrackIdsByLabel =
                                subtitleLabels.zip(analysis.subtitleOptions).associate { (label, option) ->
                                    label to option.trackId
                                }
                            val audioLabels =
                                AddWorkflowPolicy.selectionKeys(analysis.audioOptions.map { it.label })
                            val audioFormatIdsByLabel =
                                audioLabels.zip(analysis.audioOptions).associate { (label, option) ->
                                    label to option.formatId
                                }
                            val preferredSubtitleTrackId =
                                if (settings.subtitleDefault == "None") null
                                else analysis.subtitleOptions.firstOrNull { !it.autoGenerated }?.trackId
                                    ?: analysis.subtitleOptions.firstOrNull()?.trackId
                            setup = DownloadSetupState(
                                sourceUrl = analysis.sourceUrl,
                                title = analysis.title,
                                durationLabel = analysis.durationMs?.let(DisplayFormat::duration)
                                    ?: UnknownDurationLabel,
                                qualityLabel = preferredQualityLabel,
                                estimatedSizeLabel = qualityEstimatedBytesByLabel[preferredQualityLabel]
                                    ?.let(DisplayFormat::setupBytes) ?: "Size unavailable",
                                // A resolver with no executable quality/format choice
                                // must not expose an enabled action that only fails on enqueue.
                                readyForDownload = !qualityChoiceIdsByLabel[preferredQualityLabel].isNullOrBlank(),
                                thumbnailUrl = analysis.thumbnailUrl,
                                sourceProvider = analysis.sourceProvider,
                                sourceMediaId = analysis.sourceMediaId,
                                qualityOptions = qualityLabels,
                                subtitleOptions = subtitleTrackIdsByLabel.keys.toList(),
                                audioOptions = audioFormatIdsByLabel.keys.toList(),
                                containerOptions = analysis.containerOptions,
                                qualityChoiceIdsByLabel = qualityChoiceIdsByLabel,
                                qualityEstimatedBytesByLabel = qualityEstimatedBytesByLabel,
                                qualitySeparateAudioByLabel = qualitySeparateAudioByLabel,
                                subtitleTrackIdsByLabel = subtitleTrackIdsByLabel,
                                audioFormatIdsByLabel = audioFormatIdsByLabel,
                                selectedQualityChoiceId = qualityChoiceIdsByLabel[preferredQualityLabel],
                                selectedSubtitleTrackId = preferredSubtitleTrackId,
                                selectedAudioFormatId = null,
                            )
                            status = null
                        }
                    },
                    enabled = AddWorkflowPolicy.canAnalyze(url, analyzing, scheduling),
                    modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                    contentPadding = TrailingIconButtonPadding,
                ) {
                    if (analyzing) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                        Spacer(Modifier.width(8.dp))
                        Text("Analyzing…")
                    } else {
                        Text("Analyze")
                        Spacer(Modifier.width(8.dp))
                        Icon(painterResource(R.drawable.ic_arrow_forward), contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        if (setup == null) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_wifi),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        "Settings: ${AddWorkflowPolicy.downloadSettingsSummary(settings.wifiOnlyDownloads, settings.maxConcurrentDownloads)}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }
        status?.takeUnless { statusIsError }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (setup == null && LocalDensity.current.fontScale <= HowItWorksMaxFontScale) {
            AddHowItWorks(Modifier.weight(1f))
        }
        fun startDownload(gateway: AppDownloadControlGateway, setupState: DownloadSetupState) {
            scheduling = true
            statusIsError = false
            status =
                "Scheduling ${AddWorkflowPolicy.displayLabel(setupState.qualityLabel)} download with ${AddWorkflowPolicy.downloadSettingsSummary(settings.wifiOnlyDownloads, settings.maxConcurrentDownloads)}…"
            val jobId = setupState.sourceUrl
            scope.launch {
                val result = try {
                    withContext(Dispatchers.IO) {
                        gateway.enqueue(
                            jobId,
                            DownloadSelectionOptions(
                                qualityChoiceId = setupState.selectedQualityChoiceId,
                                subtitleTrackId = setupState.selectedSubtitleTrackId,
                                audioFormatId = setupState.selectedAudioFormatId,
                            ),
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    scheduling = false
                    status = AddWorkflowPolicy.SchedulerUnavailableMessage
                    statusIsError = true
                    return@launch
                }
                scheduling = false
                result.error?.let {
                    val notice = AddWorkflowPolicy.existingDownloadNotice(it.message)
                    status = notice?.message ?: SourceMetadataPolicy.diagnostic(it.message)
                    statusIsError = notice?.isError ?: true
                    return@launch
                }
                statusIsError = result.value != true
                status = if (result.value == true) {
                    "Download scheduled for ${AddWorkflowPolicy.displayLabel(setupState.qualityLabel)} with ${AddWorkflowPolicy.downloadSettingsSummary(settings.wifiOnlyDownloads, settings.maxConcurrentDownloads)}."
                } else {
                    "Download was not queued."
                }
            }
        }
        LaunchedEffect(awaitingScheduler, downloadControlGateway, downloadSchedulerStarting) {
            val pending = awaitingScheduler ?: return@LaunchedEffect
            when (AddWorkflowPolicy.schedulerAvailability(downloadControlGateway != null, downloadSchedulerStarting)) {
                DownloadSchedulerAvailability.Starting -> Unit
                DownloadSchedulerAvailability.Ready -> {
                    awaitingScheduler = null
                    scheduling = false
                    startDownload(downloadControlGateway!!, pending)
                }
                DownloadSchedulerAvailability.Unavailable -> {
                    awaitingScheduler = null
                    scheduling = false
                    status = AddWorkflowPolicy.SchedulerUnavailableMessage
                    statusIsError = true
                }
            }
        }
        setup?.let { setupState ->
            DownloadSetupPreview(
                setupState,
                settings,
                { setup = it },
                { advanced = true },
                scheduling,
            ) {
                if (scheduling) return@DownloadSetupPreview
                val gateway = downloadControlGateway
                when (AddWorkflowPolicy.schedulerAvailability(gateway != null, downloadSchedulerStarting)) {
                    DownloadSchedulerAvailability.Ready -> startDownload(gateway!!, setupState)
                    DownloadSchedulerAvailability.Starting -> {
                        awaitingScheduler = setupState
                        scheduling = true
                        statusIsError = false
                        status = AddWorkflowPolicy.SchedulerStartingMessage
                    }
                    DownloadSchedulerAvailability.Unavailable -> {
                        status = AddWorkflowPolicy.SchedulerUnavailableMessage
                        statusIsError = true
                    }
                }
            }
        }
    }
}

internal fun sourceAnalysisStatusMessage(state: SourceAnalysisState): String = when (state) {
    SourceAnalysisState.Idle -> "Source resolver is idle."
    is SourceAnalysisState.Loading -> "Resolving source…"
    is SourceAnalysisState.Resolved -> ""
    is SourceAnalysisState.Unsupported -> state.message
    is SourceAnalysisState.NetworkFailure -> state.error.message
    is SourceAnalysisState.SourceChanged -> state.error.message
    is SourceAnalysisState.Failed -> state.error.message
    is SourceAnalysisState.Superseded -> "Source analysis was superseded."
}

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

/** At most [SetupVisibleQualityChoices] quality choices fit a 320 dp segmented row; the rest live on the options page. */
internal fun visibleQualityChoices(options: List<String>, selected: String): List<String> {
    if (options.size <= SetupVisibleQualityChoices) return options
    val head = options.take(SetupVisibleQualityChoices)
    return if (selected in head || selected !in options) head else head.dropLast(1) + selected
}

@Composable
private fun ColumnScope.DownloadSetupPreview(
    setup: DownloadSetupState,
    settings: AppSettingsSnapshot,
    onSetupChange: (DownloadSetupState) -> Unit,
    onOptions: () -> Unit,
    isScheduling: Boolean,
    onDownload: () -> Unit,
) {
    // ADR 0005: the card is the only flexible region; the size line and Download stay fixed.
    Box(Modifier.fillMaxWidth().weight(1f)) {
        SetupPreviewCard(setup, onSetupChange, onOptions, isScheduling)
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (setup.estimatedSizeLabel == "Size unavailable") setup.estimatedSizeLabel else "About ${setup.estimatedSizeLabel}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            AddWorkflowPolicy.downloadSettingsSummary(settings.wifiOnlyDownloads, settings.maxConcurrentDownloads),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    Button(
        onClick = onDownload,
        enabled = !isScheduling && setup.readyForDownload && !setup.selectedQualityChoiceId.isNullOrBlank(),
        modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 56.dp),
    ) {
        Icon(painterResource(R.drawable.ic_download), contentDescription = null, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Text("Download", style = MaterialTheme.typography.titleMedium)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SetupPreviewCard(
    setup: DownloadSetupState,
    onSetupChange: (DownloadSetupState) -> Unit,
    onOptions: () -> Unit,
    isScheduling: Boolean,
    modifier: Modifier = Modifier,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // ADR 0005: measured, not estimated. The details render in full unless they really do not
        // fit the height this card is given; only then do they switch (once) to the compact form.
        // The thumbnail only takes height that is left over, and only when that is enough to read.
        var compact by remember(maxHeight, fontScale, setup.title, setup.subtitleOptions.isEmpty()) { mutableStateOf(false) }
        // Whether the last measure pass fitted the thumbnail: the readiness badge then sits on it.
        var thumbnailShown by remember(maxHeight, fontScale, setup.title, setup.subtitleOptions.isEmpty()) { mutableStateOf(false) }
        Surface(
            shape = RoundedCornerShape(SetupCardRadius),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Layout(
                content = {
                    if (!compact) {
                        Box(Modifier.layoutId(SetupCardThumbnailId)) {
                            SetupThumbnail(setup.thumbnailUrl, Modifier.fillMaxSize())
                            if (thumbnailShown && setup.readyForDownload) {
                                ReadyToDownloadBadge(Modifier.align(Alignment.TopStart).padding(10.dp))
                            }
                            // An unknown length is already stated under the title; don't repeat it on the picture.
                            if (setup.durationLabel != UnknownDurationLabel) {
                                DurationBadge(setup.durationLabel, Modifier.align(Alignment.BottomEnd).padding(10.dp))
                            }
                        }
                    }
                    Column(Modifier.layoutId(SetupCardDetailsId).padding(16.dp)) {
                        SetupCardDetails(setup, compact, inlineBadge = !thumbnailShown, onSetupChange, onOptions, isScheduling)
                    }
                },
            ) { measurables, constraints ->
                val width = constraints.maxWidth
                val details = measurables.first { it.layoutId == SetupCardDetailsId }
                    .measure(Constraints(minWidth = width, maxWidth = width))
                if (!compact && details.height > constraints.maxHeight) compact = true
                val room = constraints.maxHeight - details.height
                val thumbnailCap = minOf(SetupThumbnailMaxHeight.roundToPx(), width * 9 / 16)
                val thumbnail = measurables.firstOrNull { it.layoutId == SetupCardThumbnailId }
                    ?.takeIf { room >= SetupThumbnailMinHeight.roundToPx() }
                    ?.measure(Constraints.fixed(width, minOf(room, thumbnailCap)))
                val thumbnailHeight = thumbnail?.height ?: 0
                if ((thumbnail != null) != thumbnailShown) thumbnailShown = thumbnail != null
                layout(width, minOf(thumbnailHeight + details.height, constraints.maxHeight)) {
                    thumbnail?.place(0, 0)
                    details.place(0, thumbnailHeight)
                }
            }
        }
    }
}

private const val SetupCardThumbnailId = "setup-thumbnail"
private const val SetupCardDetailsId = "setup-details"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.SetupCardDetails(
    setup: DownloadSetupState,
    compact: Boolean,
    inlineBadge: Boolean,
    onSetupChange: (DownloadSetupState) -> Unit,
    onOptions: () -> Unit,
    isScheduling: Boolean,
) {
    if (!compact && inlineBadge && setup.readyForDownload) {
        ReadyToDownloadBadge(Modifier.padding(bottom = 8.dp))
    }
    Text(
        SourceMetadataPolicy.title(SourceMetadataPolicy.diagnostic(setup.title)),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        maxLines = if (compact) 1 else 2,
        overflow = TextOverflow.Ellipsis,
    )
    if (!compact) {
        Text(
            listOfNotNull(setupProviderLabel(setup.sourceProvider), setup.durationLabel).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // On compact screens the readiness badge takes the section label's place in
        // this row, which the Options button already makes touch-target tall.
        if (compact && setup.readyForDownload) {
            ReadyToDownloadBadge()
        } else {
            Text(
                "QUALITY",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.4.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(
            onClick = onOptions,
            enabled = !isScheduling,
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) {
            Icon(painterResource(R.drawable.ic_tune), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Options")
        }
    }
    val choices = visibleQualityChoices(setup.qualityOptions, setup.qualityLabel)
    // On narrow phones four segments leave no room for "1080p" beside the check mark: the
    // check is dropped (the fill still marks the selection) and the padding tightened.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val segmentWidth = maxWidth / choices.size.coerceAtLeast(1)
        val showCheck = segmentWidth >= 80.dp
        val segmentPadding = if (segmentWidth >= 72.dp) SegmentedButtonDefaults.ContentPadding else PaddingValues(horizontal = 4.dp)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            choices.forEachIndexed { index, quality ->
                SegmentedButton(
                    selected = quality == setup.qualityLabel,
                    onClick = {
                        onSetupChange(
                            setupWithQuality(setup, quality).copy(
                                selectedAudioFormatId = if (setup.qualitySeparateAudioByLabel[quality] == true) {
                                    setup.selectedAudioFormatId
                                } else {
                                    null
                                },
                            ),
                        )
                    },
                    shape = SegmentedButtonDefaults.itemShape(index, choices.size),
                    enabled = !isScheduling,
                    modifier = Modifier.sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                    contentPadding = segmentPadding,
                    icon = { if (showCheck) SegmentedButtonDefaults.Icon(quality == setup.qualityLabel) },
                    label = {
                        val full = AddWorkflowPolicy.displayLabel(quality)
                        val short = if (full.equals("Audio only", ignoreCase = true)) "Audio" else full
                        Text(
                            short,
                            modifier = if (short != full) Modifier.semantics { contentDescription = full } else Modifier,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }
    }
    if (setup.subtitleOptions.isNotEmpty()) {
        val selectedLabel = setup.subtitleTrackIdsByLabel.entries
            .firstOrNull { it.value == setup.selectedSubtitleTrackId }?.key
        val subtitlesOn = setup.selectedSubtitleTrackId != null
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_subtitles),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(Modifier.weight(1f)) {
                Text("Subtitles", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    selectedLabel?.let(AddWorkflowPolicy::displayLabel)
                        ?: if (subtitlesOn) "On" else "Off",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(
                checked = subtitlesOn,
                onCheckedChange = { on ->
                    val trackId = if (on) {
                        setup.subtitleTrackIdsByLabel[setup.subtitleOptions.first()]
                    } else {
                        null
                    }
                    onSetupChange(setup.copy(selectedSubtitleTrackId = trackId))
                },
                enabled = !isScheduling,
            )
        }
    }
}

@Composable
private fun ReadyToDownloadBadge(modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = modifier,
    ) {
        Row(
            Modifier.padding(start = 8.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(14.dp))
            Text("Ready to download", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun DurationBadge(label: String, modifier: Modifier = Modifier) {
    Text(
        label,
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = Color.White,
    )
}
@Composable
private fun AdvancedDownloadOptions(
    padding: PaddingValues,
    setup: DownloadSetupState,
    onApply: (DownloadSetupState) -> Unit,
    onBack: () -> Unit,
) {
    var edited by remember(setup) { mutableStateOf(setup) }
    val requiresSeparateAudio = edited.qualitySeparateAudioByLabel[edited.qualityLabel] == true
    // ADR 0005: the header (Back) and the primary Apply action stay fixed;
    // only the provider-reported choice list, which can be arbitrarily long,
    // scrolls in the bounded region between them.
    Column(
        Modifier.fillMaxSize().padding(padding).padding(MidnightTransit.ScreenSpacing),
        verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Download options")
            OutlinedButton(
                onClick = onBack,
                modifier = Modifier.sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
            ) { Text("Back") }
        }
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
        ) {
            SettingValue("Quality choices", AddWorkflowPolicy.displaySummary(edited.qualityOptions, edited.qualityLabel))
            edited.qualityOptions.forEach { quality ->
                OutlinedButton(
                    onClick = {
                        edited = setupWithQuality(edited, quality).copy(
                            selectedAudioFormatId = if (edited.qualitySeparateAudioByLabel[quality] == true) {
                                edited.selectedAudioFormatId
                            } else {
                                null
                            },
                        )
                    },
                    modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                ) { Text("Select ${AddWorkflowPolicy.displayLabel(quality)}") }
            }

            SettingValue(
                "Audio choices",
                if (requiresSeparateAudio) {
                    AddWorkflowPolicy.displaySummary(edited.audioOptions, "Automatic compatible audio")
                } else {
                    "Embedded in selected format"
                },
            )
            if (requiresSeparateAudio && edited.audioOptions.size > 1) {
                OutlinedButton(
                    onClick = { edited = edited.copy(selectedAudioFormatId = null) },
                    modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                ) { Text("Select automatic audio") }
                edited.audioOptions.forEach { label ->
                    OutlinedButton(
                        onClick = {
                            edited = edited.copy(
                                selectedAudioFormatId = edited.audioFormatIdsByLabel[label],
                            )
                        },
                        modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                    ) { Text("Select ${AddWorkflowPolicy.displayLabel(label)}") }
                }
            }

            SettingValue(
                "Subtitle tracks",
                AddWorkflowPolicy.displaySummary(edited.subtitleOptions, "None reported by source"),
            )
            OutlinedButton(
                onClick = { edited = edited.copy(selectedSubtitleTrackId = null) },
                modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
            ) { Text("Select no subtitles") }
            edited.subtitleOptions.forEach { label ->
                OutlinedButton(
                    onClick = {
                        edited = edited.copy(
                            selectedSubtitleTrackId = edited.subtitleTrackIdsByLabel[label],
                        )
                    },
                    modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                ) { Text("Select ${AddWorkflowPolicy.displayLabel(label)}") }
            }

            SettingValue(
                "Container paths",
                AddWorkflowPolicy.displaySummary(edited.containerOptions, "No compatible container"),
            )
            Text("Container follows the selected source quality; conversion and mux-only paths are not offered.")
            val sourceIdentity = listOfNotNull(edited.sourceProvider, edited.sourceMediaId)
                .takeIf { it.isNotEmpty() }
                ?.joinToString(" / ")
            Text(
                "Source: ${SourceMetadataPolicy.diagnostic(sourceIdentity ?: edited.sourceUrl)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Canonical URL: ${SourceMetadataPolicy.diagnostic(edited.sourceUrl)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Button(
            onClick = { onApply(edited) },
            modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
        ) { Text("Apply options") }
    }
}
/**
 * Fills its parent with the real setup thumbnail when one decodes, otherwise a tinted
 * gradient placeholder (the tint is decorative, so it is the one hard-coded colour here).
 */
@Composable
private fun SetupThumbnail(thumbnailUrl: String?, modifier: Modifier = Modifier) {
    val accepted = SetupThumbnailPolicy.acceptedUrl(thumbnailUrl)
    val bitmap by produceState<android.graphics.Bitmap?>(null, accepted) {
        value = if (accepted == null) null else withContext(Dispatchers.IO) {
            loadBoundedSetupThumbnail(accepted)
        }
    }
    val loaded = bitmap
    if (loaded == null) {
        BoxWithConstraints(
            modifier.background(SetupPlaceholderBase).semantics { contentDescription = "Preview unavailable" },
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
            bitmap = loaded.asImageBitmap(),
            contentDescription = "Video thumbnail",
            modifier = modifier,
            contentScale = ContentScale.Crop,
        )
    }
}

private val SetupPlaceholderBase = Color(0xFF2A3550)
private val SetupPlaceholderGlowA = Color(0xFF5B76B5)
private val SetupPlaceholderGlowB = Color(0xFF276F68)

private fun loadBoundedSetupThumbnail(url: String): android.graphics.Bitmap? = runCatching {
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
    estimatedSizeLabel = setup.qualityEstimatedBytesByLabel[qualityLabel]?.let(DisplayFormat::setupBytes) ?: "Size unavailable",
    selectedQualityChoiceId = AddWorkflowPolicy.selectedQuality(setup.qualityChoiceIdsByLabel, qualityLabel).choiceId,
    readyForDownload = AddWorkflowPolicy.selectedQuality(setup.qualityChoiceIdsByLabel, qualityLabel).readyForDownload,
)

/** labelMedium size, but never larger than 13 dp on screen, so "Downloads" fits a 320 dp bar at large font scales. */
@Composable
private fun navLabelFontSize(): TextUnit {
    val base = MaterialTheme.typography.labelMedium.fontSize
    return with(LocalDensity.current) { minOf(base.toDp().value, 13f).dp.toSp() }
}
