package com.ekkus.offlineytplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ekkus.offlineytplayer.R
import com.ekkus.offlineytplayer.coregateway.AppLibraryDetailsGateway

/** Runtime-backed About content, and the way to the Diagnostics page. */
@Composable
internal fun AboutSettingsPage(
    libraryState: LibraryScreenState = LibraryScreenState.Loading,
    libraryDetailsGatewayProvider: () -> AppLibraryDetailsGateway? = { null },
    onBack: () -> Unit = {},
) {
    var diagnostics by rememberSaveable { mutableStateOf(false) }
    if (diagnostics) {
        BackHandler { diagnostics = false }
        SettingsDiagnosticsPage(libraryState, libraryDetailsGatewayProvider) { diagnostics = false }
        return
    }
    val metadata = AboutMetadataProvider.current()
    val count = (libraryState as? LibraryScreenState.Ready)?.rows?.size
    val large = isLargeText()
    Column(Modifier.fillMaxSize()) {
        SettingsPageHeader("About", onBack)
        val body = Modifier.weight(1f).fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 18.dp)
        val diagnosticsRow: @Composable () -> Unit = { DiagnosticsRow(count) { diagnostics = true } }
        val facts: @Composable () -> Unit = {
            SettingsPanel {
                AboutFact("Version", AboutMetadataProvider.versionLabel(metadata))
                SettingsPanelRule()
                AboutFact("Source revision", AboutMetadataProvider.revisionLabel(metadata))
                SettingsPanelRule()
                AboutFact("Licenses", metadata.licenses)
                SettingsPanelRule()
                AboutFact("Privacy", metadata.privacy)
                SettingsPanelRule()
                AboutFact("Support and source", metadata.support)
            }
        }
        if (large) {
            // Diagnostics stays put and first; the read-only facts scroll under it.
            Column(body) {
                diagnosticsRow()
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) { facts() }
            }
        } else {
            Column(body.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                facts()
                diagnosticsRow()
                Box(Modifier.padding(bottom = 12.dp))
            }
        }
    }
}

@Composable
private fun AboutFact(label: String, value: String) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 16.dp, vertical = 9.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 21.sp))
    }
}

@Composable
private fun DiagnosticsRow(videoCount: Int?, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val tone = SettingsButtonTone.Quiet
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .settingsGlass(tone, RoundedCornerShape(12.dp), interaction)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val name: @Composable (Modifier) -> Unit = { modifier ->
            Text(
                "Diagnostics",
                modifier,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium),
                color = settingsGlassContent(tone),
            )
        }
        val count: @Composable (Modifier) -> Unit = { modifier ->
            Text(
                videoCount?.let(::videoCountLabel).orEmpty(),
                modifier,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = if (isLargestText()) TextAlign.Start else TextAlign.End,
            )
        }
        if (isLargestText()) {
            Column(Modifier.weight(1f)) {
                name(Modifier)
                count(Modifier)
            }
        } else {
            name(Modifier)
            count(Modifier.weight(1f).padding(start = 12.dp))
        }
        Icon(
            painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            modifier = Modifier.padding(start = 4.dp).size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal fun videoCountLabel(count: Int): String = if (count == 1) "1 video" else "$count videos"
