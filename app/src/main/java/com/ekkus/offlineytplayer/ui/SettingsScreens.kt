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

// Settings hub, section pages and Storage (split from AppShell.kt).

internal enum class SettingsSection(val label: String) { Downloads("Downloads"), Playback("Playback"), Storage("Storage"), Appearance("Appearance"), About("About") }

@Composable
internal fun SettingsScreen(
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

@Composable internal fun SettingValue(label: String, value: String) {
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

/** Narrow padding so "Clean incomplete" stays on one line beside "Clear cache" at 320 dp. */
private val StorageButtonPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
