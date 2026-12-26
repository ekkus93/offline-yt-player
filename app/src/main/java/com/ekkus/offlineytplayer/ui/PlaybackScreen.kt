package com.ekkus.offlineytplayer.ui

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.produceState
import androidx.compose.foundation.Image
import android.graphics.Bitmap
import android.content.ComponentName
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.FilledIconButton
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
import androidx.compose.material3.SliderState
import androidx.compose.material3.SliderColors
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.movableContentOf
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.delay
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.alpha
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
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.ekkus.offlineytplayer.coregateway.AppPlaybackPositionGateway
import com.ekkus.offlineytplayer.playback.AudioFileCheck
import com.ekkus.offlineytplayer.playback.AudioLanguageEntry
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiPlaybackPositionGateway
import com.ekkus.offlineytplayer.playback.DetectedAudioInfo
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.LocalSubtitleTrack
import com.ekkus.offlineytplayer.playback.LocalPlaybackPolicy
import com.ekkus.offlineytplayer.playback.PlaybackSessionService
import com.ekkus.offlineytplayer.settings.AppSettingsMutation
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.shadow.Shadow as DropShadow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.sp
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
import com.ekkus.offlineytplayer.playback.AudioTrackKey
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
    rememberedAudioLanguageId: AudioTrackKey? = null,
    onAudioLanguageSelected: (itemId: String, audio: AudioTrackKey) -> Unit = { _, _ -> },
    // What the Library knows about the video and the media does not: its thumbnail, which gives
    // the screen its glow, and the quality that was downloaded.
    artworkPath: String? = null,
    quality: String? = null,
    // What the Library stores of the video's subtitles now; null when it cannot say.
    librarySubtitles: List<LocalSubtitleTrack>? = null,
    onBack: () -> Unit,
) {
    val validated = remember(asset, librarySubtitles) {
        LocalPlaybackPolicy.validate(librarySubtitles?.let { asset.copy(subtitleTracks = it) } ?: asset)
    }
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
    // Languages whose file turned out to be unplayable during this viewing; the Library's
    // Audio languages page is where they are repaired.
    var unusableAudio by rememberSaveable(asset) { mutableStateOf(HashSet<AudioTrackKey>()) }
    // Set after the player failed on a merged source: reload one file at a time from then on.
    var reloadOnly by rememberSaveable(asset) { mutableStateOf(false) }
    var switchingAudio by remember(asset) { mutableStateOf(false) }
    val offeredLanguages = languages.filter { it.isOriginal || it.id !in unusableAudio }
    val audioLabels = when {
        hasLanguages -> offeredLanguages.map { it.label }
        audioFromAsset -> assetAudioLabels
        else -> detectedAudio.map { it.label }
    }
    // Saved, with the position, play state and fullscreen below, so a recreated Activity
    // (dark mode, font size, language) carries on where the viewer was instead of
    // restarting from the asset's start position with default tracks.
    // Kept by file, so a track added or removed beside it does not move the choice. Null is Off.
    var selectedSubtitlePath by rememberSaveable(asset) { mutableStateOf(validated.subtitleTracks.firstOrNull()?.path) }
    val selectedSubtitleIndex = validated.subtitleTracks.indexOfFirst { it.path == selectedSubtitlePath }
    var selectedAudioIndex by rememberSaveable(asset) { mutableIntStateOf(if (assetAudioLabels.isEmpty()) -1 else 0) }
    var controller by remember(asset) { mutableStateOf<MediaController?>(null) }
    var displayedTitle by remember(asset) { mutableStateOf(validated.title) }
    var mediaReady by remember(asset) { mutableStateOf(false) }
    var playbackError by remember(asset) { mutableStateOf<String?>(null) }
    var displayedPositionMs by rememberSaveable(asset) { mutableLongStateOf(validated.startPositionMs) }
    var displayedDurationMs by remember(asset) { mutableStateOf<Long?>(null) }
    // What the viewer has asked for, not whether sound is coming out this instant: the player
    // also loads with playback wanted (a language switch, a seek), and the button must still
    // offer Pause then. A recreated screen carries on from this too.
    var showsPause by rememberSaveable(asset) { mutableStateOf(false) }
    // True once this player has started the asset; a restored screen then resumes it.
    var started by rememberSaveable(asset) { mutableStateOf(false) }
    var playbackEnded by remember(asset) { mutableStateOf(false) }

    // True while a merged item is held paused for its language; a tap then would be undone.
    var awaitingSelection by remember(asset) { mutableStateOf(false) }
    // The effect below owns the player, so it supplies what the Audio control does.
    val languageChange = remember(asset) { AudioLanguageChange() }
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
            wasPlaying = showsPause,
            initialStartMs = if (settings.rememberPlaybackPosition) LocalPlaybackPolicy.restoredStartPosition(validated.startPositionMs) else 0L,
        )
        val configuredStartPositionMs = resume.startPositionMs
        var connection: MediaController? = null
        languageChange.value = null
        // Set once this video has been handed to the player; until then its position is another's.
        var acquiredController: MediaController? = null
        var disposed = false
        var lastSavedPositionMs = configuredStartPositionMs
        // A merged item is held paused until the wanted language is the selected track:
        // left to itself Media3 may start with another one.
        awaitingSelection = false
        var playAfterSelection = false

        fun persistPlaybackPosition(finalTransition: Boolean) {
            if (!settings.rememberPlaybackPosition) return
            val itemId = persistableItemId ?: return
            val activeController = acquiredController ?: return
            val durationMs = activeController.knownDurationMs()
            val currentPositionMs = activeController.knownPositionMs()
            val persistedPositionMs = if (durationMs == null) currentPositionMs else LocalPlaybackPolicy.persistedPositionForStop(currentPositionMs, durationMs)
            if (!finalTransition && durationMs != null && !LocalPlaybackPolicy.shouldPersistPosition(lastSavedPositionMs, currentPositionMs, durationMs, ended = activeController.playbackState == androidx.media3.common.Player.STATE_ENDED)) return
            lastSavedPositionMs = persistedPositionMs
            persistenceExecutor.execute { positionGatewayFactory(databasePath).use { gateway -> gateway.savePlaybackPosition(itemId, persistedPositionMs, durationMs) } }
        }

        val periodicSaver = object : Runnable { override fun run() { if (disposed) return; persistPlaybackPosition(false); mainHandler.postDelayed(this, LocalPlaybackPolicy.PositionPersistCadenceMs) } }
        // The same question the Play/Pause tap asks, so the icon always shows what a tap will do.
        fun showWhatATapDoes(player: Player) {
            showsPause = if (awaitingSelection) playAfterSelection else player.offersPause()
        }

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
                    showWhatATapDoes(active)
                    playbackEnded = active.playbackState == androidx.media3.common.Player.STATE_ENDED
                    displayedTitle = active.currentMediaItem?.mediaMetadata?.title?.toString()
                        ?.takeIf { it.isNotBlank() } ?: validated.title
                }
                mainHandler.postDelayed(this, 250L)
            }
        }

        fun offered(): List<AudioLanguageEntry> = languages.filter { it.isOriginal || it.id !in unusableAudio }

        /** Hands the video to the player with the selected language, merged where it can be. */
        fun load(player: MediaController, positionMs: Long, play: Boolean) {
            player.clearAudioOverrides()
            val together = if (reloadOnly) emptyList() else AudioLanguagePolicy.loadedTogether(offered())
            awaitingSelection = together.isNotEmpty()
            if (awaitingSelection) {
                playAfterSelection = play
                player.pause()
                player.setMediaItem(LocalPlaybackPolicy.mergedMediaItemFor(validated, together.map { checkNotNull(it.path) }), positionMs)
            } else {
                player.setMediaItem(LocalPlaybackPolicy.mediaItemFor(AudioLanguagePolicy.assetPlaying(validated, audioLanguageId)), positionMs)
            }
        }

        /** Today's way of changing language, and the way out of a merged source that failed. */
        fun reload(player: MediaController, change: AudioSwitch.Reload) {
            awaitingSelection = false
            player.clearAudioOverrides()
            player.reload(change)
            // After the player has been told, so that its old ready state cannot clear this.
            switchingAudio = true
        }

        fun reloadSelected(player: MediaController, positionMs: Long, play: Boolean) {
            reloadOnly = true
            val asset = AudioLanguagePolicy.assetPlaying(validated, audioLanguageId)
            reload(player, AudioSwitch.Reload(audioLanguageId, asset.copy(startPositionMs = positionMs.coerceAtLeast(0L)), play))
        }

        fun settleSelection(player: MediaController) {
            if (!awaitingSelection) return
            val item = player.currentMediaItem?.takeIf(LocalPlaybackPolicy::isMergedAudio) ?: return
            val wanted = player.audioGroupFor(item, languages.firstOrNull { it.id == audioLanguageId }?.path)
            val ready = player.playbackState == Player.STATE_READY
            if (wanted == null) {
                // Ready, and the tracks still are not one per file.
                if (ready) reloadSelected(player, player.currentPosition, playAfterSelection)
            } else if (wanted.mediaTrackGroup !in player.trackSelectionParameters.overrides) {
                player.selectAudioGroup(wanted)
            } else if (ready && wanted.isSelected) {
                awaitingSelection = false
                if (playAfterSelection) player.play()
            }
        }

        /** The Audio control: the next language whose file is still there. */
        fun changeLanguage(player: MediaController) {
            val choices = offered()
            val at = choices.indexOfFirst { it.id == audioLanguageId }.coerceAtLeast(0)
            val others = (1 until choices.size).map { choices[(at + it) % choices.size] }
            // A file removed since the video was opened is dropped, not selected.
            val gone = others.takeWhile { !it.isOriginal && !hasContent(checkNotNull(it.path)) }
            if (gone.isNotEmpty()) unusableAudio = HashSet(unusableAudio + gone.map { it.id })
            val next = others.getOrNull(gone.size) ?: return
            val item = player.currentMediaItem ?: return
            val play = if (awaitingSelection) playAfterSelection else player.playWhenReady
            val position = player.currentPosition
            val loadedPaths = LocalPlaybackPolicy.mergedAudioPaths(item)
            val loaded = choices.filter { it.path in loadedPaths }.map { it.id }
            when (val change = AudioLanguagePolicy.switchTo(validated, audioLanguageId, next.id, position, play, loaded)) {
                AudioSwitch.Keep -> return
                is AudioSwitch.Select -> {
                    audioLanguageId = change.selectedId
                    val group = player.audioGroupFor(item, next.path)
                    if (group == null) reloadSelected(player, position, play) else player.selectAudioGroup(group)
                }
                is AudioSwitch.Reload -> {
                    audioLanguageId = change.selectedId
                    reload(player, change)
                }
            }
            persistableItemId?.let { onAudioLanguageSelected(it, audioLanguageId) }
        }

        fun open(connected: MediaController) {
            if (offered().none { it.id == audioLanguageId }) audioLanguageId = AudioTrackKey.Original
            acquiredController = connected
            languageChange.value = { changeLanguage(connected) }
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
                override fun onTracksChanged(tracks: Tracks) {
                    refreshDetectedAudio(tracks)
                    val shown = validated.subtitleTracks.indexOfFirst { it.path == selectedSubtitlePath }
                    if (!disposed && shown >= 0) connected.applySubtitleSelection(validated, shown)
                }

                override fun onEvents(player: Player, events: Player.Events) {
                    if (disposed) return
                    settleSelection(connected)
                    if (connected.playbackState == Player.STATE_READY) switchingAudio = false
                    showWhatATapDoes(connected)
                }

                // A language file that will not play fails the whole merged source, so first load
                // the selected one alone, and failing that the original (ADR 0008). The
                // remembered choice is left alone.
                override fun onPlayerError(error: PlaybackException) {
                    if (disposed) return
                    switchingAudio = false
                    val play = if (awaitingSelection) playAfterSelection else connected.playWhenReady
                    if (connected.currentMediaItem?.let(LocalPlaybackPolicy::isMergedAudio) == true) {
                        reloadSelected(connected, connected.currentPosition, play)
                        return
                    }
                    val failed = audioLanguageId
                    val fallback = AudioLanguagePolicy.switchTo(validated, failed, AudioTrackKey.Original, connected.currentPosition, play)
                    if (fallback !is AudioSwitch.Reload) return
                    unusableAudio = HashSet(unusableAudio + failed)
                    audioLanguageId = fallback.selectedId
                    reload(connected, fallback)
                }
            })
            load(connected, configuredStartPositionMs, resume.play)
            connected.setPlaybackSpeed(settings.playbackSpeed)
            connected.applySubtitleSelection(validated, selectedSubtitleIndex)
            if (started && !hasLanguages) connected.applyAudioSelection(validated, selectedAudioIndex)
            refreshDetectedAudio(connected.currentTracks)
            connected.prepare()
            if (resume.play && !awaitingSelection) connected.play()
            started = true
            controller = connected
            mainHandler.post(uiTicker)
            if (settings.rememberPlaybackPosition) {
                mainHandler.postDelayed(periodicSaver, LocalPlaybackPolicy.PositionPersistCadenceMs)
            }
        }

        future.addListener({
            if (future.isCancelled) return@addListener
            val connected = runCatching { future.get() }.getOrNull() ?: return@addListener
            connection = connected
            // Previews without a Library item use absent files on purpose.
            if (!hasLanguages || persistableItemId == null) {
                open(connected)
                return@addListener
            }
            persistenceExecutor.execute {
                val bad = languages.filter { !it.isOriginal && !AudioFileCheck.isPlayableAudio(checkNotNull(it.path)) }.map { it.id }
                mainHandler.post {
                    if (disposed) return@post
                    unusableAudio = HashSet(unusableAudio + bad)
                    open(connected)
                }
            }
        }, mainExecutor)
        onDispose { disposed = true; mainHandler.removeCallbacks(periodicSaver); mainHandler.removeCallbacks(uiTicker); persistPlaybackPosition(true); future.cancel(true); if (controller === connection) controller = null; connection?.release(); persistenceExecutor.shutdown() }
    }

    // Only a switch that takes noticeably long says so; the last frame stays up meanwhile.
    val showSwitchingHint = rememberLastingLongerThan(switchingAudio, SwitchingHintDelayMs)

    val controlsReady = controller != null && !awaitingSelection
    val largeText = isLargeText()
    val largestText = isLargestText()
    val mediaBytes = remember(validated) { PlayerSeekPolicy.mediaBytesOnDevice(validated) }
    val glow = rememberPlayerGlow(artworkPath)
    var seekDragValue by remember(asset) { mutableStateOf<Float?>(null) }
    val seekable = PlayerSeekPolicy.isSeekable(displayedDurationMs)
    val shownPositionMs = seekDragValue?.let { PlayerSeekPolicy.seekTargetMs(it, displayedDurationMs) }
        ?: PlayerSeekPolicy.shownPositionMs(displayedPositionMs, displayedDurationMs)
    val subtitleSelected = selectedSubtitleIndex in subtitleLabels.indices
    val subtitleLabel = subtitleControlLabel(subtitleLabels, selectedSubtitleIndex)
    // With detected tracks and no choice made yet, show what the player is actually playing.
    val shownAudioIndex = when {
        hasLanguages -> offeredLanguages.indexOfFirst { it.id == audioLanguageId }
        audioFromAsset || selectedAudioIndex in detectedAudio.indices -> selectedAudioIndex
        else -> detectedAudio.indexOfFirst { it.group.isSelected }.coerceAtLeast(0)
    }
    val audioLabel = audioControlLabel(audioLabels, shownAudioIndex)
    val speedText = PlayerSeekPolicy.speedLabel(settings.playbackSpeed)

    // Fullscreen (ADR 0006): landscape with hidden system bars while on; Back, Exit fullscreen,
    // leaving the Player and the end of playback all return to the portrait Player.
    // There is no picture to turn the phone for when the video is audio alone.
    var fullscreen by rememberSaveable(asset) { mutableStateOf(initialFullscreen && !validated.audioOnly) }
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
    val autoHide = fullscreen && FullscreenControlsPolicy.shouldAutoHide(controlsVisible, showsPause, seekDragValue != null, touchExploration)
    LaunchedEffect(autoHide, controlsInteraction) {
        if (autoHide) {
            delay(FullscreenControlsPolicy.AutoHideDelayMs)
            controlsVisible = false
        }
    }
    // The same PlayerView moves between the portrait and fullscreen layouts, so the video
    // surface (and the frame on it) is kept rather than rebuilt.
    val videoSurface = remember(validated.audioOnly) {
        movableContentOf { activeController: MediaController?, modifier: Modifier -> PlayerVideoSurface(activeController, modifier, validated.audioOnly) }
    }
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
            controllerReady = controlsReady,
            showsPause = showsPause,
            seekValue = seekDragValue ?: PlayerSeekPolicy.sliderValue(displayedPositionMs, displayedDurationMs),
            seekRangeEnd = PlayerSeekPolicy.sliderRangeEnd(displayedDurationMs),
            seekEnabled = controlsReady && seekable,
            spokenProgress = PlayerSeekPolicy.spokenProgress(shownPositionMs, displayedDurationMs),
            positionLabel = PlayerSeekPolicy.formatClock(shownPositionMs),
            remainingLabel = PlayerSeekPolicy.remainingLabel(shownPositionMs, displayedDurationMs),
            onToggleControls = { controlsVisible = !controlsVisible; controlsInteraction++ },
            onExit = { fullscreen = false },
            onSeekBack = { controller?.seekBack(); controlsInteraction++ },
            onPlayPause = { controller?.tapPlayPause(); controlsInteraction++ },
            onSeekForward = { controller?.seekForward(); controlsInteraction++ },
            onSeekChange = { seekDragValue = it },
            onSeekFinished = { onSeekFinished(); controlsInteraction++ },
            video = { modifier ->
                videoSurface(controller, modifier)
                if (showSwitchingHint) SwitchingAudioHint()
            },
        )
    } else Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        // The player replaces the app's Scaffold, so it brings its own background, content
        // colour and system-bar insets. Without them the window background showed through
        // (dark grey in both themes), the title was black on it and Back sat under the
        // status bar (emulator, 2026-12-15).
        BoxWithConstraints(Modifier.fillMaxSize().playerGlow(glow, !isLightGround()).safeDrawingPadding()) {
        // The video keeps the full width at every text size; on a short screen it loses height.
        val videoHeight = (maxWidth - 32.dp) / PlayerLayoutPolicy.VideoAspectRatio
        val side = when { largestText -> 16.dp; largeText -> 20.dp; else -> 24.dp }
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(
                    start = if (largeText) 12.dp else 16.dp,
                    end = if (largeText) 12.dp else 16.dp,
                    top = when { largestText -> 6.dp; largeText -> 8.dp; else -> 12.dp },
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlayerRoundButton(painterResource(R.drawable.ic_arrow_back), "Back", onBack)
                // The approved largest-text layout drops the state to make room.
                if (largestText) Spacer(Modifier.weight(1f)) else PlayerState(controlsReady, Modifier.weight(1f))
                if (validated.audioOnly) {
                    Spacer(Modifier.size(MidnightTransit.MinimumTouchTarget))
                } else {
                    PlayerRoundButton(painterResource(R.drawable.ic_fullscreen), "Fullscreen", { controlsVisible = true; fullscreen = true })
                }
            }
            // Everything above the choices. The video is measured last and takes what the rest leaves.
            Column(Modifier.weight(1f).fillMaxWidth()) {
                Box(
                    Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = when { largestText -> 4.dp; largeText -> 8.dp; else -> 14.dp })
                        .height(videoHeight)
                        .dropShadow(
                            RoundedCornerShape(VideoRadius),
                            DropShadow(radius = 48.dp, color = glow.copy(alpha = if (!isLightGround()) 0.55f else 0.4f), offset = DpOffset(0.dp, 16.dp)),
                        )
                        .clip(RoundedCornerShape(VideoRadius))
                        .background(videoArtBrush()),
                ) {
                    // Behind the player view, which then draws only the subtitles.
                    if (validated.audioOnly) AudioOnlyPanel(artworkPath, Modifier.fillMaxSize())
                    videoSurface(controller, Modifier.fillMaxSize())
                    if (showSwitchingHint) SwitchingAudioHint(Modifier.align(Alignment.TopCenter))
                }
                Column(
                    Modifier.fillMaxWidth().padding(start = side, end = side, top = when { largestText -> 6.dp; largeText -> 14.dp; else -> 28.dp }),
                ) {
                    val titleStyle = MaterialTheme.typography.headlineMedium
                    Text(
                        displayedTitle,
                        style = when {
                            largestText -> titleStyle.copy(fontSize = 26.sp, lineHeight = 30.sp)
                            largeText -> titleStyle.copy(fontSize = 24.sp, lineHeight = 27.sp)
                            else -> titleStyle.copy(fontSize = 32.sp, lineHeight = 36.sp, letterSpacing = (-0.5).sp)
                        },
                        maxLines = if (largestText) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // The approved large-text layout drops this line to make room.
                    playerDetailLine(quality, mediaBytes)?.takeUnless { largeText }?.let {
                        Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                Column(
                    Modifier.fillMaxWidth().padding(start = side, end = side, top = when { largestText -> 0.dp; largeText -> 10.dp; else -> 26.dp }),
                ) {
                    val seekColor = if (!isLightGround()) Color.White else MaterialTheme.colorScheme.primary
                    Box(Modifier.occupyHeight(24.dp)) {
                        PlayerSeekSlider(
                            value = seekDragValue ?: PlayerSeekPolicy.sliderValue(displayedPositionMs, displayedDurationMs),
                            rangeEnd = PlayerSeekPolicy.sliderRangeEnd(displayedDurationMs),
                            enabled = controlsReady && seekable,
                            spokenProgress = PlayerSeekPolicy.spokenProgress(shownPositionMs, displayedDurationMs),
                            colors = SliderDefaults.colors(
                                thumbColor = seekColor,
                                inactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f),
                                disabledInactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f),
                                disabledThumbColor = MaterialTheme.colorScheme.outline,
                            ),
                            thumbWidth = 6.dp,
                            trackHeight = 4.dp,
                            onValueChange = { seekDragValue = it },
                            onValueChangeFinished = onSeekFinished,
                        )
                    }
                    Row(Modifier.fillMaxWidth().padding(top = if (largeText) 0.dp else 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        val timeStyle = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
                        Text(
                            PlayerSeekPolicy.formatClock(shownPositionMs),
                            modifier = Modifier.semantics { contentDescription = "Position ${PlayerSeekPolicy.formatClock(shownPositionMs)}" },
                            style = timeStyle,
                            maxLines = 1,
                        )
                        Text(
                            playerLengthLabel(displayedDurationMs),
                            style = timeStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                val transportTop = Modifier.padding(top = when { largestText -> 2.dp; largeText -> 8.dp; else -> 26.dp })
                val seekBack = { controller?.seekBack(); Unit }
                val playPause = { controller?.tapPlayPause(); Unit }
                val seekForward = { controller?.seekForward(); Unit }
                if (largeText) {
                    ProgramCompactTransportRow(showsPause, seekBack, playPause, seekForward, transportTop, enabled = controlsReady)
                } else {
                    ProgramTransportRow(showsPause, seekBack, playPause, seekForward, transportTop, enabled = controlsReady)
                }
            }
            val choices = listOf(
                ProgramChoice(
                    label = "Speed",
                    value = speedText,
                    description = "Speed $speedText",
                    enabled = controlsReady,
                    weight = 0.8f,
                    onClick = { val speed = DisplayFormat.nextSpeed(settings.playbackSpeed); controller?.setPlaybackSpeed(speed); onUpdateSettings { playbackSpeed = speed } },
                ),
                ProgramChoice(
                    label = "Subtitles",
                    value = when { subtitleLabels.isEmpty() -> "None"; subtitleSelected -> subtitleLabels[selectedSubtitleIndex]; else -> "Off" },
                    description = subtitleLabel,
                    enabled = controlsReady && subtitleLabels.isNotEmpty(),
                    onClick = {
                        val next = LocalPlaybackPolicy.nextSubtitleSelection(selectedSubtitleIndex, subtitleLabels.size)
                        selectedSubtitlePath = validated.subtitleTracks.getOrNull(next)?.path
                        controller?.applySubtitleSelection(validated, next)
                    },
                ),
                ProgramChoice(
                    label = "Audio",
                    value = audioLabels.getOrNull(shownAudioIndex) ?: "Default",
                    description = audioLabel,
                    enabled = controlsReady && audioLabels.size > 1,
                    weight = 1.2f,
                    onClick = {
                        if (hasLanguages) {
                            languageChange.value?.invoke()
                        } else {
                            val next = LocalPlaybackPolicy.nextAudioSelection(shownAudioIndex, audioLabels.size)
                            selectedAudioIndex = next
                            if (audioFromAsset) controller?.applyAudioSelection(validated, next)
                            else detectedAudio.getOrNull(next)?.let { controller?.selectAudioGroup(it.group) }
                        }
                    },
                ),
            )
            val choicesPlace = Modifier.padding(
                start = 16.dp,
                end = 16.dp,
                top = 4.dp,
                bottom = when { largestText -> 6.dp; largeText -> 10.dp; else -> 24.dp },
            )
            if (largeText) {
                ProgramChevronChoiceList(choices, choicesPlace)
            } else {
                ProgramChoiceGroup(choices = choices, stacked = false, modifier = choicesPlace)
            }
        }
        }
    }
}

/** Media3's PlayerView without its own controls; the app draws every control in Compose. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun PlayerVideoSurface(controller: MediaController?, modifier: Modifier, audioOnly: Boolean) {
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
                if (audioOnly) {
                    videoSurfaceView?.visibility = android.view.View.GONE
                    artworkDisplayMode = PlayerView.ARTWORK_DISPLAY_MODE_OFF
                    findViewById<android.view.View>(androidx.media3.ui.R.id.exo_shutter)?.background = null
                }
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
    thumbWidth: Dp = 4.dp,
    trackHeight: Dp = 6.dp,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    val seekInteraction = remember { MutableInteractionSource() }
    // Material 3 1.5 takes custom thumbs and tracks only with a SliderState.
    val sliderState = remember(rangeEnd) { SliderState(value, 0, 0f..rangeEnd) }
    sliderState.value = value
    Slider(
        state = sliderState,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        enabled = enabled,
        interactionSource = seekInteraction,
        thumb = {
            SliderDefaults.Thumb(
                interactionSource = seekInteraction,
                colors = colors,
                enabled = enabled,
                thumbSize = DpSize(thumbWidth, 22.dp),
            )
        },
        track = { state ->
            SliderDefaults.Track(
                sliderState = state,
                modifier = Modifier.height(trackHeight),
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
    showsPause: Boolean,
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
                            painterResource(if (showsPause) R.drawable.ic_pause_fill1 else R.drawable.ic_play_arrow_fill1),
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

private val SideTransportSize = 56.dp
private val FullscreenPlayButtonSize = 72.dp
private val VideoRadius = 14.dp

internal fun subtitleControlLabel(labels: List<String>, selectedIndex: Int): String = when { labels.isEmpty() -> "Subtitles"; selectedIndex in labels.indices -> "Subtitles: ${labels[selectedIndex]}"; else -> "Subtitles: Off" }
internal fun audioControlLabel(labels: List<String>, selectedIndex: Int): String = when { labels.isEmpty() -> "Audio"; selectedIndex in labels.indices -> "Audio: ${labels[selectedIndex]}"; else -> "Audio" }
private fun MediaController.applySubtitleSelection(asset: LocalPlaybackAsset, selectedIndex: Int) {
    val builder = trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
    if (selectedIndex !in asset.subtitleTracks.indices) {
        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
    } else {
        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        val wanted = asset.subtitleTracks[selectedIndex]
        builder.setPreferredTextLanguage(wanted.language)
        // A language alone cannot tell written and generated subtitles of it apart.
        if (asset.subtitleTracks.count { it.language == wanted.language } > 1) {
            val label = LocalPlaybackPolicy.availableSubtitleLabels(asset)[selectedIndex]
            currentTracks.groups.firstOrNull {
                it.type == C.TRACK_TYPE_TEXT && it.length > 0 && it.getTrackFormat(0).label == label
            }?.let { builder.setOverrideForType(TrackSelectionOverride(it.mediaTrackGroup, listOf(0))) }
        }
    }
    val parameters = builder.build()
    if (parameters != trackSelectionParameters) trackSelectionParameters = parameters
}
/**
 * True when the Play/Pause button pauses: playback is wanted and can go on, loading or not.
 * Media3's own notification and headset button decide the same way.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun Player.offersPause(): Boolean = !Util.shouldShowPlayButton(this)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun Player.tapPlayPause() {
    Util.handlePlayPauseButtonAction(this)
}

private class AudioLanguageChange(var value: (() -> Unit)? = null)

internal const val SwitchingHintDelayMs = 300L

/** True once [condition] has held for [delayMs], and until it stops holding. */
@Composable
internal fun rememberLastingLongerThan(condition: Boolean, delayMs: Long): Boolean {
    var lasted by remember { mutableStateOf(false) }
    LaunchedEffect(condition) {
        lasted = false
        if (condition) {
            delay(delayMs)
            lasted = true
        }
    }
    return condition && lasted
}

private fun hasContent(path: String): Boolean = java.io.File(path).let { it.isFile && it.canRead() && it.length() > 0L }

/** Audio choices belong to the session player and would otherwise outlive their video. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun MediaController.clearAudioOverrides() {
    if (trackSelectionParameters.overrides.keys.none { it.type == C.TRACK_TYPE_AUDIO }) return
    trackSelectionParameters = trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_AUDIO).build()
}

/** The audio track of the merged [item] that plays [path]; null unless the tracks match the files. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun MediaController.audioGroupFor(item: MediaItem, path: String?): Tracks.Group? {
    val file = LocalPlaybackPolicy.mergedAudioPaths(item).indexOf(path).takeIf { it >= 0 } ?: return null
    val groups = currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
    val order = LocalPlaybackPolicy.mergedGroupOrder(item, groups.map { it.mediaTrackGroup.id }) ?: return null
    return groups[order[file]].takeIf { it.isSupported }
}

/** Shown over the picture when changing language means loading the video again and takes a while. */
@Composable
private fun SwitchingAudioHint(modifier: Modifier = Modifier) {
    Text(
        "Switching audio…",
        modifier
            .padding(8.dp)
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelMedium,
        color = Color.White,
    )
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

/**
 * What stands where the picture would be for an item with no video: its thumbnail, or a plain
 * panel that says so.
 */
@Composable
private fun AudioOnlyPanel(artworkPath: String?, modifier: Modifier) {
    val artwork by produceState<Bitmap?>(null, artworkPath) {
        value = artworkPath?.let { withContext(Dispatchers.IO) { decodeLibraryThumbnail(it) } }
    }
    Box(modifier.semantics { contentDescription = AudioOnlyLabel }, contentAlignment = Alignment.Center) {
        val bitmap = artwork
        if (bitmap == null) {
            Text(AudioOnlyLabel, style = MaterialTheme.typography.titleMedium, color = Color.White)
        } else {
            Image(bitmap.asImageBitmap(), contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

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
