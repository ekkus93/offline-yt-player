package com.ekkus.offlineytplayer.playback

/**
 * Which audio of a video a row, a selection or a command means. The source may give an extra
 * language any track id, so the original is told apart by type and never by a reserved id.
 * Serializable, so it can be a lazy list key and part of saved state.
 */
internal sealed interface AudioTrackKey : java.io.Serializable {
    /** The stored track id. Null for the original, which is how the database records it. */
    val trackId: String?

    data object Original : AudioTrackKey {
        override val trackId: String? get() = null
    }

    data class Extra(override val trackId: String) : AudioTrackKey

    companion object {
        fun of(storedTrackId: String?): AudioTrackKey = storedTrackId?.let(::Extra) ?: Original
    }
}
