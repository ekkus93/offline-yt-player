package com.ekkus.offlineytplayer.coregateway

import com.ekkus.offlineytplayer.core.FfiDownloadControlService
import com.ekkus.offlineytplayer.core.FfiStreamSelection
import java.io.Closeable
import java.lang.reflect.Method
import java.util.concurrent.Future

data class DownloadSelectionOptions(
    val qualityChoiceId: String?,
    val subtitleTrackId: String? = null,
    val audioFormatId: String? = null,
    /** Languages beside the original, which is always downloaded (ADR 0008). */
    val extraAudioTrackIds: List<String> = emptyList(),
)

interface AppDownloadControlGateway : Closeable {
    fun enqueue(jobId: String): CoreGatewayResult<Boolean>
    fun enqueue(jobId: String, choiceId: String?): CoreGatewayResult<Boolean> = enqueue(jobId)
    fun enqueue(jobId: String, options: DownloadSelectionOptions): CoreGatewayResult<Boolean> =
        enqueue(jobId, options.qualityChoiceId)
    fun pause(jobId: String): CoreGatewayResult<Boolean>
    fun resume(jobId: String): CoreGatewayResult<Boolean>
    fun cancel(jobId: String): CoreGatewayResult<Boolean>
    fun retry(jobId: String): CoreGatewayResult<Boolean>

    /** Takes a failed or canceled download out of Downloads for good, with its partial files. */
    fun remove(jobId: String): CoreGatewayResult<Boolean> = CoreGatewayResult(
        value = false,
        error = CoreGatewayError("unsupported", "Removing downloads is unavailable", false),
    )

    /** [remove], for the gateway that needs to be told where the files are. */
    fun removeDownload(libraryRoot: String, jobId: String): CoreGatewayResult<Boolean> = remove(jobId)

    /**
     * What a failed whole-video download whose selected stream is gone can be given instead.
     * The source is resolved again; nothing is changed.
     */
    fun downloadChoices(jobId: String): CoreGatewayResult<CoreDownloadChoices> = CoreGatewayResult(
        value = null,
        error = CoreGatewayError("unsupported", "Choosing again is unavailable", false),
    )

    /** [downloadChoices], for the gateway that needs to be told where the files are. */
    fun downloadChoices(libraryRoot: String, jobId: String): CoreGatewayResult<CoreDownloadChoices> =
        downloadChoices(jobId)

    /**
     * Applies [selections] (piece to option) to that download and queues it. A false value
     * without an error means the download changed since [revision] was read.
     */
    fun chooseAgain(jobId: String, revision: String, selections: Map<String, String>): CoreGatewayResult<Boolean> =
        CoreGatewayResult(
            value = false,
            error = CoreGatewayError("unsupported", "Choosing again is unavailable", false),
        )

    /** [chooseAgain], for the gateway that needs to be told where the files are. */
    fun chooseAgain(
        libraryRoot: String,
        jobId: String,
        revision: String,
        selections: Map<String, String>,
    ): CoreGatewayResult<Boolean> = chooseAgain(jobId, revision, selections)

    /**
     * Asks Android to run a download that is already queued, after it once refused to. Nothing
     * in the core changes.
     */
    fun schedule(jobId: String): CoreGatewayResult<Boolean> = CoreGatewayResult(
        value = false,
        error = CoreGatewayError("unsupported", "Starting downloads is unavailable", false),
    )

    /** Non-null when [jobId] is the download of one extra audio language. */
    fun audioLanguageDownload(jobId: String): CoreAudioLanguageDownload? = null

    /**
     * Queues one more language for a video in the Library, with freshly resolved links, and
     * returns its download id. A null value without an error means nothing was queued.
     */
    fun addAudioLanguage(itemId: String, trackId: String): CoreGatewayResult<String> =
        CoreGatewayResult(
            value = null,
            error = CoreGatewayError("unsupported", "Adding audio languages is unavailable", false),
        )

    /**
     * Fetches a language again with fresh links: a stored one whose file is missing or damaged,
     * or one whose download failed or was canceled. Returns as [addAudioLanguage] does.
     */
    fun repairAudioLanguage(libraryRoot: String, itemId: String, trackId: String): CoreGatewayResult<String> =
        CoreGatewayResult(
            value = null,
            error = CoreGatewayError("unsupported", "Repairing audio languages is unavailable", false),
        )

    /** Non-null when [jobId] adds subtitles to a video in the Library. */
    fun subtitleDownload(jobId: String): CoreSubtitleDownload? = null

    /**
     * Queues one subtitle track for a video in the Library, with a freshly resolved link, and
     * returns its download id. Returns as [addAudioLanguage] does.
     */
    fun addSubtitle(itemId: String, trackId: String): CoreGatewayResult<String> =
        CoreGatewayResult(
            value = null,
            error = CoreGatewayError("unsupported", "Adding subtitles is unavailable", false),
        )

    /** Fetches subtitles again: a missing or damaged file, or a failed or canceled download. */
    fun repairSubtitle(libraryRoot: String, itemId: String, trackId: String): CoreGatewayResult<String> =
        CoreGatewayResult(
            value = null,
            error = CoreGatewayError("unsupported", "Repairing subtitles is unavailable", false),
        )
}

class GeneratedUniffiDownloadControlGateway private constructor(
    private val ffiService: Any,
    private val dispatcher: CoreCallDispatcher,
) : AppDownloadControlGateway {
    // A property, not a constructor parameter, so JVM tests can replace the native lookup.
    internal var audioLanguageLookup: (String) -> CoreAudioLanguageDownload? = ::generatedAudioLanguageDownload
    internal var subtitleLookup: (String) -> CoreSubtitleDownload? = ::generatedSubtitleDownload

    fun enqueueAsync(
        jobId: String,
        choiceId: String? = null,
    ): Future<CoreGatewayResult<Boolean>> = dispatcher.submit { enqueue(jobId, choiceId) }

    fun pauseAsync(jobId: String): Future<CoreGatewayResult<Boolean>> = dispatcher.submit { pause(jobId) }

    override fun enqueue(jobId: String): CoreGatewayResult<Boolean> = control("enqueue", jobId)

    override fun enqueue(jobId: String, choiceId: String?): CoreGatewayResult<Boolean> =
        if (choiceId.isNullOrBlank()) enqueue(jobId) else controlWithChoice(jobId, choiceId)

    override fun enqueue(jobId: String, options: DownloadSelectionOptions): CoreGatewayResult<Boolean> {
        checkNotMainThread()
        val result = if (options.extraAudioTrackIds.isEmpty()) {
            callFfi(
                "enqueueWithOptions",
                jobId,
                options.qualityChoiceId,
                options.subtitleTrackId,
                options.audioFormatId,
            )
        } else {
            callFfi(
                "enqueueWithAudioTracks",
                jobId,
                options.qualityChoiceId,
                options.subtitleTrackId,
                options.audioFormatId,
                options.extraAudioTrackIds,
            )
        }
        return CoreGatewayResult(
            value = readBoolean(result, "updated"),
            error = readError(result),
        )
    }

    override fun pause(jobId: String): CoreGatewayResult<Boolean> = control("pause", jobId)

    override fun resume(jobId: String): CoreGatewayResult<Boolean> = control("resume", jobId)

    override fun cancel(jobId: String): CoreGatewayResult<Boolean> = control("cancel", jobId)

    override fun retry(jobId: String): CoreGatewayResult<Boolean> = control("retry", jobId)

    override fun removeDownload(libraryRoot: String, jobId: String): CoreGatewayResult<Boolean> {
        checkNotMainThread()
        val result = callFfi("remove", libraryRoot, jobId)
        return CoreGatewayResult(
            value = readBoolean(result, "updated"),
            error = readError(result),
        )
    }

    override fun downloadChoices(libraryRoot: String, jobId: String): CoreGatewayResult<CoreDownloadChoices> {
        checkNotMainThread()
        val choices = (ffiService as FfiDownloadControlService).downloadChoices(libraryRoot, jobId)
        val error = choices.error
        return CoreGatewayResult(
            value = if (error == null) choices.toCore() else null,
            error = error?.let { CoreGatewayError(it.kind.toString(), it.message, it.retryable) },
        )
    }

    override fun chooseAgain(
        libraryRoot: String,
        jobId: String,
        revision: String,
        selections: Map<String, String>,
    ): CoreGatewayResult<Boolean> {
        checkNotMainThread()
        val result = (ffiService as FfiDownloadControlService).chooseDownloadAgain(
            libraryRoot,
            jobId,
            revision,
            selections.map { (piece, option) -> FfiStreamSelection(piece, option) },
        )
        return CoreGatewayResult(
            value = result.updated,
            error = result.error?.let { CoreGatewayError(it.kind.toString(), it.message, it.retryable) },
        )
    }

    override fun audioLanguageDownload(jobId: String): CoreAudioLanguageDownload? = audioLanguageLookup(jobId)

    override fun addAudioLanguage(itemId: String, trackId: String): CoreGatewayResult<String> {
        checkNotMainThread()
        val result = callFfi("addAudioLanguage", itemId, trackId)
        return CoreGatewayResult(
            value = readNullable(result, "jobId", "job_id") as String?,
            error = readError(result),
        )
    }

    override fun repairAudioLanguage(
        libraryRoot: String,
        itemId: String,
        trackId: String,
    ): CoreGatewayResult<String> {
        checkNotMainThread()
        val result = callFfi("repairAudioLanguage", libraryRoot, itemId, trackId)
        return CoreGatewayResult(
            value = readNullable(result, "jobId", "job_id") as String?,
            error = readError(result),
        )
    }

    override fun subtitleDownload(jobId: String): CoreSubtitleDownload? = subtitleLookup(jobId)

    override fun addSubtitle(itemId: String, trackId: String): CoreGatewayResult<String> {
        checkNotMainThread()
        val result = callFfi("addSubtitle", itemId, trackId)
        return CoreGatewayResult(
            value = readNullable(result, "jobId", "job_id") as String?,
            error = readError(result),
        )
    }

    override fun repairSubtitle(
        libraryRoot: String,
        itemId: String,
        trackId: String,
    ): CoreGatewayResult<String> {
        checkNotMainThread()
        val result = callFfi("repairSubtitle", libraryRoot, itemId, trackId)
        return CoreGatewayResult(
            value = readNullable(result, "jobId", "job_id") as String?,
            error = readError(result),
        )
    }

    override fun close() {
        dispatcher.close()
    }

    private fun control(methodName: String, jobId: String): CoreGatewayResult<Boolean> {
        checkNotMainThread()
        val result = callFfi(methodName, jobId)
        return CoreGatewayResult(
            value = readBoolean(result, "updated"),
            error = readError(result),
        )
    }

    private fun controlWithChoice(jobId: String, choiceId: String): CoreGatewayResult<Boolean> {
        checkNotMainThread()
        val result = callFfi("enqueueWithChoice", jobId, choiceId)
        return CoreGatewayResult(
            value = readBoolean(result, "updated"),
            error = readError(result),
        )
    }

    private fun callFfi(methodName: String, vararg arguments: Any?): Any {
        val method = ffiService.javaClass.methods.firstOrNull { method ->
            method.name == methodName && method.parameterTypes.size == arguments.size
        } ?: error("Generated FFI download-control service does not expose $methodName/${arguments.size}")
        return method.invoke(ffiService, *arguments)
            ?: error("Generated FFI download-control service returned null for $methodName")
    }

    companion object {
        fun open(
            databasePath: String,
            dispatcher: CoreCallDispatcher = CoreCallDispatcher.singleThreaded(),
        ): GeneratedUniffiDownloadControlGateway {
            val service = openGeneratedService(databasePath)
            return GeneratedUniffiDownloadControlGateway(service, dispatcher)
        }

        private fun openGeneratedService(databasePath: String): Any {
            val serviceClass = Class.forName("com.ekkus.offlineytplayer.core.FfiDownloadControlService")
            serviceClass.methods.firstOrNull { method ->
                method.name == "open" && method.parameterTypes.contentEquals(arrayOf(String::class.java))
            }?.let { method -> return method.invoke(null, databasePath) }

            val companion = serviceClass.declaredClasses.firstOrNull { it.simpleName == "Companion" }
                ?: error("Generated FfiDownloadControlService has no static or companion open(databasePath)")
            val companionInstance = serviceClass.getDeclaredField("Companion").get(null)
            val open: Method = companion.methods.firstOrNull { method ->
                method.name == "open" && method.parameterTypes.contentEquals(arrayOf(String::class.java))
            } ?: error("Generated FfiDownloadControlService.Companion has no open(databasePath)")
            return open.invoke(companionInstance, databasePath)
                ?: error("Generated FfiDownloadControlService.open returned null")
        }
    }
}

class FakeDownloadControlGateway : AppDownloadControlGateway {
    val enqueuedJobIds = mutableListOf<String>()
    val enqueuedChoiceIds = mutableListOf<String?>()
    val enqueuedSelections = mutableListOf<DownloadSelectionOptions>()
    val pausedJobIds = mutableListOf<String>()
    val resumedJobIds = mutableListOf<String>()
    val canceledJobIds = mutableListOf<String>()
    val retriedJobIds = mutableListOf<String>()
    val removedJobIds = mutableListOf<String>()
    val addedAudioLanguages = mutableListOf<Pair<String, String>>()
    val audioLanguageDownloads = mutableMapOf<String, CoreAudioLanguageDownload>()
    var addAudioLanguageResult: CoreGatewayResult<String> = CoreGatewayResult(value = "language-job", error = null)
    val repairedAudioLanguages = mutableListOf<Triple<String, String, String>>()
    var repairAudioLanguageResult: CoreGatewayResult<String> = CoreGatewayResult(value = "language-job", error = null)
    val addedSubtitles = mutableListOf<Pair<String, String>>()
    val repairedSubtitles = mutableListOf<Triple<String, String, String>>()
    val subtitleDownloads = mutableMapOf<String, CoreSubtitleDownload>()
    var addSubtitleResult: CoreGatewayResult<String> = CoreGatewayResult(value = "subtitle-job", error = null)
    var repairSubtitleResult: CoreGatewayResult<String> = CoreGatewayResult(value = "subtitle-job", error = null)

    override fun enqueue(jobId: String): CoreGatewayResult<Boolean> {
        enqueuedJobIds += jobId
        enqueuedChoiceIds += null
        return CoreGatewayResult(value = true, error = null)
    }

    override fun enqueue(jobId: String, choiceId: String?): CoreGatewayResult<Boolean> {
        enqueuedJobIds += jobId
        enqueuedChoiceIds += choiceId
        return CoreGatewayResult(value = true, error = null)
    }

    override fun enqueue(jobId: String, options: DownloadSelectionOptions): CoreGatewayResult<Boolean> {
        enqueuedJobIds += jobId
        enqueuedChoiceIds += options.qualityChoiceId
        enqueuedSelections += options
        return CoreGatewayResult(value = true, error = null)
    }

    override fun pause(jobId: String): CoreGatewayResult<Boolean> {
        pausedJobIds += jobId
        return CoreGatewayResult(value = true, error = null)
    }

    override fun resume(jobId: String): CoreGatewayResult<Boolean> {
        resumedJobIds += jobId
        return CoreGatewayResult(value = true, error = null)
    }

    override fun cancel(jobId: String): CoreGatewayResult<Boolean> {
        canceledJobIds += jobId
        return CoreGatewayResult(value = true, error = null)
    }

    override fun retry(jobId: String): CoreGatewayResult<Boolean> {
        retriedJobIds += jobId
        return CoreGatewayResult(value = true, error = null)
    }

    override fun remove(jobId: String): CoreGatewayResult<Boolean> {
        removedJobIds += jobId
        return CoreGatewayResult(value = true, error = null)
    }

    override fun audioLanguageDownload(jobId: String): CoreAudioLanguageDownload? = audioLanguageDownloads[jobId]

    override fun addAudioLanguage(itemId: String, trackId: String): CoreGatewayResult<String> {
        addedAudioLanguages += itemId to trackId
        return addAudioLanguageResult
    }

    override fun repairAudioLanguage(libraryRoot: String, itemId: String, trackId: String): CoreGatewayResult<String> {
        repairedAudioLanguages += Triple(libraryRoot, itemId, trackId)
        return repairAudioLanguageResult
    }

    override fun subtitleDownload(jobId: String): CoreSubtitleDownload? = subtitleDownloads[jobId]

    override fun addSubtitle(itemId: String, trackId: String): CoreGatewayResult<String> {
        addedSubtitles += itemId to trackId
        return addSubtitleResult
    }

    override fun repairSubtitle(libraryRoot: String, itemId: String, trackId: String): CoreGatewayResult<String> {
        repairedSubtitles += Triple(libraryRoot, itemId, trackId)
        return repairSubtitleResult
    }

    override fun close() = Unit
}

private fun readError(result: Any): CoreGatewayError? {
    val error = readNullable(result, "error") ?: return null
    return CoreGatewayError(
        kind = readRequired(error, "kind").toString(),
        message = readString(error, "message"),
        retryable = readBoolean(error, "retryable"),
    )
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

private fun readString(target: Any, vararg names: String): String = readRequired(target, *names) as String

private fun readBoolean(target: Any, vararg names: String): Boolean = readRequired(target, *names) as Boolean
