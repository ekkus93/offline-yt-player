package com.ekkus.offlineytplayer.coregateway

import java.io.Closeable
import java.lang.reflect.Method
import java.util.concurrent.Future

data class CoreLibraryPlaybackSubtitleTrack(
    val relativePath: String,
    val language: String,
    val format: String,
    val trackId: String,
    val mimeType: String,
)

/** An extra audio language stored beside the item as its own audio-only file (ADR 0008). */
data class CoreLibraryPlaybackAudioTrack(
    val relativePath: String,
    val language: String,
    val trackId: String,
    val displayName: String? = null,
)

data class CoreLibraryPlaybackAsset(
    val itemId: String,
    val videoRelativePath: String?,
    val audioRelativePath: String?,
    val playable: Boolean,
    val unavailableReason: String?,
    val subtitleTracks: List<CoreLibraryPlaybackSubtitleTrack> = emptyList(),
    val thumbnailRelativePath: String? = null,
    val totalBytes: Long? = null,
    val extraAudioTracks: List<CoreLibraryPlaybackAudioTrack> = emptyList(),
    /** Language and name of the original audio; absent for items stored before they were kept. */
    val audioLanguage: String? = null,
    val audioDisplayName: String? = null,
    /** Track id of the extra language the viewer chose; null for the original. */
    val selectedAudioTrackId: String? = null,
)

/** What is wrong, if anything, with the file of a stored extra audio language. */
enum class CoreAudioFileState {
    Present,
    Missing,
    Damaged,
    /** Could not be checked. No proof that the file is gone. */
    Inaccessible,
    UnsafePath,

    /** Nothing is stored; only a download of this language exists. */
    NotSaved,
}

/**
 * One extra audio language an item stores or is downloading, whatever state its file is in.
 * It has no path: the files that are safe to play come from [CoreLibraryPlaybackAsset].
 */
data class CoreAudioInventoryTrack(
    val trackId: String,
    val language: String,
    val displayName: String? = null,
    val fileState: CoreAudioFileState,
    val sizeBytes: Long? = null,
    val downloadJobId: String? = null,
    val downloadState: CoreDownloadState? = null,
    val downloadError: String? = null,
)

interface AppLibraryPlaybackGateway : Closeable {
    fun listPlaybackAssets(): CoreGatewayResult<List<CoreLibraryPlaybackAsset>>

    /**
     * The extra audio languages of every item that has any, by item id. The default reports a
     * failure, so a gateway without it never claims a file is present or gone.
     */
    fun listAudioInventory(libraryRoot: String): CoreGatewayResult<Map<String, List<CoreAudioInventoryTrack>>> =
        CoreGatewayResult(
            value = null,
            error = CoreGatewayError("unsupported", "Saved audio languages could not be checked", false),
        )
}

/**
 * Production gateway for library playback asset descriptors.
 *
 * The Rust core owns persistence and relative-path safety checks. Android only converts safe
 * relative paths into app-private files under filesDir before opening the canonical playback path.
 */
class GeneratedUniffiLibraryPlaybackGateway private constructor(
    private val ffiService: Any,
    private val dispatcher: CoreCallDispatcher,
) : AppLibraryPlaybackGateway {
    fun listPlaybackAssetsAsync(): Future<CoreGatewayResult<List<CoreLibraryPlaybackAsset>>> =
        dispatcher.submit { listPlaybackAssets() }

    override fun listPlaybackAssets(): CoreGatewayResult<List<CoreLibraryPlaybackAsset>> {
        checkNotMainThread()
        val result = callFfi("libraryPlaybackAssets")
        return CoreGatewayResult(
            value = readList(result, "assets").map(::mapPlaybackAsset),
            error = readPlaybackError(result),
        )
    }

    override fun listAudioInventory(
        libraryRoot: String,
    ): CoreGatewayResult<Map<String, List<CoreAudioInventoryTrack>>> {
        checkNotMainThread()
        val result = callFfi("libraryAudioInventory", libraryRoot)
        val error = readPlaybackError(result)
        return CoreGatewayResult(
            value = if (error != null) {
                null
            } else {
                readList(result, "items").associate { item ->
                    readString(item, "itemId", "item_id") to readList(item, "tracks").map(::mapInventoryTrack)
                }
            },
            error = error,
        )
    }

    override fun close() {
        dispatcher.close()
    }

    private fun callFfi(methodName: String, vararg arguments: Any?): Any {
        val method = ffiService.javaClass.methods.firstOrNull { method ->
            method.name == methodName && method.parameterTypes.size == arguments.size
        } ?: error("Generated FFI library playback service does not expose $methodName/${arguments.size}")
        return method.invoke(ffiService, *arguments)
            ?: error("Generated FFI library playback service returned null for $methodName")
    }

    companion object {
        fun open(
            databasePath: String,
            dispatcher: CoreCallDispatcher = CoreCallDispatcher.singleThreaded(),
        ): GeneratedUniffiLibraryPlaybackGateway {
            val service = openGeneratedService(databasePath)
            return GeneratedUniffiLibraryPlaybackGateway(service, dispatcher)
        }

        private fun openGeneratedService(databasePath: String): Any {
            val serviceClass = Class.forName("com.ekkus.offlineytplayer.core.FfiLibraryPlaybackService")
            serviceClass.methods.firstOrNull { method ->
                method.name == "open" && method.parameterTypes.contentEquals(arrayOf(String::class.java))
            }?.let { method -> return method.invoke(null, databasePath) }

            val companion = serviceClass.declaredClasses.firstOrNull { it.simpleName == "Companion" }
                ?: error("Generated FfiLibraryPlaybackService has no static or companion open(databasePath)")
            val companionInstance = serviceClass.getDeclaredField("Companion").get(null)
            val open: Method = companion.methods.firstOrNull { method ->
                method.name == "open" && method.parameterTypes.contentEquals(arrayOf(String::class.java))
            } ?: error("Generated FfiLibraryPlaybackService.Companion has no open(databasePath)")
            return open.invoke(companionInstance, databasePath)
                ?: error("Generated FfiLibraryPlaybackService.open returned null")
        }
    }
}

private fun mapPlaybackAsset(record: Any): CoreLibraryPlaybackAsset = CoreLibraryPlaybackAsset(
    itemId = readString(record, "itemId", "item_id"),
    videoRelativePath = readNullable(record, "videoRelativePath", "video_relative_path") as String?,
    audioRelativePath = readNullable(record, "audioRelativePath", "audio_relative_path") as String?,
    playable = readBoolean(record, "playable"),
    unavailableReason = readNullable(record, "unavailableReason", "unavailable_reason") as String?,
    subtitleTracks = readList(record, "subtitleTracks", "subtitle_tracks").map(::mapPlaybackSubtitleTrack),
    thumbnailRelativePath = readNullable(record, "thumbnailRelativePath", "thumbnail_relative_path") as String?,
    totalBytes = (readNullable(record, "totalBytes", "total_bytes") as Number?)?.toLong()?.takeIf { it >= 0 },
    extraAudioTracks = readList(record, "extraAudioTracks", "extra_audio_tracks").map(::mapPlaybackAudioTrack),
    audioLanguage = readNullable(record, "audioLanguage", "audio_language") as String?,
    audioDisplayName = readNullable(record, "audioDisplayName", "audio_display_name") as String?,
    selectedAudioTrackId = readNullable(record, "selectedAudioTrackId", "selected_audio_track_id") as String?,
)

private fun mapInventoryTrack(record: Any): CoreAudioInventoryTrack = CoreAudioInventoryTrack(
    trackId = readString(record, "trackId", "track_id"),
    language = readString(record, "language"),
    displayName = readNullable(record, "displayName", "display_name") as String?,
    fileState = generatedAudioFileState(readRequired(record, "fileState", "file_state").toString()),
    sizeBytes = (readNullable(record, "sizeBytes", "size_bytes") as Any?)?.let(::generatedNumericAsLong),
    downloadJobId = readNullable(record, "downloadJobId", "download_job_id") as String?,
    downloadState = readNullable(record, "downloadState", "download_state")
        ?.let { CoreDownloadState.fromGeneratedName(it.toString()) },
    downloadError = readNullable(record, "downloadError", "download_error")?.let { readString(it, "message") },
)

/** An unknown state is treated as one that could not be checked: never playable, never gone. */
internal fun generatedAudioFileState(name: String): CoreAudioFileState {
    val normalized = name.substringAfterLast('.').replace("_", "").lowercase()
    return CoreAudioFileState.entries.firstOrNull { it.name.lowercase() == normalized }
        ?: CoreAudioFileState.Inaccessible
}

private fun mapPlaybackAudioTrack(record: Any): CoreLibraryPlaybackAudioTrack = CoreLibraryPlaybackAudioTrack(
    relativePath = readString(record, "relativePath", "relative_path"),
    language = readString(record, "language"),
    trackId = readString(record, "trackId", "track_id"),
    displayName = readNullable(record, "displayName", "display_name") as String?,
)

private fun mapPlaybackSubtitleTrack(record: Any): CoreLibraryPlaybackSubtitleTrack =
    CoreLibraryPlaybackSubtitleTrack(
        relativePath = readString(record, "relativePath", "relative_path"),
        language = readString(record, "language"),
        format = readString(record, "format"),
        trackId = readString(record, "trackId", "track_id"),
        mimeType = readString(record, "mimeType", "mime_type"),
    )

private fun readPlaybackError(result: Any): CoreGatewayError? {
    val message = readNullable(result, "errorMessage", "error_message") as String? ?: return null
    return CoreGatewayError(kind = "Persistence", message = message, retryable = false)
}

private fun readRequired(target: Any, vararg names: String): Any =
    readNullable(target, *names) ?: error("Missing generated property ${names.joinToString("/")}")

private fun readNullable(target: Any, vararg names: String): Any? {
    for (name in names) {
        target.javaClass.methods.firstOrNull { it.name == name || it.name == "get${name.replaceFirstChar(Char::uppercase)}" }
            ?.takeIf { it.parameterTypes.isEmpty() }
            ?.let { return it.invoke(target) }
        target.javaClass.declaredFields.firstOrNull { it.name == name }?.let { field ->
            field.isAccessible = true
            return field.get(target)
        }
    }
    return null
}

@Suppress("UNCHECKED_CAST")
private fun readList(target: Any, vararg names: String): List<Any> = readRequired(target, *names) as List<Any>

private fun readString(target: Any, vararg names: String): String = readRequired(target, *names) as String

private fun readBoolean(target: Any, vararg names: String): Boolean = readRequired(target, *names) as Boolean
