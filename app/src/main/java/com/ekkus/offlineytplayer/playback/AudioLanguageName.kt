package com.ekkus.offlineytplayer.playback

import com.ekkus.offlineytplayer.coregateway.SourceMetadataPolicy
import java.util.Locale

/**
 * The one rule for naming an audio language on screen (ADR 0008): the stored name, else the
 * language's name in [locale], else the code itself. Null when there is neither a name nor a
 * stated language, so each screen can choose its own wording.
 */
internal fun storedAudioLanguageName(code: String?, displayName: String?, locale: Locale): String? {
    val language = code?.trim()?.takeIf { it.isNotEmpty() && !it.equals("und", ignoreCase = true) }
    val name = displayName?.takeIf(String::isNotBlank)
        ?: language?.let { Locale.forLanguageTag(it).getDisplayName(locale).ifBlank { it } }
        ?: return null
    // Provider text is cleaned the same way as every other track label.
    return SourceMetadataPolicy.qualityLabel(SourceMetadataPolicy.diagnostic(name))
}
