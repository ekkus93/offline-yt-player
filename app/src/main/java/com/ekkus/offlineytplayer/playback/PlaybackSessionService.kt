package com.ekkus.offlineytplayer.playback

import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.ekkus.offlineytplayer.R

class PlaybackSessionService : MediaSessionService() {
    private var mediaSession: MediaSession? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(SplitAudioMediaSourceFactory(DefaultMediaSourceFactory(this)))
            // The player UI labels its transport buttons "-10s"/"+10s"; Media3's
            // defaults (5 s back, 15 s forward) would silently disagree with them.
            .setSeekBackIncrementMs(SeekIncrementMs)
            .setSeekForwardIncrementMs(SeekIncrementMs)
            .build()
            .apply {
                setAudioAttributes(AudioAttributes.DEFAULT, true)
                setHandleAudioBecomingNoisy(true)
            }
        mediaSession = MediaSession.Builder(this, player).build()
        playerCreationObserver?.invoke(player)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    // The service is exported, so anything may start it as a foreground service (a media button
    // intent, for one). Android kills the app 30 s later unless startForeground() follows, and
    // Media3 only calls it once there is media to show.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val result = super.onStartCommand(intent, flags, startId)
        if ((mediaSession?.player?.mediaItemCount ?: 0) == 0) {
            answerStartWithNothingToPlay()
            stopSelf(startId)
        }
        return result
    }

    private fun answerStartWithNothingToPlay() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(IdleStartChannelId, "Playback", NotificationManager.IMPORTANCE_LOW),
        )
        val notification = NotificationCompat.Builder(this, IdleStartChannelId)
            .setSmallIcon(R.drawable.ic_play_arrow_fill1)
            .setContentTitle("Nothing to play")
            .build()
        try {
            ServiceCompat.startForeground(
                this,
                IdleStartNotificationId,
                notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                } else {
                    0
                },
            )
        } catch (error: IllegalStateException) {
            // A plain (not foreground) start from the background owes no startForeground().
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || error !is ForegroundServiceStartNotAllowedException) throw error
            return
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        mediaSession?.let { session ->
            session.player.release()
            teardownObserver?.onTeardownStep(PlaybackSessionTeardownStep.PLAYER_RELEASED)
            session.release()
            teardownObserver?.onTeardownStep(PlaybackSessionTeardownStep.SESSION_RELEASED)
        }
        mediaSession = null
        super.onDestroy()
    }

    internal companion object {
        private const val IdleStartChannelId = "offline_playback_idle"
        private const val IdleStartNotificationId = 4200

        /** Seek step for the player's -10s/+10s controls and media-button skip. */
        internal const val SeekIncrementMs = 10_000L

        /** Test seam: null in production. Notified from [onDestroy] after each real release call. */
        @Volatile
        internal var teardownObserver: PlaybackSessionTeardownObserver? = null

        /** Test seam: null in production. Exposes the configured runtime player to instrumentation. */
        @Volatile
        internal var playerCreationObserver: ((ExoPlayer) -> Unit)? = null
    }
}

internal enum class PlaybackSessionTeardownStep { PLAYER_RELEASED, SESSION_RELEASED }

internal fun interface PlaybackSessionTeardownObserver {
    fun onTeardownStep(step: PlaybackSessionTeardownStep)
}

@OptIn(UnstableApi::class)
private class SplitAudioMediaSourceFactory(
    private val delegate: MediaSource.Factory,
) : MediaSource.Factory {
    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val videoSource = delegate.createMediaSource(mediaItem)
        val audioPaths = LocalPlaybackPolicy.mergedSourcePathsFrom(mediaItem)
        if (audioPaths.isEmpty()) return videoSource
        val audioSources = audioPaths.map { delegate.createMediaSource(LocalPlaybackPolicy.mediaItemFor(it)) }
        return MergingMediaSource(videoSource, *audioSources.toTypedArray())
    }

    override fun getSupportedTypes(): IntArray = delegate.getSupportedTypes()

    override fun setDrmSessionManagerProvider(
        drmSessionManagerProvider: DrmSessionManagerProvider,
    ): MediaSource.Factory {
        delegate.setDrmSessionManagerProvider(drmSessionManagerProvider)
        return this
    }

    override fun setLoadErrorHandlingPolicy(
        loadErrorHandlingPolicy: LoadErrorHandlingPolicy,
    ): MediaSource.Factory {
        delegate.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        return this
    }
}
