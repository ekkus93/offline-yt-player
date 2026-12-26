package com.ekkus.offlineytplayer.playback

import androidx.media3.common.C
import androidx.media3.common.Player

/** The audio file being played: the selected track of a merged item, else the single split file. */
internal fun Player.playingAudioPath(): String? {
    val item = currentMediaItem ?: return null
    val selected = currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
    return LocalPlaybackPolicy.playingAudioPath(item, selected?.mediaTrackGroup?.id)
}
