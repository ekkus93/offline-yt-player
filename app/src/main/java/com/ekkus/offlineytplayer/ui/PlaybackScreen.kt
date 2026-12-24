package com.ekkus.offlineytplayer.ui

import android.content.ComponentName
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Slider
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Brush
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.unit.DpSize
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderColors
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.movableContentOf
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.delay
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.ekkus.offlineytplayer.coregateway.AppPlaybackPositionGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiPlaybackPositionGateway
import com.ekkus.offlineytplayer.playback.DetectedAudioInfo
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.LocalPlaybackPolicy
import com.ekkus.offlineytplayer.playback.PlaybackSessionService
import com.ekkus.offlineytplayer.settings.AppSettingsMutation
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.media3.common.PlaybackException
import com.ekkus.offlineytplayer.playback.AudioLanguagePolicy
import com.ekkus.offlineytplayer.playback.AudioSwitch
import com.ekkus.offlineytplayer.R

internal object PlayerLayoutPolicy {
    const val VideoAspectRatio = 16f / 9f
    const val PrimaryTransportActions = 3
    const val SecondaryControlActions = 3
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun PortraitPlayerScreen(
    asset: LocalPlaybackAsset,
    settings: AppSettingsSnapshot,
    onUpdateSettings: (AppSettingsMutation.() -> Unit) -> Unit,
    positionGatewayFactory: (databasePath: String) -> AppPlaybackPositionGateway = GeneratedUniffiPlaybackPositionGateway::open,
    fullscreenWindow: PlayerFullscreenWindow? = null,
    initialFullscreen: Boolean = false,
    // The hooks for remembering the language per video: the stored choice comes in, and each
    // choice the viewer makes goes out.
    rememberedAudioLanguageId: String? = null,
    onAudioLanguageSelected: (itemId: String, entryId: String) -> Unit = { _, _ -> },
    onBack: () -> Unit,
) {
    val validated = remember(asset) { LocalPlaybackPolicy.validate(asset) }
    // Library-owned subtitle files may disappear or be truncated after an app
    // restore. Validate only the six-byte VTT signature, without sending
    // anything over the network or reading arbitrary provider metadata.
    // Preview/golden fixtures intentionally have no persisted Library item ID.
    val localSubtitleUnavailable = remember(validated) {
        !LocalPlaybackPolicy.persistableItemId(validated).isNullOrBlank() &&
            validated.subtitleTracks.any { track ->
                runCatching {
                    val file = java.io.File(track.path)
                    if (!file.isFile || !file.canRead() || file.length() == 0L) {
                        true
                    } else if (track.mimeType == androidx.media3.common.MimeTypes.TEXT_VTT) {
                        val signature = ByteArray(6)
                        java.io.DataInputStream(file.inputStream()).use { input ->
                            input.readFully(signature)
                        }
                        String(signature, Charsets.US_ASCII) != "WEBVTT"
                    } else {
                        false
                    }
                }.getOrDefault(true)
            }
    }
    val context = LocalContext.current
    val subtitleLabels = remember(validated) { LocalPlaybackPolicy.availableSubtitleLabels(validated) }
    // Persisted audio tracks (when a caller supplies them) win. Otherwise the choices are the audio
    // tracks found inside the playing media, which is how a downloaded dual-audio file is offered.
    val assetAudioLabels = remember(validated) { LocalPlaybackPolicy.availableAudioLabels(validated) }
    val audioFromAsset = assetAudioLabels.isNotEmpty()
    var detectedAudio by remember(asset) { mutableStateOf<List<DetectedAudio>>(emptyList()) }
    // Stored languages are separate files (ADR 0008). When there are any, they are the Audio
    // control's choices; tracks inside one media file are offered only without them.
    val languages = remember(validated) { AudioLanguagePolicy.entries(validated) }
    val hasLanguages = AudioLanguagePolicy.canSwitch(languages)
    var audioLanguageId by rememberSaveable(asset) { mutableStateOf(AudioLanguagePolicy.resolveSelection(languages, rememberedAudioLanguageId)) }
    val audioLabels = when {
        hasLanguages -> languages.map { it.label }
        audioFromAsset -> assetAudioLabels
        else -> detectedAudio.map { it.label }
    }
    // Saved, with the position, play state and fullscreen below, so a recreated Activity
    // (dark mode, font size, language) carries on where the viewer was instead of
    // restarting from the asset's start position with default tracks.
    var selectedSubtitleIndex by rememberSaveable(asset) { mutableIntStateOf(if (subtitleLabels.isEmpty()) -1 else 0) }
    var selectedAudioIndex by rememberSaveable(asset) { mutableIntStateOf(if (assetAudioLabels.isEmpty()) -1 else 0) }
    var controller by remember(asset) { mutableStateOf<MediaController?>(null) }
    var displayedTitle by remember(asset) { mutableStateOf(validated.title) }
    var mediaReady by remember(asset) { mutableStateOf(false) }
    var playbackError by remember(asset) { mutableStateOf<String?>(null) }
    var displayedPositionMs by rememberSaveable(asset) { mutableLongStateOf(validated.startPositionMs) }
    var displayedDurationMs by remember(asset) { mutableStateOf<Long?>(null) }
    var isPlaying by rememberSaveable(asset) { mutableStateOf(false) }
    // True once this player has started the asset; a restored screen then resumes it.
    var started by rememberSaveable(asset) { mutableStateOf(false) }
    var playbackEnded by remember(asset) { mutableStateOf(false) }

    DisposableEffect(context, validated.videoPath, validated.audioPath, validated.subtitleTracks, validated.audioTracks, validated.storedAudio, validated.startPositionMs, validated.itemId, settings.rememberPlaybackPosition) {
        val token = SessionToken(context, ComponentName(context, PlaybackSessionService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        val mainHandler = Handler(Looper.getMainLooper())
        val mainExecutor = Executor { command -> mainHandler.post(command) }
        val persistenceExecutor = playbackPersistenceExecutor()
        val databasePath = java.io.File(context.filesDir, "offline-yt-player.sqlite3").absolutePath
        val persistableItemId = LocalPlaybackPolicy.persistableItemId(validated)
        val resume = PlayerResumePolicy.resumeFor(
            started = started,
            savedPositionMs = displayedPositionMs,
            wasPlaying = isPlaying,
            initialStartMs = if (settings.rememberPlaybackPosition) LocalPlaybackPolicy.restoredStartPosition(validated.startPositionMs) else 0L,
        )
        val configuredStartPositionMs = resume.startPositionMs
        var acquiredController: MediaController? = null
        var disposed = false
        var lastSavedPositionMs = configuredStartPositionMs

        fun persistPlaybackPosition(finalTransition: Boolean) {
            if (!settings.rememberPlaybackPosition) return
            val itemId = persistableItemId ?: return
            val activeController = acquiredController ?: return
            val durationMs = activeController.knownDurationMs()
            val currentPositionMs = activeController.knownPositionMs()
            val persistedPositionMs = if (durationMs == null) currentPositionMs else LocalPlaybackPolicy.persistedPositionForStop(currentPositionMs, durationMs)
            if (!finalTransition && durationMs != null && !LocalPlaybackPolicy.shouldPersistPosition(lastSavedPositionMs, currentPositionMs, durationMs)) return
            lastSavedPositionMs = persistedPositionMs
            persistenceExecutor.execute { positionGatewayFactory(databasePath).use { gateway -> gateway.savePlaybackPosition(itemId, persistedPositionMs, durationMs) } }
        }

        val periodicSaver = object : Runnable { override fun run() { if (disposed) return; persistPlaybackPosition(false); mainHandler.postDelayed(this, LocalPlaybackPolicy.PositionPersistCadenceMs) } }
        val uiTicker = object : Runnable {
            override fun run() {
                if (disposed) return
                acquiredController?.let { active ->
                    mediaReady = active.playbackState == androidx.media3.common.Player.STATE_READY
                    // PlaybackException messages may include local paths or provider-derived
                    // metadata. Surface only a fixed actionable message, not raw diagnostics.
                    // Only persisted Library items have a managed file and a
                    // meaningful recovery action. Untracked UI previews may
                    // use intentionally absent fixture paths (raster goldens).
                    playbackError = if (validated.itemId != null && active.playerError != null) {
                        "Unable to play local media. Check the downloaded file and try again."
                    } else null
                    displayedPositionMs = active.currentPosition.coerceAtLeast(0L)
                    // Keep the seek bar as it is while a language switch loads the same video again.
                    displayedDurationMs = active.knownDurationMs()
                        ?: displayedDurationMs.takeIf { active.playbackState == androidx.media3.common.Player.STATE_BUFFERING }
                    isPlaying = active.isPlaying
                    playbackEnded = active.playbackState == androidx.media3.common.Player.STATE_ENDED
                    displayedTitle = active.currentMediaItem?.mediaMetadata?.title?.toString()
                        ?.takeIf { it.isNotBlank() } ?: validated.title
                }
                mainHandler.postDelayed(this, 250L)
            }
        }
        future.addListener({
            if (future.isCancelled) return@addListener
            val connected = runCatching { future.get() }.getOrNull() ?: return@addListener
            acquiredController = connected
            connected.setMediaItem(LocalPlaybackPolicy.mediaItemFor(AudioLanguagePolicy.assetPlaying(validated, audioLanguageId)), configuredStartPositionMs)
            connected.setPlaybackSpeed(settings.playbackSpeed)
            connected.applySubtitleSelection(validated, selectedSubtitleIndex)
            if (started && !hasLanguages) connected.applyAudioSelection(validated, selectedAudioIndex)
            // Offer the audio tracks the media actually contains. A choice made earlier (a recreated
            // screen or restarted session player) is applied once, when the tracks are first known;
            // after that the player is left to follow whatever the viewer picks.
            var audioChoiceRestored = false
            fun refreshDetectedAudio(tracks: Tracks) {
                if (disposed || hasLanguages || validated.audioTracks.isNotEmpty()) return
                val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 && it.isSupported }
                val labels = LocalPlaybackPolicy.detectedAudioLabels(
                    groups.map { DetectedAudioInfo(it.getTrackFormat(0).language, it.getTrackFormat(0).label) },
                    java.util.Locale.getDefault(),
                )
                detectedAudio = groups.zip(labels) { group, label -> DetectedAudio(group, label) }
                if (groups.isEmpty() || audioChoiceRestored) return
                audioChoiceRestored = true
                detectedAudio.getOrNull(selectedAudioIndex)?.takeIf { !it.group.isSelected }
                    ?.let { connected.selectAudioGroup(it.group) }
            }
            connected.addListener(object : Player.Listener {
                override fun onTracksChanged(tracks: Tracks) = refreshDetectedAudio(tracks)

                // A missing or unreadable language file fails the whole merged source, so fall
                // back to the original (ADR 0008). The remembered choice is left alone.
                override fun onPlayerError(error: PlaybackException) {
                    if (disposed) return
                    val fallback = AudioLanguagePolicy.switchTo(validated, audioLanguageId, AudioLanguagePolicy.OriginalId, connected.currentPosition, connected.playWhenReady)
                    if (fallback !is AudioSwitch.Reload) return
                    audioLanguageId = fallback.selectedId
                    connected.reload(fallback)
                }
            })
            refreshDetectedAudio(connected.currentTracks)
            connected.prepare()
            if (resume.play) connected.play()
            started = true
            controller = connected
            mainHandler.post(uiTicker)
            if (settings.rememberPlaybackPosition) {
                mainHandler.postDelayed(periodicSaver, LocalPlaybackPolicy.PositionPersistCadenceMs)
            }
        }, mainExecutor)
        onDispose { disposed = true; mainHandler.removeCallbacks(periodicSaver); mainHandler.removeCallbacks(uiTicker); persistPlaybackPosition(true); future.cancel(true); if (controller === acquiredController) controller = null; acquiredController?.release(); persistenceExecutor.shutdown() }
    }

    val compactScale = LocalDensity.current.fontScale > LargeFontScale
    val sizeLabel = remember(validated) {
        PlayerSeekPolicy.sizeOnDeviceLabel(PlayerSeekPolicy.mediaBytesOnDevice(validated))
    }
    var seekDragValue by remember(asset) { mutableStateOf<Float?>(null) }
    val seekable = PlayerSeekPolicy.isSeekable(displayedDurationMs)
    val shownPositionMs = seekDragValue?.let { PlayerSeekPolicy.seekTargetMs(it, displayedDurationMs) } ?: displayedPositionMs
    val subtitleSelected = selectedSubtitleIndex in subtitleLabels.indices
    val subtitleLabel = subtitleControlLabel(subtitleLabels, selectedSubtitleIndex)
    // With detected tracks and no choice made yet, show what the player is actually playing.
    val shownAudioIndex = when {
        hasLanguages -> languages.indexOfFirst { it.id == audioLanguageId }
        audioFromAsset || selectedAudioIndex in detectedAudio.indices -> selectedAudioIndex
        else -> detectedAudio.indexOfFirst { it.group.isSelected }.coerceAtLeast(0)
    }
    val audioLabel = audioControlLabel(audioLabels, shownAudioIndex)
    val speedText = PlayerSeekPolicy.speedLabel(settings.playbackSpeed)

    // Fullscreen (ADR 0006): landscape with hidden system bars while on; Back, Exit fullscreen,
    // leaving the Player and the end of playback all return to the portrait Player.
    var fullscreen by rememberSaveable(asset) { mutableStateOf(initialFullscreen) }
    var controlsVisible by remember(asset) { mutableStateOf(true) }
    var controlsInteraction by remember(asset) { mutableIntStateOf(0) }
    val window = fullscreenWindow ?: remember(context) { ActivityPlayerFullscreenWindow(context) }
    val touchExploration = rememberTouchExplorationEnabled()
    if (fullscreen) {
        DisposableEffect(window) {
            window.enter()
            onDispose { window.exit() }
        }
        BackHandler { fullscreen = false }
    }
    LaunchedEffect(playbackEnded) { if (playbackEnded) fullscreen = false }
    val autoHide = fullscreen && FullscreenControlsPolicy.shouldAutoHide(controlsVisible, isPlaying, seekDragValue != null, touchExploration)
    LaunchedEffect(autoHide, controlsInteraction) {
        if (autoHide) {
            delay(FullscreenControlsPolicy.AutoHideDelayMs)
            controlsVisible = false
        }
    }
    // The same PlayerView moves between the portrait and fullscreen layouts, so the video
    // surface (and the frame on it) is kept rather than rebuilt.
    val videoSurface = remember { movableContentOf { activeController: MediaController?, modifier: Modifier -> PlayerVideoSurface(activeController, modifier) } }
    val onSeekFinished = {
        seekDragValue?.let { dragged ->
            val target = PlayerSeekPolicy.seekTargetMs(dragged, displayedDurationMs)
            controller?.seekTo(target)
            displayedPositionMs = target
        }
        seekDragValue = null
    }

    if (fullscreen) {
        FullscreenPlayerLayout(
            title = displayedTitle,
            controlsVisible = controlsVisible,
            controllerReady = controller != null,
            isPlaying = isPlaying,
            seekValue = seekDragValue ?: PlayerSeekPolicy.sliderValue(displayedPositionMs, displayedDurationMs),
            seekRangeEnd = PlayerSeekPolicy.sliderRangeEnd(displayedDurationMs),
            seekEnabled = controller != null && seekable,
            spokenProgress = PlayerSeekPolicy.spokenProgress(shownPositionMs, displayedDurationMs),
            positionLabel = PlayerSeekPolicy.formatClock(shownPositionMs),
            remainingLabel = PlayerSeekPolicy.remainingLabel(shownPositionMs, displayedDurationMs),
            onToggleControls = { controlsVisible = !controlsVisible; controlsInteraction++ },
            onExit = { fullscreen = false },
            onSeekBack = { controller?.seekBack(); controlsInteraction++ },
            onPlayPause = { controller?.let { if (it.isPlaying) it.pause() else it.play() }; controlsInteraction++ },
            onSeekForward = { controller?.seekForward(); controlsInteraction++ },
            onSeekChange = { seekDragValue = it },
            onSeekFinished = { onSeekFinished(); controlsInteraction++ },
            video = { modifier -> videoSurface(controller, modifier) },
        )
    } else Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        // The player replaces the app's Scaffold, so it brings its own background, content
        // colour and system-bar insets. Without them the window background showed through
        // (dark grey in both themes), the title was black on it and Back sat under the
        // status bar (emulator, 2026-12-15).
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val videoMaxHeight = maxHeight * (if (compactScale) 0.14f else 0.30f)
        Column(Modifier.fillMaxSize().padding(top = 4.dp, bottom = 12.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.size(MidnightTransit.MinimumTouchTarget)) {
                    Icon(painterResource(R.drawable.ic_keyboard_arrow_down), contentDescription = "Back")
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_offline_pin),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                            Text(
                                if (controller == null) "Connecting…" else "Playing offline",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                // Balances the Back button so the pill stays centred.
                Spacer(Modifier.size(MidnightTransit.MinimumTouchTarget))
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .heightIn(max = videoMaxHeight)
                        .aspectRatio(PlayerLayoutPolicy.VideoAspectRatio)
                        .clip(RoundedCornerShape(VideoRadius))
                        .background(videoArtBrush()),
                ) {
                    videoSurface(controller, Modifier.fillMaxSize())
                    IconButton(
                        onClick = { controlsVisible = true; fullscreen = true },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).size(MidnightTransit.MinimumTouchTarget),
                    ) {
                        Box(Modifier.size(36.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_fullscreen), contentDescription = "Fullscreen", tint = Color.White, modifier = Modifier.size(22.dp))
                        }
                    }
                    if (subtitleSelected) {
                        Surface(
                            Modifier.align(Alignment.BottomStart).padding(10.dp),
                            shape = RoundedCornerShape(6.dp),
                            color = Color.Black.copy(alpha = 0.6f),
                        ) {
                            Text(
                                "CC · ${subtitleLabels[selectedSubtitleIndex]}",
                                Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    displayedTitle,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = if (compactScale) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                sizeLabel?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                playbackError?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                if (localSubtitleUnavailable) {
                    Text(
                        "Some local subtitles are missing or invalid. Re-download subtitles.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                PlayerSeekSlider(
                    value = seekDragValue ?: PlayerSeekPolicy.sliderValue(displayedPositionMs, displayedDurationMs),
                    rangeEnd = PlayerSeekPolicy.sliderRangeEnd(displayedDurationMs),
                    enabled = controller != null && seekable,
                    spokenProgress = PlayerSeekPolicy.spokenProgress(shownPositionMs, displayedDurationMs),
                    colors = SliderDefaults.colors(
                        inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        disabledInactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        disabledThumbColor = MaterialTheme.colorScheme.outlineVariant,
                    ),
                    onValueChange = { seekDragValue = it },
                    onValueChangeFinished = onSeekFinished,
                )
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        PlayerSeekPolicy.formatClock(shownPositionMs),
                        modifier = Modifier.semantics { contentDescription = "Position ${PlayerSeekPolicy.formatClock(shownPositionMs)}" },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    Text(
                        PlayerSeekPolicy.remainingLabel(shownPositionMs, displayedDurationMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
            ) {
                FilledTonalIconButton(onClick = { controller?.seekBack() }, enabled = controller != null, modifier = Modifier.size(SideTransportSize), colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    Icon(painterResource(R.drawable.ic_replay_10), contentDescription = "-10s", modifier = Modifier.size(30.dp))
                }
                FilledIconButton(
                    onClick = { controller?.let { if (it.isPlaying) it.pause() else it.play() } },
                    enabled = controller != null,
                    modifier = Modifier.size(PlayButtonSize),
                    shape = RoundedCornerShape(30.dp),
                ) {
                    Icon(
                        painterResource(if (isPlaying) R.drawable.ic_pause_fill1 else R.drawable.ic_play_arrow_fill1),
                        contentDescription = "Play/Pause",
                        modifier = Modifier.size(40.dp),
                    )
                }
                FilledTonalIconButton(onClick = { controller?.seekForward() }, enabled = controller != null, modifier = Modifier.size(SideTransportSize), colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    Icon(painterResource(R.drawable.ic_forward_10), contentDescription = "+10s", modifier = Modifier.size(30.dp))
                }
            }
            Spacer(Modifier.weight(1f))
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                Row(Modifier.fillMaxWidth().padding(8.dp)) {
                    PlayerSegment(
                        description = "Speed $speedText",
                        enabled = controller != null,
                        modifier = Modifier.weight(1f),
                        onClick = { val speed = DisplayFormat.nextSpeed(settings.playbackSpeed); controller?.setPlaybackSpeed(speed); onUpdateSettings { playbackSpeed = speed } },
                    ) {
                        Text(speedText, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                        Text("Speed", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                    PlayerSegment(
                        description = subtitleLabel,
                        enabled = controller != null && subtitleLabels.isNotEmpty(),
                        highlighted = subtitleSelected,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            selectedSubtitleIndex = LocalPlaybackPolicy.nextSubtitleSelection(selectedSubtitleIndex, subtitleLabels.size)
                            controller?.applySubtitleSelection(validated, selectedSubtitleIndex)
                        },
                    ) {
                        Icon(painterResource(R.drawable.ic_subtitles), contentDescription = null, modifier = Modifier.size(22.dp))
                        Text(
                            when { subtitleLabels.isEmpty() -> "Subtitles"; subtitleSelected -> subtitleLabels[selectedSubtitleIndex]; else -> "Off" },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    PlayerSegment(
                        description = audioLabel,
                        enabled = controller != null && audioLabels.size > 1,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (hasLanguages) {
                                controller?.let { active ->
                                    val next = AudioLanguagePolicy.nextSelection(languages, audioLanguageId)
                                    val change = AudioLanguagePolicy.switchTo(validated, audioLanguageId, next, active.currentPosition, active.playWhenReady)
                                    if (change is AudioSwitch.Reload) {
                                        audioLanguageId = change.selectedId
                                        active.reload(change)
                                        LocalPlaybackPolicy.persistableItemId(validated)?.let { onAudioLanguageSelected(it, change.selectedId) }
                                    }
                                }
                            } else {
                                val next = LocalPlaybackPolicy.nextAudioSelection(shownAudioIndex, audioLabels.size)
                                selectedAudioIndex = next
                                if (audioFromAsset) controller?.applyAudioSelection(validated, next)
                                else detectedAudio.getOrNull(next)?.let { controller?.selectAudioGroup(it.group) }
                            }
                        },
                    ) {
                        Icon(painterResource(R.drawable.ic_music_note), contentDescription = null, modifier = Modifier.size(22.dp))
                        Text(
                            if (audioLabels.size > 1 && shownAudioIndex in audioLabels.indices) audioLabels[shownAudioIndex] else "Audio",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        }
    }
}

/** Media3's PlayerView without its own controls; the app draws every control in Compose. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun PlayerVideoSurface(controller: MediaController?, modifier: Modifier) {
    // Media3 shows its shutter until the first frame renders; painting the soft art on
    // the shutter keeps the video area from being a black box before playback starts.
    val artColors = videoArtColors()
    AndroidView(
        modifier = modifier,
        factory = { viewContext ->
            PlayerView(viewContext).apply {
                layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                useController = false
                // Keeps the last frame up, not the shutter, while a language switch reloads.
                setKeepContentOnPlayerReset(true)
                findViewById<android.view.View>(androidx.media3.ui.R.id.exo_shutter)?.background =
                    android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.BL_TR,
                        artColors.map { it.toArgb() }.toIntArray(),
                    )
                player = controller
            }
        },
        update = { it.player = controller },
        onRelease = { it.player = null },
    )
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun PlayerSeekSlider(
    value: Float,
    rangeEnd: Float,
    enabled: Boolean,
    spokenProgress: String,
    colors: SliderColors,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    val seekInteraction = remember { MutableInteractionSource() }
    Slider(
        value = value,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        valueRange = 0f..rangeEnd,
        enabled = enabled,
        interactionSource = seekInteraction,
        thumb = {
            SliderDefaults.Thumb(
                interactionSource = seekInteraction,
                colors = colors,
                enabled = enabled,
                thumbSize = DpSize(4.dp, 22.dp),
            )
        },
        track = { state ->
            SliderDefaults.Track(
                sliderState = state,
                modifier = Modifier.height(6.dp),
                colors = colors,
                enabled = enabled,
                thumbTrackGapSize = 0.dp,
                drawStopIndicator = null,
            )
        },
        colors = colors,
        modifier = Modifier.fillMaxWidth().semantics {
            contentDescription = "Seek"
            stateDescription = spokenProgress
        },
    )
}

/**
 * Landscape fullscreen (ADR 0006): the video fills the screen, letterboxed by PlayerView, and a
 * tap shows or hides the overlay with Exit fullscreen, the transport buttons and the seek bar.
 */
@Composable
private fun FullscreenPlayerLayout(
    title: String,
    controlsVisible: Boolean,
    controllerReady: Boolean,
    isPlaying: Boolean,
    seekValue: Float,
    seekRangeEnd: Float,
    seekEnabled: Boolean,
    spokenProgress: String,
    positionLabel: String,
    remainingLabel: String,
    onToggleControls: () -> Unit,
    onExit: () -> Unit,
    onSeekBack: () -> Unit,
    onPlayPause: () -> Unit,
    onSeekForward: () -> Unit,
    onSeekChange: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    video: @Composable (Modifier) -> Unit,
) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        video(Modifier.fillMaxSize())
        Box(
            Modifier
                .matchParentSize()
                .testTag(FullscreenVideoTag)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = if (controlsVisible) "Hide controls" else "Show controls",
                    onClick = onToggleControls,
                )
                .semantics { contentDescription = "Video" },
        )
        if (controlsVisible) {
            CompositionLocalProvider(LocalContentColor provides Color.White) {
                Box(
                    Modifier.matchParentSize().background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.6f),
                            0.3f to Color.Transparent,
                            0.6f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.7f),
                        ),
                    ),
                )
                Row(
                    Modifier.fillMaxWidth().align(Alignment.TopStart).padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onExit, modifier = Modifier.size(MidnightTransit.MinimumTouchTarget)) {
                        Icon(painterResource(R.drawable.ic_fullscreen_exit), contentDescription = "Exit fullscreen")
                    }
                    Text(
                        title,
                        Modifier.weight(1f).padding(start = 4.dp, end = 16.dp),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(40.dp),
                ) {
                    val scrim = IconButtonDefaults.filledIconButtonColors(containerColor = Color.Black.copy(alpha = 0.45f), contentColor = Color.White)
                    FilledIconButton(onClick = onSeekBack, enabled = controllerReady, modifier = Modifier.size(SideTransportSize), colors = scrim) {
                        Icon(painterResource(R.drawable.ic_replay_10), contentDescription = "-10s", modifier = Modifier.size(30.dp))
                    }
                    FilledIconButton(onClick = onPlayPause, enabled = controllerReady, modifier = Modifier.size(FullscreenPlayButtonSize), colors = scrim) {
                        Icon(
                            painterResource(if (isPlaying) R.drawable.ic_pause_fill1 else R.drawable.ic_play_arrow_fill1),
                            contentDescription = "Play/Pause",
                            modifier = Modifier.size(40.dp),
                        )
                    }
                    FilledIconButton(onClick = onSeekForward, enabled = controllerReady, modifier = Modifier.size(SideTransportSize), colors = scrim) {
                        Icon(painterResource(R.drawable.ic_forward_10), contentDescription = "+10s", modifier = Modifier.size(30.dp))
                    }
                }
                Column(Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(start = 24.dp, end = 24.dp, bottom = 8.dp)) {
                    PlayerSeekSlider(
                        value = seekValue,
                        rangeEnd = seekRangeEnd,
                        enabled = seekEnabled,
                        spokenProgress = spokenProgress,
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = Color.White,
                            inactiveTrackColor = Color.White.copy(alpha = 0.3f),
                            disabledThumbColor = Color.White.copy(alpha = 0.5f),
                            disabledActiveTrackColor = Color.White.copy(alpha = 0.5f),
                            disabledInactiveTrackColor = Color.White.copy(alpha = 0.3f),
                        ),
                        onValueChange = onSeekChange,
                        onValueChangeFinished = onSeekFinished,
                    )
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            positionLabel,
                            modifier = Modifier.semantics { contentDescription = "Position $positionLabel" },
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            maxLines = 1,
                        )
                        Text(remainingLabel, style = MaterialTheme.typography.labelMedium, color = Color.White, maxLines = 1)
                    }
                }
            }
        }
    }
}

internal const val FullscreenVideoTag = "player-fullscreen-video"

/** One equal-width segment of the bottom control panel; exposed as a single button node. */
@Composable
private fun PlayerSegment(
    description: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onClick: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    CompositionLocalProvider(LocalContentColor provides if (highlighted) colors.onSecondaryContainer else colors.onSurface) {
        Column(
            modifier
                .clip(RoundedCornerShape(20.dp))
                .background(if (highlighted) colors.secondaryContainer else Color.Transparent)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = description }
                .sizeIn(minHeight = SegmentMinHeight)
                .padding(horizontal = 4.dp, vertical = 8.dp)
                .alpha(if (enabled) 1f else 0.38f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            content = content,
        )
    }
}

private const val LargeFontScale = 1.5f
private val SideTransportSize = 56.dp
private val PlayButtonSize = 88.dp
private val FullscreenPlayButtonSize = 72.dp
private val SegmentMinHeight = 64.dp
private val VideoRadius = 24.dp

internal fun subtitleControlLabel(labels: List<String>, selectedIndex: Int): String = when { labels.isEmpty() -> "Subtitles"; selectedIndex in labels.indices -> "Subtitles: ${labels[selectedIndex]}"; else -> "Subtitles: Off" }
internal fun audioControlLabel(labels: List<String>, selectedIndex: Int): String = when { labels.isEmpty() -> "Audio"; selectedIndex in labels.indices -> "Audio: ${labels[selectedIndex]}"; else -> "Audio" }
private fun MediaController.applySubtitleSelection(asset: LocalPlaybackAsset, selectedIndex: Int) {
    val builder = trackSelectionParameters.buildUpon()
    if (selectedIndex !in asset.subtitleTracks.indices) {
        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
    } else {
        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        builder.setPreferredTextLanguage(asset.subtitleTracks[selectedIndex].language)
    }
    trackSelectionParameters = builder.build()
}
/**
 * Loads the video again with another audio file, at the same position. Speed and the subtitle
 * choice are settings of the session player, so they carry over by themselves.
 */
private fun MediaController.reload(change: AudioSwitch.Reload) {
    setMediaItem(LocalPlaybackPolicy.mediaItemFor(change.asset), change.asset.startPositionMs)
    playWhenReady = change.play
    prepare()
}
/** An audio track found in the playing media: its Media3 group (for an exact selection) and label. */
private class DetectedAudio(val group: Tracks.Group, val label: String)

/**
 * Selects exactly this audio track on the session player. Unlike a preferred language, this also
 * tells apart tracks that have no language or share one.
 */
private fun MediaController.selectAudioGroup(group: Tracks.Group) {
    trackSelectionParameters = trackSelectionParameters.buildUpon()
        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(0)))
        .build()
}
private fun MediaController.applyAudioSelection(asset: LocalPlaybackAsset, selectedIndex: Int) {
    val language = asset.audioTracks.getOrNull(selectedIndex)?.language?.takeIf { it.isNotBlank() } ?: return
    trackSelectionParameters = trackSelectionParameters.buildUpon()
        .setPreferredAudioLanguage(language)
        .build()
}
private fun playbackPersistenceExecutor(): ExecutorService = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "offline-yt-playback-position").apply { isDaemon = true } }
private fun MediaController.knownPositionMs(): Long = currentPosition.coerceAtLeast(0L)
private fun MediaController.knownDurationMs(): Long? = duration.takeIf { value -> value > 0L && value != C.TIME_UNSET }

/**
 * Deep blue-to-teal art shown until video frames render. Like a video frame it is the same in
 * light and dark themes (the design's #2B4F8C / #3F7C76 glows on a dark base).
 */
@Composable
private fun videoArtColors(): List<Color> = listOf(Color(0xFF2B4F8C), Color(0xFF223443), Color(0xFF3F7C76))

@Composable
private fun videoArtBrush(): Brush = Brush.linearGradient(videoArtColors())

/** Where (and whether) the player starts the asset when it connects to the session. */
internal object PlayerResumePolicy {
    data class Resume(val startPositionMs: Long, val play: Boolean)

    /**
     * A first open starts at the asset's start position and plays. A screen restored after
     * Activity recreation resumes at the position it last showed, playing only if it was.
     */
    fun resumeFor(started: Boolean, savedPositionMs: Long, wasPlaying: Boolean, initialStartMs: Long): Resume =
        if (started) Resume(savedPositionMs.coerceAtLeast(0L), wasPlaying) else Resume(initialStartMs, true)
}
