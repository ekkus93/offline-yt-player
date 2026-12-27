package com.ekkus.offlineytplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.CoreDownloadChoices
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreMissingPiece
import com.ekkus.offlineytplayer.coregateway.CorePlanFile
import com.ekkus.offlineytplayer.coregateway.CorePlanFileKind
import com.ekkus.offlineytplayer.coregateway.CoreStreamOption
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.coregateway.plausibleDownloadBytes
import com.ekkus.offlineytplayer.playback.NamedSubtitle
import com.ekkus.offlineytplayer.playback.SubtitleNames
import com.ekkus.offlineytplayer.playback.storedAudioLanguageName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** The list of the Choose again screen, for tests. */
internal const val ChooseAgainListTag = "choose-again-list"

/** What the screen has: still looking, a reason it could not, or what there is to choose. */
internal sealed class ChooseAgainState {
    object Loading : ChooseAgainState()
    data class Failed(val message: String) : ChooseAgainState()
    data class Ready(val choices: CoreDownloadChoices) : ChooseAgainState()
}

/**
 * Choosing what a failed whole-video download still needs: it names what is missing and what
 * is kept, and lists what the source offers now (ADR 0008). Cancel and Download stay put under
 * the list. Nothing changes until Download.
 */
@Composable
internal fun ChooseAgainPage(
    jobId: String,
    videoTitle: String,
    gateway: AppDownloadControlGateway?,
    /** Leaves the screen; the text, if any, is said on Downloads. */
    onClose: (String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var state by remember(jobId) { mutableStateOf<ChooseAgainState>(ChooseAgainState.Loading) }
    var reading by remember(jobId) { mutableIntStateOf(0) }
    var applying by remember(jobId) { mutableStateOf(false) }
    var refusal by rememberSaveable(jobId) { mutableStateOf<String?>(null) }
    // Piece to option, kept across the activity being made anew.
    var picked by rememberSaveable(jobId) { mutableStateOf(HashMap<String, String>()) }
    val subject = SourceMetadataPolicy.title(SourceMetadataPolicy.diagnostic(videoTitle))

    BackHandler { onClose(null) }
    HideNavigationWhileShown()
    LaunchedEffect(jobId, gateway, reading) {
        state = ChooseAgainState.Loading
        if (gateway == null) return@LaunchedEffect
        val result = withContext(Dispatchers.IO) { runCatching { gateway.downloadChoices(jobId) }.getOrNull() }
        val choices = result?.value
        state = if (choices == null) {
            ChooseAgainState.Failed(ChooseAgainPolicy.failure(result?.error))
        } else {
            ChooseAgainState.Ready(choices)
        }
    }

    val choices = (state as? ChooseAgainState.Ready)?.choices
    val selections = choices?.let { ChooseAgainPolicy.selections(it, picked) }
    val apply = apply@{
        val chosen = selections ?: return@apply
        val revision = choices.revision ?: return@apply
        val target = gateway ?: return@apply
        if (applying) return@apply
        applying = true
        refusal = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { target.chooseAgain(jobId, revision, chosen) }.getOrNull()
            }
            applying = false
            when (val outcome = ChooseAgainPolicy.outcome(result?.value, result?.error)) {
                ChooseAgainOutcome.Queued -> onClose("Download queued again for $subject.")
                ChooseAgainOutcome.QueuedNotStarted ->
                    onClose("Queued $subject, but Android could not start it yet.")
                is ChooseAgainOutcome.Refused -> {
                    refusal = outcome.message
                    // What is offered may have changed; what still fits stays chosen.
                    reading++
                }
            }
        }
        Unit
    }

    Column(Modifier.fillMaxSize().downloadsGlow()) {
        Column(Modifier.padding(start = AddSideMargin, end = AddSideMargin, top = 18.dp)) {
            ProgramScreenTitle("Choose again")
            // The video's name gives way to the list at the largest text sizes.
            if (!isLargestText()) {
                Text(
                    subject,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (isLargeText()) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f).testTag(ChooseAgainListTag),
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            refusal?.let { item(key = "refusal") { ChooseAgainLine(it, error = true) } }
            when (val current = state) {
                ChooseAgainState.Loading -> item(key = "loading") {
                    ChooseAgainLine(if (gateway == null) "Downloads are not ready yet." else "Checking what is offered…")
                }
                is ChooseAgainState.Failed -> item(key = "failed") { ChooseAgainLine(current.message, error = true) }
                is ChooseAgainState.Ready -> {
                    ChooseAgainPolicy.summary(current.choices).forEachIndexed { index, line ->
                        item(key = "summary $index") { ChooseAgainLine(line) }
                    }
                    current.choices.missing.forEach { piece ->
                        if (piece.options.isEmpty()) return@forEach
                        item(key = piece.pieceId) { ChooseAgainHeading(ChooseAgainPolicy.heading(piece)) }
                        ChooseAgainPolicy.rows(piece).forEach { row ->
                            item(key = "${piece.pieceId}\n${row.optionId}") {
                                RadioRow(row.name, row.detail, picked[piece.pieceId] == row.optionId) {
                                    if (!applying) picked = HashMap(picked).apply { put(piece.pieceId, row.optionId) }
                                }
                            }
                        }
                    }
                }
            }
        }
        val retry = state is ChooseAgainState.Failed
        ChooseAgainActions(
            confirmLabel = when {
                retry -> "Try again"
                applying -> "Starting…"
                else -> "Download"
            },
            confirmEnabled = !applying && (retry || selections != null),
            onConfirm = {
                if (retry) {
                    refusal = null
                    reading++
                } else {
                    apply()
                }
            },
            onCancel = { onClose(null) },
        )
    }
}

@Composable
private fun ChooseAgainLine(text: String, error: Boolean = false) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .semantics { if (error) liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ChooseAgainHeading(text: String) {
    Text(
        text,
        Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onBackground,
    )
}

/** Cancel and Download under the list: side by side, or stacked for large text. */
@Composable
private fun ChooseAgainActions(
    confirmLabel: String,
    confirmEnabled: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val cancel: @Composable (Modifier) -> Unit = { modifier ->
        ProgramTextButton("Cancel", onCancel, GlassButtonTone.Quiet, modifier, minHeight = 52.dp)
    }
    val confirm: @Composable (Modifier) -> Unit = { modifier ->
        AddMainButton(confirmLabel, onConfirm, modifier, enabled = confirmEnabled)
    }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val margins = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp)
        if (isLargeText()) {
            Column(margins, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                confirm(Modifier)
                cancel(Modifier.fillMaxWidth())
            }
        } else {
            Row(margins, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                cancel(Modifier.weight(1f))
                confirm(Modifier.weight(1f))
            }
        }
    }
}

/** An option as its row shows it. */
internal data class ChooseAgainRow(val optionId: String, val name: String, val detail: String?)

internal sealed class ChooseAgainOutcome {
    object Queued : ChooseAgainOutcome()
    /** The choice is saved and queued; only Android's scheduler refused. */
    object QueuedNotStarted : ChooseAgainOutcome()
    data class Refused(val message: String) : ChooseAgainOutcome()
}

/** The words of the Choose again screen. */
internal object ChooseAgainPolicy {
    const val NothingOffered =
        "Nothing offered now works with this download. You can remove it in Downloads."
    const val NothingToChoose = "There is nothing to choose for this download now."
    const val Changed = "This download changed. Nothing was chosen."

    /** What is missing, what is kept and what else happens. */
    fun summary(choices: CoreDownloadChoices): List<String> {
        if (choices.revision == null) return listOf(NothingToChoose)
        val lines = mutableListOf<String>()
        val blocked = choices.missing.any { it.options.isEmpty() }
        lines += if (choices.missing.isEmpty()) {
            "Everything you chose can be downloaded again."
        } else {
            "The ${joined(choices.missing.map { noun(it.file) })} you chose can't be matched now."
        }
        if (blocked) lines += NothingOffered
        lines += if (choices.kept.isEmpty()) {
            "No files are saved yet."
        } else {
            "Saved and kept: ${choices.kept.joinToString(", ") { sized(it) }}."
        }
        if (choices.toDownload.isNotEmpty()) {
            lines += "Still to download: ${choices.toDownload.joinToString(", ") { sized(it) }}."
        }
        choices.onTheirOwn.forEach {
            lines += "${noun(it).replaceFirstChar(Char::uppercaseChar)} gets its own row, where you can retry it."
        }
        return lines
    }

    fun heading(piece: CoreMissingPiece): String = when (piece.file.kind) {
        CorePlanFileKind.VIDEO -> "Video"
        CorePlanFileKind.ORIGINAL_AUDIO, CorePlanFileKind.AUDIO_LANGUAGE -> "Audio"
        CorePlanFileKind.SUBTITLES -> "Subtitles"
    }

    fun rows(piece: CoreMissingPiece, locale: Locale = Locale.getDefault()): List<ChooseAgainRow> =
        if (piece.file.kind == CorePlanFileKind.SUBTITLES) {
            val tracks = piece.options.filter { it.optionId.isNotEmpty() }
            val names = SubtitleNames.names(
                tracks.map { NamedSubtitle(it.optionId, it.language, it.name, it.autoGenerated) },
                locale,
            )
            tracks.zip(names) { option, name ->
                ChooseAgainRow(option.optionId, name, option.bytes?.let(::size))
            } + piece.options.filter { it.optionId.isEmpty() }.map { ChooseAgainRow(it.optionId, "No subtitles", null) }
        } else {
            piece.options.map { option ->
                ChooseAgainRow(option.optionId, streamName(option), detail(option))
            }
        }

    /** "1080p" for a video; "AAC, 128 kbps" for audio. */
    private fun streamName(option: CoreStreamOption): String {
        option.videoHeight?.let { return "${it}p" }
        // The core names codecs in lower case; "AAC" is initials and "Opus" is a name.
        val codec = option.codec?.let { SourceMetadataPolicy.diagnostic(it) }
            ?.let { if (it == "opus") "Opus" else it.uppercase(Locale.ROOT) }
        val rate = option.bitrateBps?.takeIf { it >= 1_000 }?.let { "${it / 1_000} kbps" }
        return listOfNotNull(codec, rate).joinToString(", ").ifEmpty { "Audio" }
    }

    private fun detail(option: CoreStreamOption): String {
        val own = plausibleDownloadBytes(option.bytes)?.let(::size)
        if (!option.addsAudio) return own ?: "Size unavailable"
        val audio = plausibleDownloadBytes(option.addedAudioBytes)?.let(DisplayFormat::setupBytes)
        return when {
            own == null -> "Size unavailable, plus the original audio"
            audio == null -> "$own, plus the original audio"
            else -> "$own, plus $audio of audio"
        }
    }

    private fun size(bytes: Long): String = "About ${DisplayFormat.setupBytes(bytes)}"

    private fun noun(file: CorePlanFile): String = when (file.kind) {
        CorePlanFileKind.VIDEO -> "video"
        CorePlanFileKind.ORIGINAL_AUDIO -> "audio"
        CorePlanFileKind.AUDIO_LANGUAGE -> "${language(file) ?: "added"} audio"
        CorePlanFileKind.SUBTITLES -> "${language(file)?.let { "$it " }.orEmpty()}subtitles"
    }

    private fun language(file: CorePlanFile): String? =
        storedAudioLanguageName(file.language, file.name, Locale.getDefault())

    private fun sized(file: CorePlanFile): String =
        listOfNotNull(noun(file), file.bytes?.let { "(${DisplayFormat.setupBytes(it)})" }).joinToString(" ")

    private fun joined(words: List<String>): String =
        if (words.size < 2) words.joinToString() else "${words.dropLast(1).joinToString(", ")} and ${words.last()}"

    /**
     * What to send, or null while Download must wait: every missing file needs one of the
     * options offered now. An option picked earlier and no longer offered does not count.
     */
    fun selections(choices: CoreDownloadChoices, picked: Map<String, String>): Map<String, String>? {
        if (choices.revision == null) return null
        return choices.missing.associate { piece ->
            val option = picked[piece.pieceId]?.takeIf { id -> piece.options.any { it.optionId == id } }
                ?: return null
            piece.pieceId to option
        }
    }

    /** A message for a failure to read the source; the saved files are untouched by it. */
    fun failure(error: CoreGatewayError?): String {
        val kind = error?.kind?.replace("_", "")?.lowercase(Locale.ROOT)
        val reason = when (kind) {
            "networkunavailable", "networktimeout" -> "No connection."
            "sourcechanged" -> "The source gave an answer the app can't use."
            "unsupportedsource" -> "This link can't be looked up."
            else -> "The choices could not be read."
        }
        return "$reason Your saved files are unchanged."
    }

    fun outcome(updated: Boolean?, error: CoreGatewayError?): ChooseAgainOutcome = when {
        error?.kind == "scheduler_rejected" -> ChooseAgainOutcome.QueuedNotStarted
        error != null -> ChooseAgainOutcome.Refused(
            if (error.kind.replace("_", "").equals("selectionunavailable", ignoreCase = true)) {
                "What is offered changed. Check your choice."
            } else {
                failure(error)
            },
        )
        updated == true -> ChooseAgainOutcome.Queued
        else -> ChooseAgainOutcome.Refused(Changed)
    }
}
