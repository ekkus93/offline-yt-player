package com.ekkus.offlineytplayer.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.R
import com.ekkus.offlineytplayer.coregateway.AppLibraryDetailsGateway
import com.ekkus.offlineytplayer.settings.DefaultQualitySetting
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Settings hub, section pages and Storage (split from AppShell.kt).

internal enum class SettingsSection(val label: String) { Downloads("Downloads"), Playback("Playback"), Storage("Storage"), Appearance("Appearance"), About("About") }

@Composable
internal fun SettingsScreen(
    padding: PaddingValues,
    settings: AppSettingsSnapshot,
    onUpdateSettings: (AppSettingsMutation.() -> Unit) -> Unit,
    libraryState: LibraryScreenState = LibraryScreenState.Loading,
    libraryDetailsGatewayProvider: () -> AppLibraryDetailsGateway? = { null },
    onLibraryQueryChanged: (String) -> Unit = {},
) {
    var section by rememberSaveable { mutableStateOf<SettingsSection?>(null) }
    BackHandler(enabled = section != null) { section = null }
    // A search left in the Library narrows the rows it publishes. About counts and lists every
    // video; the Library applies its own search again when it is shown.
    if (section == SettingsSection.About) {
        LaunchedEffect(Unit) { onLibraryQueryChanged("") }
    }
    val current = section
    if (current == null) {
        SettingsHub(padding) { section = it }
    } else {
        SettingsPage(padding, current, settings, onUpdateSettings, libraryState, libraryDetailsGatewayProvider) { section = null }
    }
}

@Composable
internal fun SettingsHub(padding: PaddingValues, onOpen: (SettingsSection) -> Unit) {
    val largest = isLargestText()
    Column(Modifier.fillMaxSize().settingsGlow().padding(padding)) {
        ProgramScreenTitle("Settings", Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 18.dp))
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            SettingsSection.entries.forEachIndexed { index, section ->
                SettingsHubRow(
                    section,
                    settingsSectionSummary(section, short = largest),
                    showIcon = !isLargeText(),
                    shape = settingsJoinedShape(index, SettingsSection.entries.size),
                ) { onOpen(section) }
            }
        }
    }
}

@Composable
private fun SettingsHubRow(
    section: SettingsSection,
    summary: String,
    showIcon: Boolean,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val tone = GlassButtonTone.Quiet
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .instantGlass(tone, shape, interaction)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showIcon) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(settingsSectionIcon(section)),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                section.label,
                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp, fontWeight = FontWeight.Medium),
                color = glassContentColor(tone),
            )
            Text(
                summary,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@DrawableRes
private fun settingsSectionIcon(section: SettingsSection): Int = when (section) {
    SettingsSection.Downloads -> R.drawable.ic_download
    SettingsSection.Playback -> R.drawable.ic_play_circle
    SettingsSection.Storage -> R.drawable.ic_hard_drive
    SettingsSection.Appearance -> R.drawable.ic_palette
    SettingsSection.About -> R.drawable.ic_info
}

/** The line under a hub row's name; [short] is the wording at the largest text sizes. */
internal fun settingsSectionSummary(section: SettingsSection, short: Boolean = false): String = when (section) {
    SettingsSection.Downloads -> if (short) "Network and quality" else "Network, quality and concurrency"
    SettingsSection.Playback -> if (short) "Speed and resume" else "Speed and resume position"
    SettingsSection.Storage -> if (short) "Space and cleanup" else "Space used and cleanup"
    SettingsSection.Appearance -> if (short) "Theme and layout" else "Theme and library layout"
    SettingsSection.About -> "Version and licenses"
}

@Composable
internal fun SettingsPage(
    padding: PaddingValues,
    section: SettingsSection,
    settings: AppSettingsSnapshot,
    onUpdateSettings: (AppSettingsMutation.() -> Unit) -> Unit,
    libraryState: LibraryScreenState = LibraryScreenState.Loading,
    libraryDetailsGatewayProvider: () -> AppLibraryDetailsGateway? = { null },
    onBack: () -> Unit,
) {
    Box(Modifier.fillMaxSize().settingsGlow().padding(padding)) {
        when (section) {
            SettingsSection.Downloads -> DownloadSettingsPage(settings, onUpdateSettings, onBack)
            SettingsSection.Playback -> PlaybackSettingsPage(settings, onUpdateSettings, onBack)
            SettingsSection.Storage -> StorageSettingsPage(onBack = onBack)
            SettingsSection.Appearance -> AppearanceSettingsPage(settings, onUpdateSettings, onBack)
            SettingsSection.About -> AboutSettingsPage(libraryState, libraryDetailsGatewayProvider, onBack)
        }
    }
}

/** A page with the Back header over one body that scrolls when it has to. */
@Composable
private fun SettingsChoicesPage(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        SettingsPageHeader(title, onBack)
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (isLargeText()) 14.dp else 22.dp),
        ) { content() }
    }
}

private val SubtitleChoices = listOf("None", "Preferred language")
private val ConcurrencyChoices = listOf(1, 2, 3, 4)
private val SpeedChoices = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

/** The offered choices, with a stored value outside them added so the current one is marked. */
internal fun <T : Comparable<T>> choicesIncluding(offered: List<T>, current: T): List<T> =
    if (current in offered) offered else (offered + current).sorted()

@Composable
private fun DownloadSettingsPage(
    settings: AppSettingsSnapshot,
    onUpdateSettings: (AppSettingsMutation.() -> Unit) -> Unit,
    onBack: () -> Unit,
) = SettingsChoicesPage("Downloads", onBack) {
    SettingsChoiceGroup("Default quality", DefaultQualitySetting.entries, settings.defaultQuality, { it.label }, { choice -> onUpdateSettings { defaultQuality = choice } })
    SettingsSwitchRow(
        "Wi-Fi only",
        "Downloads wait until Wi-Fi is connected",
        settings.wifiOnlyDownloads,
        { checked -> onUpdateSettings { wifiOnlyDownloads = checked } },
    )
    SettingsChoiceGroup(
        "Downloads at the same time",
        choicesIncluding(ConcurrencyChoices, settings.maxConcurrentDownloads),
        settings.maxConcurrentDownloads,
        { it.toString() },
        { choice -> onUpdateSettings { maxConcurrentDownloads = choice } },
    )
    SettingsChoiceGroup("Subtitles", SubtitleChoices, settings.subtitleDefault, { it }, { choice -> onUpdateSettings { subtitleDefault = choice } })
}

@Composable
private fun PlaybackSettingsPage(
    settings: AppSettingsSnapshot,
    onUpdateSettings: (AppSettingsMutation.() -> Unit) -> Unit,
    onBack: () -> Unit,
) = SettingsChoicesPage("Playback", onBack) {
    SettingsSwitchRow(
        "Remember position",
        "Videos continue where you stopped",
        settings.rememberPlaybackPosition,
        { checked -> onUpdateSettings { rememberPlaybackPosition = checked } },
    )
    SettingsChoiceGroup(
        "Default speed",
        choicesIncluding(SpeedChoices, settings.playbackSpeed),
        settings.playbackSpeed,
        { "$it×" },
        { choice -> onUpdateSettings { playbackSpeed = choice } },
    )
}

@Composable
private fun AppearanceSettingsPage(
    settings: AppSettingsSnapshot,
    onUpdateSettings: (AppSettingsMutation.() -> Unit) -> Unit,
    onBack: () -> Unit,
) = SettingsChoicesPage("Appearance", onBack) {
    SettingsChoiceGroup("Theme", AppearanceSetting.entries, settings.appearance, { it.name }, { choice -> onUpdateSettings { appearance = choice } })
    SettingsChoiceGroup("Library layout", LibraryLayoutSetting.entries, settings.libraryLayout, { it.name }, { choice -> onUpdateSettings { libraryLayout = choice } })
}

/** The wording of a cleanup confirmation: what is deleted and how much space that frees. */
internal data class CleanupConfirmation(val title: String, val message: String, val action: String)

internal fun cleanupConfirmation(cleanup: ManagedCleanup, summary: ManagedStorageSummary?): CleanupConfirmation {
    fun amount(bytes: (ManagedStorageSummary) -> Long) = summary?.let { DisplayFormat.bytes(bytes(it)) }
    return when (cleanup) {
        ManagedCleanup.Cache -> CleanupConfirmation(
            "Clear the cache?",
            "${amount { it.cacheBytes }?.let { "$it of temporary files are" } ?: "Temporary files are"} deleted. Your saved videos stay.",
            "Clear cache",
        )
        ManagedCleanup.Incomplete -> CleanupConfirmation(
            "Clean incomplete downloads?",
            "${amount { it.partialBytes }?.let { "$it of unfinished downloads are" } ?: "Unfinished downloads are"} deleted. " +
                "A paused download starts again from the beginning. Your saved videos stay.",
            "Clean incomplete",
        )
    }
}

@Composable
internal fun StorageSettingsPage(operations: ManagedStorageOperations? = null, onBack: () -> Unit = {}) {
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

    val pending = pendingCleanup
    val canAct = !busy && !loading && summary != null
    val large = isLargeText()
    val largest = isLargestText()
    BackHandler(enabled = pending != null && !busy) { pendingCleanup = null }

    fun confirm(action: ManagedCleanup) {
        if (busy || loading || summary == null) return
        busy = true
        cleanupError = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { storage.cleanup(action) }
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
    }

    val cleanupButtons: @Composable () -> Unit = {
        val clearCache: @Composable (Modifier) -> Unit = { modifier ->
            ProgramNoRippleButton("Clear cache", { pendingCleanup = ManagedCleanup.Cache }, modifier, enabled = canAct)
        }
        val cleanIncomplete: @Composable (Modifier) -> Unit = { modifier ->
            ProgramNoRippleButton("Clean incomplete", { pendingCleanup = ManagedCleanup.Incomplete }, modifier, enabled = canAct)
        }
        if (largest) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                clearCache(Modifier.fillMaxWidth())
                cleanIncomplete(Modifier.fillMaxWidth())
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                clearCache(Modifier.weight(1f))
                cleanIncomplete(Modifier.weight(1f))
            }
        }
    }

    val confirmationText: @Composable (ManagedCleanup) -> Unit = { action ->
        val wording = cleanupConfirmation(action, summary)
        SettingsMessageTitle(wording.title, if (large) 22 else 24)
        Text(
            wording.message,
            modifier = Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (busy) Text("Cleaning storage…", Modifier.padding(top = 8.dp))
    }

    Column(Modifier.fillMaxSize()) {
        // At the largest text sizes a confirmation is a page of its own.
        val confirmationPage = largest && pending != null
        if (!confirmationPage) SettingsPageHeader("Storage", onBack)
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 12.dp),
        ) {
            if (confirmationPage) {
                confirmationText(checkNotNull(pending))
            } else if (pending == null || !large) {
                // At large text the confirmation states the amount itself, so the sizes give way.
                if (loading) Text("Loading storage…")
                if (!loading) summary?.let { StorageSizes(it, compact = pending != null) }
                if (!loading && summary == null && !busy) {
                    ProgramNoRippleButton(
                        "Retry storage scan",
                        { scanAttempt += 1 },
                        Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    )
                }
                cleanupError?.let { Text(it, Modifier.padding(bottom = 12.dp), color = MaterialTheme.colorScheme.error) }
                if (pending == null && !large) {
                    Text(
                        "Cleaning up removes temporary files only. Your videos stay.",
                        modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    cleanupButtons()
                }
            }
        }
        if (pending != null) {
            SettingsActionArea {
                if (!confirmationPage) confirmationText(pending)
                Box(Modifier.padding(top = if (confirmationPage) 0.dp else 16.dp)) {
                    SettingsConfirmButtons(
                        confirmText = cleanupConfirmation(pending, summary).action,
                        onConfirm = { confirm(pending) },
                        onCancel = { if (!busy) pendingCleanup = null },
                        confirmEnabled = canAct,
                        cancelEnabled = !busy,
                    )
                }
            }
        } else if (large) {
            SettingsActionArea { cleanupButtons() }
        }
    }
}

/** The total, then what it is made of. */
@Composable
private fun StorageSizes(summary: ManagedStorageSummary, compact: Boolean) {
    val large = isLargeText()
    val largest = isLargestText()
    val used = DisplayFormat.bytes(summary.mediaBytes + summary.databaseBytes + summary.partialBytes + summary.cacheBytes)
    val free = DisplayFormat.bytes(summary.freeBytes)
    val totalSize = if (large) 32 else 46
    Text(
        if (largest) "$used used" else used,
        style = MaterialTheme.typography.headlineMedium.copy(fontSize = totalSize.sp, lineHeight = (totalSize + 4).sp),
    )
    Text(
        when {
            largest -> "$free free"
            large -> "used, $free free"
            else -> "used by this app, $free free on this phone"
        },
        modifier = Modifier.padding(top = 4.dp, bottom = 18.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SettingsPanel(Modifier.padding(bottom = 12.dp)) {
        val rows = listOf(
            "Videos and audio" to summary.mediaBytes,
            "Unfinished downloads" to summary.partialBytes,
            "Cache" to summary.cacheBytes,
            "Library database" to summary.databaseBytes,
        )
        rows.forEachIndexed { index, (label, bytes) ->
            if (index > 0) SettingsPanelRule()
            StorageSizeRow(label, DisplayFormat.bytes(bytes), height = if (isLargeText()) 44 else if (compact) 46 else 52)
        }
    }
}

@Composable
private fun StorageSizeRow(label: String, value: String, height: Int) {
    val style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp)
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val modifier = Modifier.fillMaxWidth().heightIn(min = height.dp).padding(horizontal = 16.dp, vertical = 6.dp)
    if (isLargestText()) {
        Column(modifier) {
            Text(label, style = style)
            Text(value, style = style, color = quiet, maxLines = 1)
        }
    } else {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = style)
            Text(value, style = style, color = quiet, maxLines = 1)
        }
    }
}

/** A label with its value at the end of the line; the download setup card uses it. */
@Composable
internal fun SettingValue(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = MidnightTransit.MinimumTouchTarget),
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
