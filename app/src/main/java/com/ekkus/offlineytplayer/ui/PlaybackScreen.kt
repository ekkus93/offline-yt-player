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
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.ekkus.offlineytplayer.coregateway.AppPlaybackPositionGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiPlaybackPositionGateway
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.ekkus.offlineytplayer.R

internal object PlayerLayoutPolicy {
    const val VideoAspectRatio = 16f / 9f
    const val PrimaryTransportActions = 3
    const val SecondaryControlActions = 3
}

@Composable
internal fun PortraitPlayerScreen(
    asset: LocalPlaybackAsset,
    settings: AppSettingsSnapshot,
    onUpdateSettings: (AppSettingsMutation.() -> Unit) -> Unit,
    positionGatewayFactory: (databasePath: String) -> AppPlaybackPositionGateway = GeneratedUniffiPlaybackPositionGateway::open,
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
    val audioLabels = remember(validated) { LocalPlaybackPolicy.availableAudioLabels(validated) }
    var selectedSubtitleIndex by remember(validated) { mutableIntStateOf(if (subtitleLabels.isEmpty()) -1 else 0) }
    var selectedAudioIndex by remember(validated) { mutableIntStateOf(if (audioLabels.isEmpty()) -1 else 0) }
    var controller by remember(asset) { mutableStateOf<MediaController?>(null) }
    var displayedTitle by remember(asset) { mutableStateOf(validated.title) }
    var mediaReady by remember(asset) { mutableStateOf(false) }
    var playbackError by remember(asset) { mutableStateOf<String?>(null) }
    var displayedPositionMs by remember(asset) { mutableLongStateOf(validated.startPositionMs) }

    DisposableEffect(context, validated.videoPath, validated.audioPath, validated.subtitleTracks, validated.audioTracks, validated.startPositionMs, validated.itemId, settings.rememberPlaybackPosition) {
        val token = SessionToken(context, ComponentName(context, PlaybackSessionService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        val mainHandler = Handler(Looper.getMainLooper())
        val mainExecutor = Executor { command -> mainHandler.post(command) }
        val persistenceExecutor = playbackPersistenceExecutor()
        val databasePath = java.io.File(context.filesDir, "offline-yt-player.sqlite3").absolutePath
        val persistableItemId = LocalPlaybackPolicy.persistableItemId(validated)
        val configuredStartPositionMs = if (settings.rememberPlaybackPosition) LocalPlaybackPolicy.restoredStartPosition(validated.startPositionMs) else 0L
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
                    displayedTitle = active.currentMediaItem?.mediaMetadata?.title?.toString()
                        ?.takeIf { it.isNotBlank() } ?: validated.title
                }
                mainHandler.postDelayed(this, 250L)
            }
        }
        future.addListener({ if (!future.isCancelled) { runCatching { future.get() }.getOrNull()?.let { connected -> acquiredController = connected; connected.setMediaItem(LocalPlaybackPolicy.mediaItemFor(validated), configuredStartPositionMs); connected.setPlaybackSpeed(settings.playbackSpeed); connected.applySubtitleSelection(validated, selectedSubtitleIndex); connected.prepare(); connected.play(); controller = connected; mainHandler.post(uiTicker); if (settings.rememberPlaybackPosition) mainHandler.postDelayed(periodicSaver, LocalPlaybackPolicy.PositionPersistCadenceMs) } } }, mainExecutor)
        onDispose { disposed = true; mainHandler.removeCallbacks(periodicSaver); mainHandler.removeCallbacks(uiTicker); persistPlaybackPosition(true); future.cancel(true); if (controller === acquiredController) controller = null; acquiredController?.release(); persistenceExecutor.shutdown() }
    }

    Column(Modifier.fillMaxSize().padding(MidnightTransit.ScreenSpacing), verticalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalButton(
                onClick = onBack,
                modifier = Modifier.sizeIn(minHeight = MidnightTransit.MinimumTouchTarget),
                contentPadding = BackButtonPadding,
            ) {
                Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Back")
            }
            Text(
                displayedTitle,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        AndroidView(modifier = Modifier.fillMaxWidth().aspectRatio(PlayerLayoutPolicy.VideoAspectRatio).clip(RoundedCornerShape(VideoRadius)).background(Color.Black), factory = { viewContext -> PlayerView(viewContext).apply { layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT); useController = false; player = controller } }, update = { it.player = controller })
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_offline_pin),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        if (controller == null) "Connecting to playback session…" else "Offline local playback",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            if (mediaReady) {
                Text(
                    "Position ${formatPlaybackPosition(displayedPositionMs)}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        playbackError?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        if (localSubtitleUnavailable) {
            Text(
                "Some local subtitles are missing or invalid. Re-download subtitles.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MidnightTransit.SectionSpacing)) {
            FilledTonalButton(onClick = { controller?.seekBack() }, enabled = controller != null, modifier = Modifier.weight(0.8f).sizeIn(minHeight = TransportHeight), contentPadding = PlayerButtonPadding) {
                Icon(painterResource(R.drawable.ic_replay_10), contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(4.dp))
                Text("-10s", maxLines = 1)
            }
            Button(onClick = { controller?.let { if (it.isPlaying) it.pause() else it.play() } }, enabled = controller != null, modifier = Modifier.weight(1.4f).sizeIn(minHeight = TransportHeight), contentPadding = PlayerButtonPadding) {
                Icon(painterResource(R.drawable.ic_play_pause), contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text("Play/Pause", maxLines = 1)
            }
            FilledTonalButton(onClick = { controller?.seekForward() }, enabled = controller != null, modifier = Modifier.weight(0.8f).sizeIn(minHeight = TransportHeight), contentPadding = PlayerButtonPadding) {
                Text("+10s", maxLines = 1)
                Spacer(Modifier.width(4.dp))
                Icon(painterResource(R.drawable.ic_forward_10), contentDescription = null, modifier = Modifier.size(20.dp))
            }
        }
        // One full-width row per control: labels such as "Subtitles: English" cannot
        // fit three across on the compact portrait profile.
        ActionListGroup {
            ActionListRow("Speed ${settings.playbackSpeed}×", R.drawable.ic_speed, enabled = controller != null) { val speed = nextSpeed(settings.playbackSpeed); controller?.setPlaybackSpeed(speed); onUpdateSettings { playbackSpeed = speed } }
            ActionListDivider()
            ActionListRow(subtitleControlLabel(subtitleLabels, selectedSubtitleIndex), R.drawable.ic_subtitles, enabled = controller != null && subtitleLabels.isNotEmpty()) {
                selectedSubtitleIndex = LocalPlaybackPolicy.nextSubtitleSelection(selectedSubtitleIndex, subtitleLabels.size)
                controller?.applySubtitleSelection(validated, selectedSubtitleIndex)
            }
            ActionListDivider()
            ActionListRow(audioControlLabel(audioLabels, selectedAudioIndex), R.drawable.ic_music_note, enabled = controller != null && LocalPlaybackPolicy.shouldEnableAudioSelection(validated)) {
                selectedAudioIndex = LocalPlaybackPolicy.nextAudioSelection(selectedAudioIndex, audioLabels.size)
                controller?.applyAudioSelection(validated, selectedAudioIndex)
            }
        }
    }
}

private val BackButtonPadding = PaddingValues(start = 12.dp, top = 8.dp, end = 16.dp, bottom = 8.dp)
private val TransportHeight = 56.dp
private val VideoRadius = 16.dp

/** Narrow horizontal padding so the three transport buttons fit side by side at 320 dp. */
private val PlayerButtonPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
private fun subtitleControlLabel(labels: List<String>, selectedIndex: Int): String = when { labels.isEmpty() -> "Subtitles"; selectedIndex in labels.indices -> "Subtitles: ${labels[selectedIndex]}"; else -> "Subtitles: Off" }
private fun audioControlLabel(labels: List<String>, selectedIndex: Int): String = when { labels.isEmpty() -> "Audio"; selectedIndex in labels.indices -> "Audio: ${labels[selectedIndex]}"; else -> "Audio" }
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
private fun MediaController.applyAudioSelection(asset: LocalPlaybackAsset, selectedIndex: Int) {
    val language = asset.audioTracks.getOrNull(selectedIndex)?.language?.takeIf { it.isNotBlank() } ?: return
    trackSelectionParameters = trackSelectionParameters.buildUpon()
        .setPreferredAudioLanguage(language)
        .build()
}
private fun nextSpeed(current: Float): Float = when { current < 1f -> 1f; current < 1.25f -> 1.25f; current < 1.5f -> 1.5f; current < 2f -> 2f; else -> 0.75f }
private fun playbackPersistenceExecutor(): ExecutorService = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "offline-yt-playback-position").apply { isDaemon = true } }
private fun MediaController.knownPositionMs(): Long = currentPosition.coerceAtLeast(0L)
private fun MediaController.knownDurationMs(): Long? = duration.takeIf { value -> value > 0L && value != C.TIME_UNSET }

private fun formatPlaybackPosition(positionMs: Long): String {
    val seconds = positionMs.coerceAtLeast(0L) / 1_000L
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
