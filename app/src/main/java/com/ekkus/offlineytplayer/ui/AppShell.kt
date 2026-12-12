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
    libraryState: LibraryScreenState = LibraryScreenState.Unavailable(
        "Library repository is not connected yet; no empty-library claim is being made.",
    ),
    downloadsState: DownloadsScreenState = DownloadsScreenState.Unavailable(
        "Downloads repository is not connected yet; no empty-queue claim is being made.",
    ),
    downloadControlGateway: AppDownloadControlGateway? = null,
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
        var destination by rememberSaveable(initialSharedUrl) {
            mutableStateOf(if (initialSharedUrl == null) AppDestination.Library else AppDestination.Add)
        }
        // Bottom destinations are real navigation transitions: Android Back must
        // restore the prior destination, including when launched from ACTION_SEND.
        // Store only stable destination names to survive activity recreation.
        var backStack by rememberSaveable(initialSharedUrl) {
            mutableStateOf(arrayListOf<String>())
        }
        val destinationStateHolder = rememberSaveableStateHolder()
        var playbackAsset by remember { mutableStateOf<LocalPlaybackAsset?>(null) }

        fun navigate(next: AppDestination) {
            if (destination == next) return
            backStack = ArrayList((backStack + destination.name).takeLast(32))
            destination = next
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
            FixedRegionScaffold(destination.label, destination, ::navigate) { padding ->
                destinationStateHolder.SaveableStateProvider(destination.name) {
                    DestinationContent(
                        destination, padding, initialSharedUrl, libraryState, downloadsState,
                        downloadControlGateway, sourceAnalysisGateway, sourceGatewayStartupError, libraryDetailsGatewayProvider,
                        libraryMutationGatewayProvider, libraryRootPath, onLibraryQueryChanged,
                        settingsSnapshot, onUpdateSettings,
                        { navigate(AppDestination.Add) }, { playbackAsset = it },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class) @Composable internal fun FixedRegionScaffold(title: String, destination: AppDestination, onDestinationSelected: (AppDestination) -> Unit, content: @Composable (PaddingValues) -> Unit) { Scaffold(modifier = Modifier.fillMaxSize(), contentWindowInsets = WindowInsets.safeDrawing, topBar = { TopAppBar(title = { Text(title) }) }, bottomBar = { NavigationBar { AppDestination.entries.forEach { item -> NavigationBarItem(selected = destination == item, onClick = { onDestinationSelected(item) }, icon = { Box(Modifier.sizeIn(minWidth = MidnightTransit.MinimumTouchTarget, minHeight = MidnightTransit.MinimumTouchTarget).semantics { contentDescription = item.accessibilityLabel }, contentAlignment = Alignment.Center) { Icon(painterResource(if (destination == item) item.selectedIcon else item.icon), contentDescription = null) } }, label = { Text(item.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }) } } }, content = content) }
@Composable private fun DestinationContent(destination: AppDestination, padding: PaddingValues, initialSharedUrl: String?, libraryState: LibraryScreenState, downloadsState: DownloadsScreenState, downloadControlGateway: AppDownloadControlGateway?, sourceAnalysisGateway: AppSourceAnalysisGateway?, sourceGatewayStartupError: String?, libraryDetailsGatewayProvider: () -> AppLibraryDetailsGateway?, libraryMutationGatewayProvider: () -> AppLibraryMutationGateway?, libraryRootPath: String?, onLibraryQueryChanged: (String) -> Unit, settingsSnapshot: AppSettingsSnapshot, onUpdateSettings: (AppSettingsMutation.() -> Unit) -> Unit, onAdd: () -> Unit, onPlay: (LocalPlaybackAsset) -> Unit) { Box(Modifier.fillMaxSize().padding(padding)) { when (destination) { AppDestination.Library -> LibraryScreen(onAdd, onPlay, libraryState, settingsSnapshot, onUpdateSettings, libraryDetailsGatewayProvider, libraryMutationGatewayProvider, libraryRootPath, onLibraryQueryChanged); AppDestination.Downloads -> DownloadsScreen(downloadsState, downloadControlGateway); AppDestination.Add -> AddScreen(PaddingValues(), initialSharedUrl, sourceAnalysisGateway, sourceGatewayStartupError, downloadControlGateway, settingsSnapshot); AppDestination.Settings -> SettingsScreen(PaddingValues(), settingsSnapshot, onUpdateSettings) } } }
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

private fun settingsSectionSummary(section: SettingsSection): String = when (section) {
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
                ActionListRow("Default speed: ${settings.playbackSpeed}×", R.drawable.ic_speed) { onUpdateSettings { playbackSpeed = nextPlaybackSettingSpeed(settings.playbackSpeed) } }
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
                ActionListStatRow("Managed media", formatStorageBytes(current.mediaBytes))
                ActionListDivider(startInset = 16.dp)
                ActionListStatRow("Database", formatStorageBytes(current.databaseBytes))
                ActionListDivider(startInset = 16.dp)
                ActionListStatRow("Incomplete", formatStorageBytes(current.partialBytes))
                ActionListDivider(startInset = 16.dp)
                ActionListStatRow("Cache", formatStorageBytes(current.cacheBytes))
                ActionListDivider(startInset = 16.dp)
                ActionListStatRow("Free", formatStorageBytes(current.freeBytes))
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
private fun formatStorageBytes(bytes: Long): String = when { bytes >= 1024L * 1024L * 1024L -> "%.1f GB".format(bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)); bytes >= 1024L * 1024L -> "%.1f MB".format(bytes.toDouble() / (1024.0 * 1024.0)); bytes >= 1024L -> "%.1f KB".format(bytes.toDouble() / 1024.0); else -> "$bytes B" }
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
private fun nextPlaybackSettingSpeed(current: Float): Float = when { current < 1f -> 1f; current < 1.25f -> 1.25f; current < 1.5f -> 1.5f; current < 2f -> 2f; else -> 0.75f }
private fun nextAppearanceSetting(current: AppearanceSetting): AppearanceSetting = when (current) { AppearanceSetting.System -> AppearanceSetting.Light; AppearanceSetting.Light -> AppearanceSetting.Dark; AppearanceSetting.Dark -> AppearanceSetting.System }

/** Material 3 icon-button padding, narrowed so two icon buttons fit side by side at 320 dp. */
private val IconButtonPadding = PaddingValues(start = 12.dp, top = 8.dp, end = 16.dp, bottom = 8.dp)
private val TrailingIconButtonPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 12.dp, bottom = 8.dp)
private val AddCardRadius = 24.dp
private val AddCardPadding = 12.dp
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
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val sourceAnalysisUseCase = remember(sourceGateway) { sourceGateway?.let(::SourceAnalysisUseCase) }
    var url by rememberSaveable(initialSharedUrl) { mutableStateOf(initialSharedUrl.orEmpty()) }
    var setup by rememberSaveable(initialSharedUrl) { mutableStateOf<DownloadSetupState?>(null) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var analyzing by remember { mutableStateOf(false) }
    var scheduling by remember { mutableStateOf(false) }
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
        // ADR 0005: the intro, help and how-it-works content only guide an empty Add
        // screen. Once a video is analyzed they would starve the setup details (and
        // their fixed Options/Download actions) of height on the compact portrait profile.
        if (setup == null) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Save videos for offline",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Download a supported video for offline playback.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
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
                { Text("Supports recognized YouTube video URLs. Playlists and channel pages are not supported.") }
            }
            else -> null
        }
        Surface(
            shape = RoundedCornerShape(AddCardRadius),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
        Column(Modifier.padding(AddCardPadding), verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing)) {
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
            supportingText = supportingText,
            isError = errorStatus != null,
            singleLine = true,
            shape = RoundedCornerShape(MidnightTransit.SmallRadius),
            enabled = !scheduling,
        )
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
                        status = sourceGatewayStartupError ?: "YouTube resolver is not ready. Try reopening the app."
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
                            durationLabel = analysis.durationMs?.let(::formatSetupDuration)
                                ?: "Unknown duration",
                            qualityLabel = preferredQualityLabel,
                            estimatedSizeLabel = qualityEstimatedBytesByLabel[preferredQualityLabel]
                                ?.let(::formatSetupBytes) ?: "Size unavailable",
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
        }
        status?.takeUnless { statusIsError }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (setup == null && LocalDensity.current.fontScale <= HowItWorksMaxFontScale) {
            AddHowItWorks(Modifier.weight(1f))
        }
        setup?.let { setupState ->
            DownloadSetupPreview(setupState, { advanced = true }, scheduling) {
                if (scheduling) return@DownloadSetupPreview
                val gateway = downloadControlGateway
                if (gateway == null) {
                    status = "Download scheduler is unavailable."
                    statusIsError = true
                    return@DownloadSetupPreview
                }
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
                        status = "Download scheduler is unavailable."
                        statusIsError = true
                        return@launch
                    }
                    scheduling = false
                    result.error?.let {
                        status = SourceMetadataPolicy.diagnostic(it.message)
                        statusIsError = true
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
        }
    }
}

private fun sourceAnalysisStatusMessage(state: SourceAnalysisState): String = when (state) {
    SourceAnalysisState.Idle -> "Source resolver is idle."
    is SourceAnalysisState.Loading -> "Resolving source…"
    is SourceAnalysisState.Resolved -> ""
    is SourceAnalysisState.Unsupported -> state.message
    is SourceAnalysisState.NetworkFailure -> state.error.message
    is SourceAnalysisState.SourceChanged -> state.error.message
    is SourceAnalysisState.Failed -> state.error.message
    is SourceAnalysisState.Superseded -> "Source analysis was superseded."
}

private fun formatSetupDuration(durationMs: Long): String { val seconds = durationMs / 1000; return "%d:%02d".format(seconds / 60, seconds % 60) }
private fun formatSetupBytes(bytes: Long): String = if (bytes >= 1024L * 1024L) "%.1f MB".format(bytes.toDouble() / (1024.0 * 1024.0)) else "$bytes bytes"
@Composable
private fun ColumnScope.DownloadSetupPreview(
    setup: DownloadSetupState,
    onOptions: () -> Unit,
    isScheduling: Boolean,
    onDownload: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().weight(1f),
        verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
    ) {
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
        ) {
            ElevatedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(MidnightTransit.LargeRadius),
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Download setup",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        SourceMetadataPolicy.title(SourceMetadataPolicy.diagnostic(setup.title)),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        "${setup.durationLabel} · ${AddWorkflowPolicy.displayLabel(setup.qualityLabel)} · ${setup.estimatedSizeLabel}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    setup.thumbnailUrl?.let { SetupThumbnailPreview(it) }
                    Text(
                        "Quality options: ${AddWorkflowPolicy.displaySummary(setup.qualityOptions, setup.qualityLabel)}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    val sourceIdentity = listOfNotNull(setup.sourceProvider, setup.sourceMediaId)
                        .takeIf { it.isNotEmpty() }
                        ?.joinToString(" / ")
                    Text(
                        "Source: ${SourceMetadataPolicy.diagnostic(sourceIdentity ?: setup.sourceUrl)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "Canonical URL: ${SourceMetadataPolicy.diagnostic(setup.sourceUrl)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing),
        ) {
            OutlinedButton(
                onClick = onOptions,
                enabled = !isScheduling,
                modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                contentPadding = IconButtonPadding,
            ) {
                Icon(painterResource(R.drawable.ic_tune), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Options")
            }
            Button(
                onClick = onDownload,
                enabled = !isScheduling && setup.readyForDownload && !setup.selectedQualityChoiceId.isNullOrBlank(),
                modifier = Modifier.weight(1f).sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                contentPadding = IconButtonPadding,
            ) {
                Icon(painterResource(R.drawable.ic_download), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Download")
            }
        }
    }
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
        }
        Button(
            onClick = { onApply(edited) },
            modifier = Modifier.fillMaxWidth().sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
        ) { Text("Apply options") }
    }
}
@Composable
private fun SetupThumbnailPreview(thumbnailUrl: String) {
    val accepted = SetupThumbnailPolicy.acceptedUrl(thumbnailUrl)
    val bitmap by produceState<android.graphics.Bitmap?>(null, accepted) {
        value = if (accepted == null) null else withContext(Dispatchers.IO) {
            loadBoundedSetupThumbnail(accepted)
        }
    }
    Text(
        "Thumbnail preview",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val loaded = bitmap
    val thumbnailShape = RoundedCornerShape(MidnightTransit.SmallRadius)
    if (loaded == null) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(thumbnailShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "Preview unavailable",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        Image(
            bitmap = loaded.asImageBitmap(),
            contentDescription = "Video thumbnail",
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(thumbnailShape),
            contentScale = ContentScale.Crop,
        )
    }
}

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

private fun sourceSubtitleLabel(label: String?, language: String, autoGenerated: Boolean): String {
    val base = label?.takeIf { it.isNotBlank() } ?: language
    return if (autoGenerated) "$base (auto)" else base
}

internal fun setupWithQuality(setup: DownloadSetupState, qualityLabel: String): DownloadSetupState = setup.copy(
    qualityLabel = qualityLabel,
    estimatedSizeLabel = setup.qualityEstimatedBytesByLabel[qualityLabel]?.let(::formatSetupBytes) ?: "Size unavailable",
    selectedQualityChoiceId = AddWorkflowPolicy.selectedQuality(setup.qualityChoiceIdsByLabel, qualityLabel).choiceId,
    readyForDownload = AddWorkflowPolicy.selectedQuality(setup.qualityChoiceIdsByLabel, qualityLabel).readyForDownload,
)
