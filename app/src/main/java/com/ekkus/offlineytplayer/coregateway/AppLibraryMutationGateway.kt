package com.ekkus.offlineytplayer.coregateway

import java.io.Closeable
import java.lang.reflect.Method

interface AppLibraryMutationGateway : Closeable {
    fun renameDisplayTitle(itemId: String, displayTitle: String): CoreGatewayResult<String?>
    fun removeLibraryItem(libraryRoot: String, itemId: String, confirmed: Boolean): CoreGatewayResult<Boolean>

    /**
     * Deletes one extra audio language; the item and its original audio stay. The default
     * reports failure so a gateway without it can never claim a file was deleted.
     */
    fun removeAudioLanguage(
        libraryRoot: String,
        itemId: String,
        trackId: String,
        confirmed: Boolean,
    ): CoreGatewayResult<Boolean> = CoreGatewayResult(
        value = false,
        error = CoreGatewayError("library_remove_audio_language", "Removing audio languages is unavailable.", false),
    )

    /**
     * Deletes [trackId] only if every language of [replacementTrackIds] is still on this phone
     * and playable; the core checks that and deletes as one change. Fails by default, as above.
     */
    fun removeReplacedAudioLanguage(
        libraryRoot: String,
        itemId: String,
        trackId: String,
        replacementTrackIds: List<String>,
        confirmed: Boolean,
    ): CoreGatewayResult<CoreReplacedAudioRemoval> = CoreGatewayResult(
        value = null,
        error = CoreGatewayError("library_remove_audio_language", "Removing audio languages is unavailable.", false),
    )

    /** Deletes one subtitle file; the video and its audio stay. Fails by default, as above. */
    fun removeSubtitle(
        libraryRoot: String,
        itemId: String,
        trackId: String,
        confirmed: Boolean,
    ): CoreGatewayResult<Boolean> = CoreGatewayResult(
        value = false,
        error = CoreGatewayError("library_remove_subtitle", "Removing subtitles is unavailable.", false),
    )
}

/** [unreadyTrackIds] are why nothing was removed: replacements that are not playable. */
data class CoreReplacedAudioRemoval(val removed: Boolean, val unreadyTrackIds: List<String> = emptyList())

class GeneratedUniffiLibraryMutationGateway private constructor(
    private val renameService: Any,
    private val removeService: Any,
) : AppLibraryMutationGateway {
    override fun renameDisplayTitle(itemId: String, displayTitle: String): CoreGatewayResult<String?> {
        checkNotMainThread()
        val result = call(renameService, "renameDisplayTitle", itemId, displayTitle)
        val errorMessage = readRequiredNullableMutationError(result)
        val renamed = readRequiredBooleanMutation(result, "renamed")
        val title = readNullableMutation(result, "displayTitle", "display_title") as String?
        return CoreGatewayResult(
            value = title.takeIf { renamed },
            error = errorMessage?.let { CoreGatewayError("library_rename", it, false) },
        )
    }

    override fun removeLibraryItem(
        libraryRoot: String,
        itemId: String,
        confirmed: Boolean,
    ): CoreGatewayResult<Boolean> {
        checkNotMainThread()
        val result = call(removeService, "removeLibraryItem", libraryRoot, itemId, confirmed)
        val errorMessage = readRequiredNullableMutationError(result)
        val removed = readRequiredBooleanMutation(result, "removed")
        return CoreGatewayResult(
            value = removed,
            error = errorMessage?.let { CoreGatewayError("library_remove", it, false) },
        )
    }

    override fun removeAudioLanguage(
        libraryRoot: String,
        itemId: String,
        trackId: String,
        confirmed: Boolean,
    ): CoreGatewayResult<Boolean> {
        checkNotMainThread()
        val result = call(removeService, "removeAudioLanguage", libraryRoot, itemId, trackId, confirmed)
        val errorMessage = readRequiredNullableMutationError(result)
        val removed = readRequiredBooleanMutation(result, "removed")
        return CoreGatewayResult(
            value = removed,
            error = errorMessage?.let { CoreGatewayError("library_remove_audio_language", it, false) },
        )
    }

    override fun removeReplacedAudioLanguage(
        libraryRoot: String,
        itemId: String,
        trackId: String,
        replacementTrackIds: List<String>,
        confirmed: Boolean,
    ): CoreGatewayResult<CoreReplacedAudioRemoval> {
        checkNotMainThread()
        val result = call(
            removeService,
            "removeReplacedAudioLanguage",
            libraryRoot,
            itemId,
            trackId,
            replacementTrackIds,
            confirmed,
        )
        val errorMessage = readRequiredNullableMutationError(result)
        val unready = readNullableMutation(result, "unreadyTrackIds", "unready_track_ids") as? List<*>
            ?: error("Missing generated property unreadyTrackIds")
        return CoreGatewayResult(
            value = CoreReplacedAudioRemoval(
                removed = readRequiredBooleanMutation(result, "removed"),
                unreadyTrackIds = unready.map { it as String },
            ),
            error = errorMessage?.let { CoreGatewayError("library_remove_audio_language", it, false) },
        )
    }

    override fun removeSubtitle(
        libraryRoot: String,
        itemId: String,
        trackId: String,
        confirmed: Boolean,
    ): CoreGatewayResult<Boolean> {
        checkNotMainThread()
        val result = call(removeService, "removeSubtitle", libraryRoot, itemId, trackId, confirmed)
        val errorMessage = readRequiredNullableMutationError(result)
        val removed = readRequiredBooleanMutation(result, "removed")
        return CoreGatewayResult(
            value = removed,
            error = errorMessage?.let { CoreGatewayError("library_remove_subtitle", it, false) },
        )
    }

    override fun close() = Unit

    private fun call(target: Any, methodName: String, vararg arguments: Any?): Any {
        val method = target.javaClass.methods.firstOrNull { method ->
            method.name == methodName && method.parameterTypes.size == arguments.size
        } ?: error("Generated library mutation service does not expose $methodName/${arguments.size}")
        return method.invoke(target, *arguments)
            ?: error("Generated library mutation service returned null for $methodName")
    }

    companion object {
        fun open(databasePath: String): GeneratedUniffiLibraryMutationGateway =
            GeneratedUniffiLibraryMutationGateway(
                renameService = openGeneratedService(
                    "com.ekkus.offlineytplayer.core.FfiLibraryRenameService",
                    databasePath,
                ),
                removeService = openGeneratedService(
                    "com.ekkus.offlineytplayer.core.FfiLibraryRemoveService",
                    databasePath,
                ),
            )

        private fun openGeneratedService(className: String, databasePath: String): Any {
            val serviceClass = Class.forName(className)
            serviceClass.methods.firstOrNull { method ->
                method.name == "open" && method.parameterTypes.contentEquals(arrayOf(String::class.java))
            }?.let { return it.invoke(null, databasePath) }
            val companion = serviceClass.declaredClasses.firstOrNull { it.simpleName == "Companion" }
                ?: error("Generated $className has no open(databasePath)")
            val companionInstance = serviceClass.getDeclaredField("Companion").get(null)
            val open: Method = companion.methods.firstOrNull { method ->
                method.name == "open" && method.parameterTypes.contentEquals(arrayOf(String::class.java))
            } ?: error("Generated $className.Companion has no open(databasePath)")
            return open.invoke(companionInstance, databasePath)
                ?: error("Generated $className.open returned null")
        }
    }
}

private fun readNullableMutation(target: Any, vararg names: String): Any? {
    for (name in names) {
        target.javaClass.methods.firstOrNull {
            it.name == name || it.name == "get${name.replaceFirstChar(Char::uppercase)}"
        }?.takeIf { it.parameterTypes.isEmpty() }?.let { return it.invoke(target) }
        target.javaClass.declaredFields.firstOrNull { it.name == name }?.let { field ->
            field.isAccessible = true
            return field.get(target)
        }
    }
    return null
}

internal fun readRequiredBooleanMutation(target: Any, vararg names: String): Boolean {
    val value = readNullableMutation(target, *names)
        ?: error("Missing generated property ${names.joinToString("/")}")
    return value as? Boolean
        ?: error("Generated property ${names.joinToString("/")} is not Boolean")
}

internal fun readRequiredNullableMutationError(target: Any): String? {
    for (name in arrayOf("errorMessage", "error_message")) {
        target.javaClass.methods.firstOrNull {
            it.parameterTypes.isEmpty() && (it.name == name || it.name == "get${name.replaceFirstChar(Char::uppercase)}")
        }?.let { method ->
            val value = method.invoke(target)
            return when (value) {
                null -> null
                is String -> value
                else -> error("Generated mutation error property is not String")
            }
        }
        target.javaClass.declaredFields.firstOrNull { it.name == name }?.let { field ->
            field.isAccessible = true
            val value = field.get(target)
            return when (value) {
                null -> null
                is String -> value
                else -> error("Generated mutation error property is not String")
            }
        }
    }
    error("Missing generated mutation error property")
}
