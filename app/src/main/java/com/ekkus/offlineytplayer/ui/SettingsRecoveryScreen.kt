package com.ekkus.offlineytplayer.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.ekkus.offlineytplayer.R
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.resilience.RecoveryCondition
import com.ekkus.offlineytplayer.resilience.RecoveryUiAction
import com.ekkus.offlineytplayer.resilience.RecoveryUiState

/** Set to true to move the reset confirmation's buttons to the bottom action area. */
private const val ResetActionsAtBottom = false

/** The title and message shown for [state]. */
internal fun recoveryWording(state: RecoveryUiState): Pair<String, String> =
    if (state.condition == RecoveryCondition.CorruptDatabase) {
        "The library could not be opened" to
            "Its record of your videos is damaged. Your downloaded files have not been touched."
    } else {
        state.title to state.message
    }

/** The one action that gets the blue button: trying again, or upgrading. */
internal fun primaryRecoveryAction(actions: List<RecoveryUiAction>): RecoveryUiAction? =
    actions.firstOrNull {
        it == RecoveryUiAction.Retry || it == RecoveryUiAction.RetryStartup || it == RecoveryUiAction.UpgradeApplication
    }

internal fun RecoveryUiAction.label(): String = when (this) {
    RecoveryUiAction.RetryStartup -> "Retry recovery"
    RecoveryUiAction.ExportDiagnostics -> "Export diagnostics"
    RecoveryUiAction.OpenSupport -> "Support"
    RecoveryUiAction.ResetLocalData -> "Reset local data"
    RecoveryUiAction.UpgradeApplication -> "Upgrade app"
    RecoveryUiAction.Retry -> "Retry"
}

@DrawableRes
private fun RecoveryUiAction.icon(): Int = when (this) {
    RecoveryUiAction.Retry, RecoveryUiAction.RetryStartup, RecoveryUiAction.UpgradeApplication -> R.drawable.ic_refresh
    RecoveryUiAction.ExportDiagnostics -> R.drawable.ic_download
    RecoveryUiAction.OpenSupport -> R.drawable.ic_info
    RecoveryUiAction.ResetLocalData -> R.drawable.ic_delete
}

private fun resetLocalDatabase(filesDir: java.io.File) {
    listOf("offline-yt-player.sqlite3", "offline-yt-player.sqlite3-wal", "offline-yt-player.sqlite3-shm").forEach { java.io.File(filesDir, it).delete() }
}

/** The recovery screen shown in the Library's place when the library cannot be opened. */
@Composable
internal fun ColumnScope.ProgramRecoveryStatus(state: RecoveryUiState, diagnostic: String) {
    val context = LocalContext.current
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    var otherOptions by rememberSaveable { mutableStateOf(false) }
    val large = isLargeText()
    val largest = isLargestText()

    fun perform(action: RecoveryUiAction) {
        when (action) {
            RecoveryUiAction.Retry, RecoveryUiAction.RetryStartup -> (context as? Activity)?.recreate()
            RecoveryUiAction.ExportDiagnostics -> context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_SUBJECT, "Offline YT Player recovery diagnostics"); putExtra(Intent.EXTRA_TEXT, SourceMetadataPolicy.diagnostic(diagnostic)) }, "Export diagnostics"))
            RecoveryUiAction.OpenSupport -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ekkus93/offline-yt-player/issues")))
            RecoveryUiAction.ResetLocalData -> confirmReset = true
            RecoveryUiAction.UpgradeApplication -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ekkus93/offline-yt-player/releases")))
        }
    }

    if (confirmReset) {
        BackHandler { confirmReset = false }
        val buttons: @Composable () -> Unit = {
            SettingsConfirmButtons(
                confirmText = "Confirm reset",
                onConfirm = { resetLocalDatabase(context.filesDir); (context as? Activity)?.recreate() },
                onCancel = { confirmReset = false },
            )
        }
        val atBottom = ResetActionsAtBottom || largest
        RecoveryBody(scrolls = large) {
            RecoveryMessage(
                "Reset local data?",
                "Reset removes this app's library list and recovery records. Downloaded video files are " +
                    "left on this phone, but the Library will be empty. This cannot be undone.",
            )
            if (!atBottom) Box(Modifier.padding(top = 24.dp)) { buttons() }
        }
        if (atBottom) SettingsActionArea { buttons() }
        return
    }

    val (title, message) = recoveryWording(state)
    val primary = primaryRecoveryAction(state.actions)
    val others = state.actions - listOfNotNull(primary).toSet()
    val secondary = others - RecoveryUiAction.ResetLocalData
    val canReset = RecoveryUiAction.ResetLocalData in others
    val primaryButton: @Composable () -> Unit = {
        if (primary != null) {
            ProgramNoRippleButton(
                primary.label(),
                { perform(primary) },
                Modifier.fillMaxWidth(),
                GlassButtonTone.Primary,
                minHeight = 54,
            )
        }
    }
    val otherButtons: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                secondary.forEachIndexed { index, action ->
                    ProgramNoRippleButton(
                        action.label(),
                        { perform(action) },
                        Modifier.fillMaxWidth(),
                        icon = action.icon().takeUnless { large },
                        shape = settingsJoinedShape(index, secondary.size),
                    )
                }
            }
            if (canReset) {
                val reset = RecoveryUiAction.ResetLocalData
                ProgramNoRippleButton(
                    reset.label(),
                    { perform(reset) },
                    Modifier.fillMaxWidth(),
                    GlassButtonTone.Destructive,
                    icon = reset.icon().takeUnless { large },
                )
            }
        }
    }

    if (largest && otherOptions) {
        BackHandler { otherOptions = false }
        RecoveryBody(scrolls = true) {
            SettingsBackButton { otherOptions = false }
            SettingsMessageTitle("Other options", 24, Modifier.padding(top = 12.dp, bottom = 16.dp))
            otherButtons()
        }
    } else if (largest) {
        RecoveryBody(scrolls = true) {
            RecoveryMessage(title, message)
            OtherOptionsRow(others) { otherOptions = true }
        }
        if (primary != null) SettingsActionArea { primaryButton() }
    } else {
        RecoveryBody(scrolls = large) {
            RecoveryMessage(title, message)
            Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                primaryButton()
                otherButtons()
            }
        }
    }
}

@Composable
private fun ColumnScope.RecoveryBody(scrolls: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val scroll = if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier
    Column(
        Modifier.weight(1f).fillMaxWidth().then(scroll).padding(horizontal = 24.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.Center,
        content = content,
    )
}

/** The warning mark (left out at large text), the title in the serif face and the explanation. */
@Composable
private fun RecoveryMessage(title: String, message: String) {
    if (!isLargeText()) {
        val error = MaterialTheme.colorScheme.error
        val shape = RoundedCornerShape(12.dp)
        Box(
            Modifier.padding(bottom = 20.dp).size(44.dp).background(error.copy(alpha = 0.12f), shape).border(1.dp, error.copy(alpha = 0.55f), shape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_error), contentDescription = null, tint = error, modifier = Modifier.size(24.dp))
        }
    }
    SettingsMessageTitle(title, if (isLargeText()) 22 else 26)
    Text(
        message,
        modifier = Modifier.padding(top = 8.dp),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** At the largest text sizes the secondary actions are one row that opens them. */
@Composable
private fun OtherOptionsRow(actions: List<RecoveryUiAction>, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val tone = GlassButtonTone.Quiet
    Column(
        Modifier
            .padding(top = 16.dp)
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .instantGlass(tone, RoundedCornerShape(12.dp), interaction)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text("Other options", style = MaterialTheme.typography.titleMedium, color = glassContentColor(tone))
        Text(
            otherOptionsSummary(actions),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** "Export, support, reset", naming only what the page behind the row holds. */
internal fun otherOptionsSummary(actions: List<RecoveryUiAction>): String = actions.joinToString(", ") {
    when (it) {
        RecoveryUiAction.ExportDiagnostics -> "export"
        RecoveryUiAction.OpenSupport -> "support"
        RecoveryUiAction.ResetLocalData -> "reset"
        else -> it.label().lowercase()
    }
}.replaceFirstChar { it.uppercase() }
