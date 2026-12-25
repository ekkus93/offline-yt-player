package com.ekkus.offlineytplayer.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.R
import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import com.ekkus.offlineytplayer.resilience.RecoveryUiAction
import com.ekkus.offlineytplayer.resilience.RecoveryUiState

/** What the Library shows when it cannot be opened, and the confirmation before a reset. */
@Composable
internal fun ColumnScope.LibraryRecovery(state: RecoveryUiState, diagnostic: String, onAdd: () -> Unit) {
    val context = LocalContext.current
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    var others by rememberSaveable { mutableStateOf(false) }
    val large = isLargeText()
    val largest = isLargestText()

    fun run(action: RecoveryUiAction) {
        when (action) {
            RecoveryUiAction.RetryStartup -> (context as? Activity)?.recreate()
            RecoveryUiAction.ExportDiagnostics -> context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_SUBJECT, "Offline YT Player recovery diagnostics"); putExtra(Intent.EXTRA_TEXT, SourceMetadataPolicy.diagnostic(diagnostic)) }, "Export diagnostics"))
            RecoveryUiAction.OpenSupport -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ekkus93/offline-yt-player/issues")))
            RecoveryUiAction.ResetLocalData -> confirmReset = true
            RecoveryUiAction.UpgradeApplication -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ekkus93/offline-yt-player/releases")))
        }
    }

    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = ScreenMargin, vertical = 12.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        if (!large) {
            Box(Modifier.size(44.dp).libraryPanel(RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_error), contentDescription = null, tint = MaterialTheme.colorScheme.error)
            }
        }
        val heading = MaterialTheme.typography.headlineSmall.copy(fontSize = 26.sp, lineHeight = 31.sp)
        val body = MaterialTheme.typography.bodyLarge
        Text(if (confirmReset) "Reset local data?" else state.title, modifier = Modifier.padding(top = 20.dp), style = heading)
        Text(
            if (confirmReset) {
                "Reset removes this app's library list and recovery records. Downloaded video files are left on this phone, but the Library will be empty. This cannot be undone."
            } else {
                state.message
            },
            modifier = Modifier.padding(top = 8.dp, bottom = 22.dp),
            style = body,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (confirmReset) {
            LibraryButtonPair(
                stacked = large,
                cancelLabel = "Cancel",
                onCancel = { confirmReset = false },
                confirmLabel = "Confirm reset",
                onConfirm = { resetLocalDatabase(context.filesDir); (context as? Activity)?.recreate() },
                confirmTone = LibraryButtonTone.Destructive,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val main = state.actions.filter {
                    it == RecoveryUiAction.RetryStartup || it == RecoveryUiAction.UpgradeApplication
                }
                val rest = state.actions - main.toSet()
                main.forEach { action ->
                    LibraryGlassButton(action.label(), { run(action) }, LibraryButtonTone.Primary, Modifier.fillMaxWidth(), minHeight = 54.dp)
                }
                if (largest && rest.size > 1 && !others) {
                    // At the largest sizes the rest wait behind one row.
                    LibraryValueRow("Other options", "", joinedShape(0, 1)) { others = true }
                } else {
                    val plain = rest.filter { it != RecoveryUiAction.ResetLocalData }
                    if (plain.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            plain.forEachIndexed { index, action ->
                                LibraryGlassButton(
                                    action.label(),
                                    { run(action) },
                                    LibraryButtonTone.Quiet,
                                    Modifier.fillMaxWidth(),
                                    icon = if (action == RecoveryUiAction.ExportDiagnostics) R.drawable.ic_download else R.drawable.ic_info,
                                    shape = joinedShape(index, plain.size),
                                )
                            }
                        }
                    }
                    if (RecoveryUiAction.ResetLocalData in rest) {
                        LibraryGlassButton(
                            RecoveryUiAction.ResetLocalData.label(),
                            { run(RecoveryUiAction.ResetLocalData) },
                            LibraryButtonTone.Destructive,
                            Modifier.fillMaxWidth(),
                            icon = R.drawable.ic_delete,
                        )
                    }
                }
            }
        }
    }
    if (!confirmReset) {
        LibraryGlassButton(
            "Add video",
            onAdd,
            LibraryButtonTone.Quiet,
            Modifier.fillMaxWidth().padding(horizontal = ScreenMargin, vertical = 12.dp),
        )
    }
}

private fun resetLocalDatabase(filesDir: java.io.File) {
    listOf("offline-yt-player.sqlite3", "offline-yt-player.sqlite3-wal", "offline-yt-player.sqlite3-shm").forEach { java.io.File(filesDir, it).delete() }
}
