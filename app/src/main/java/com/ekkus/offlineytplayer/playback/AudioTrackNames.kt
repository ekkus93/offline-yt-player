package com.ekkus.offlineytplayer.playback

import android.content.Context
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** One audio track to be named. [trackId] is null for a stored original, whose id is not kept. */
internal data class NamedAudioTrack(
    val trackId: String?,
    val language: String?,
    val displayName: String?,
    val isOriginal: Boolean = trackId == null,
)

/** What has been seen about tracks before, so a label does not depend on which tracks are listed. */
internal interface AudioNameMemory {
    fun get(key: String): String?

    fun put(key: String, value: String)
}

internal class InMemoryAudioNameMemory : AudioNameMemory {
    private val values = ConcurrentHashMap<String, String>()

    override fun get(key: String): String? = values[key]

    override fun put(key: String, value: String) {
        values[key] = value
    }
}

internal class SharedPreferencesAudioNameMemory(context: Context) : AudioNameMemory {
    private val preferences = context.applicationContext.getSharedPreferences("audio-track-names", Context.MODE_PRIVATE)

    override fun get(key: String): String? = preferences.getString(key, null)

    override fun put(key: String, value: String) {
        if (get(key) != value) preferences.edit().putString(key, value).apply()
    }
}

/**
 * The one rule for what an audio track is called on every screen (ADR 0008):
 *
 * 1. The name is [storedAudioLanguageName]: the stored name, else the language's name in the
 *    device's language, else the code. A track that states none of these is "Original" for the
 *    original and "Track <id>" otherwise.
 * 2. A name shared by two tracks of one video is told apart: the original gets " (original)", any
 *    other track " (track <id>)". The id is the track's own, so order and sizes do not matter.
 * 3. A track that once needed that addition keeps it, also when its twin is not listed any more
 *    (only one of the two downloaded, one removed, or the source not reachable). [memory] holds it.
 */
internal object AudioTrackNames {
    @Volatile
    var memory: AudioNameMemory = InMemoryAudioNameMemory()

    private const val UnnamedOriginal = "Original"
    private val readableId = Regex("[A-Za-z0-9._-]{1,32}")

    /** The labels of [tracks], all of one video, in the given order. Each track is listed once. */
    fun names(tracks: List<NamedAudioTrack>, locale: Locale = Locale.getDefault()): List<String> {
        val base = tracks.map { track ->
            storedAudioLanguageName(track.language, track.displayName, locale)
                ?: if (track.isOriginal) UnnamedOriginal else "Track ${tag(track.trackId.orEmpty())}"
        }
        val counts = base.groupingBy { it.lowercase(Locale.ROOT) }.eachCount()
        return tracks.mapIndexed { index, track ->
            val name = base[index]
            val id = track.trackId?.takeUnless { track.isOriginal }
            if (id != null && !track.displayName.isNullOrBlank()) {
                memory.put(displayNameKey(id, track.language), track.displayName)
            }
            // The original has no stored id, so it is remembered by being the original.
            val key = "shared\u0000${id.orEmpty()}\u0000${name.lowercase(Locale.ROOT)}"
            val shared = counts.getValue(name.lowercase(Locale.ROOT)) > 1
            if (shared) memory.put(key, "true")
            when {
                !shared && memory.get(key) == null -> name
                track.isOriginal -> "$name (original)"
                else -> "$name (track ${tag(id.orEmpty())})"
            }
        }
    }

    /** The name the source gave a track that was seen before; a queued language carries none. */
    fun seenDisplayName(trackId: String, language: String?): String? = memory.get(displayNameKey(trackId, language))

    private fun displayNameKey(trackId: String, language: String?) = "name\u0000$trackId\u0000${language.orEmpty()}"

    /** The track id when it is short plain text, as the source parser requires; else a digest of it. */
    private fun tag(trackId: String): String =
        if (readableId.matches(trackId)) {
            trackId
        } else {
            MessageDigest.getInstance("SHA-256").digest(trackId.toByteArray())
                .take(4).joinToString("") { "%02x".format(it) }
        }
}
