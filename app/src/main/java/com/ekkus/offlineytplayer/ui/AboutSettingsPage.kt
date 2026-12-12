package com.ekkus.offlineytplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

/** Runtime-backed About content kept separate from the settings shell for testability. */
@Composable
internal fun AboutSettingsPage() {
    val metadata = AboutMetadataProvider.current()
    // Long values read better under their label than squeezed to the right of it.
    ActionListGroup {
        ActionListValueRow("Version / build", AboutMetadataProvider.versionLabel(metadata))
        ActionListDivider(startInset = 16.dp)
        ActionListValueRow("Source revision", AboutMetadataProvider.revisionLabel(metadata))
        ActionListDivider(startInset = 16.dp)
        ActionListValueRow("Licenses", metadata.licenses)
        ActionListDivider(startInset = 16.dp)
        ActionListValueRow("Privacy", metadata.privacy)
        ActionListDivider(startInset = 16.dp)
        ActionListValueRow("Diagnostics", metadata.diagnostics)
        ActionListDivider(startInset = 16.dp)
        ActionListValueRow("Support", metadata.support)
    }
}
