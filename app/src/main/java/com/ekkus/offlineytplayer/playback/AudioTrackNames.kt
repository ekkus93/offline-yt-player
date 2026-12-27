package com.ekkus.offlineytplayer.playback

import android.content.Context
import java.net.URLEncoder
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

/**
 * What has been seen about one video's tracks before, so a label does not depend on which of them
 * are listed. Keys name the video ([videoNameKey]), so nothing is read back for another one.
 */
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
    private val preferences = context.applicationContext.getSharedPreferences("audio-track-names-by-video", Context.MODE_PRIVATE)

    override fun get(key: String): String? = preferences.getString(key, null)

    override fun put(key: String, value: String) {
        if (get(key) != value) preferences.edit().putString(key, value).apply()
    }
}

/**
 * A memory key for one track, or name, of the video [itemId]. Every part is encoded, so no part
 * can be read as another and none holds a character that the preferences file cannot.
 */
internal fun videoNameKey(itemId: String, kind: String, vararg parts: String): String =
    listOf(itemId, kind, *parts).joinToString("|") { URLEncoder.encode(it, "UTF-8") }

/**
 * The one rule for what an audio track is called on every screen (ADR 0008):
 *
 * 1. The name is [storedAudioLanguageName]: the stored name, else the language's name in the
 *    device's language, else the code. A track that states none of these is "Original" for the
 *    original and "Track <id>" otherwise. Nothing is taken from another video.
 * 2. A name shared by two tracks of one video is told apart: the original gets " (original)", any
 *    other track " (track <id>)". The id is the track's own, so order and sizes do not matter.
 * 3. A track that once needed that addition keeps it, also when its twin is not listed any more
 *    (only one of the two downloaded, one removed, or the source not reachable). [memory] holds it,
 *    under that video.
 *
 * These are only what is shown: tracks are selected and deleted by [AudioTrackKey] and track id.
 */
internal object AudioTrackNames {
    @Volatile
    var memory: AudioNameMemory = InMemoryAudioNameMemory()

    private const val UnnamedOriginal = "Original"
    private val readableId = Regex("[A-Za-z0-9._-]{1,32}")

    /**
     * The labels of [tracks], all of the video [itemId], in the given order. Each track is listed
     * once. With no [itemId] nothing is remembered or recalled.
     */
    fun names(itemId: String?, tracks: List<NamedAudioTrack>, locale: Locale = Locale.getDefault()): List<String> {
        val base = tracks.map { track ->
            storedAudioLanguageName(track.language, track.displayName, locale)
                ?: if (track.isOriginal) UnnamedOriginal else "Track ${tag(track.trackId.orEmpty())}"
        }
        val counts = base.groupingBy { it.lowercase(Locale.ROOT) }.eachCount()
        return tracks.mapIndexed { index, track ->
            val name = base[index]
            val id = track.trackId?.takeUnless { track.isOriginal }
            if (itemId != null && id != null && !track.displayName.isNullOrBlank()) {
                memory.put(displayNameKey(itemId, id, track.language), track.displayName)
            }
            // The original has no stored id, so it is remembered by being the original.
            val key = itemId?.let { videoNameKey(it, "shared", id.orEmpty(), name.lowercase(Locale.ROOT)) }
            val shared = counts.getValue(name.lowercase(Locale.ROOT)) > 1
            if (shared && key != null) memory.put(key, "true")
            when {
                !shared && key?.let(memory::get) == null -> name
                track.isOriginal -> "$name (original)"
                else -> "$name (track ${tag(id.orEmpty())})"
            }
        }
    }

    /**
     * The name the source gave this video's track when it was seen before, for when the Library
     * cannot say any more: a removed language's finished download, or an unread inventory.
     */
    fun seenDisplayName(itemId: String, trackId: String, language: String?): String? =
        memory.get(displayNameKey(itemId, trackId, language))

    private fun displayNameKey(itemId: String, trackId: String, language: String?) =
        videoNameKey(itemId, "name", trackId, language.orEmpty())

    /** The track id when it is short plain text, as the source parser requires; else a digest of it. */
    private fun tag(trackId: String): String =
        if (readableId.matches(trackId)) {
            trackId
        } else {
            MessageDigest.getInstance("SHA-256").digest(trackId.toByteArray())
                .take(4).joinToString("") { "%02x".format(it) }
        }
}
