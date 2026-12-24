package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.BuildConfig

/** Runtime-backed metadata rendered by the About settings page. */
internal data class AboutMetadata(
    val versionName: String,
    val versionCode: Int,
    val sourceRevision: String?,
    val licenses: String,
    val privacy: String,
    val diagnostics: String,
    val support: String,
)

internal object AboutMetadataProvider {
    fun current(): AboutMetadata = AboutMetadata(
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE,
        sourceRevision = BuildConfig.SOURCE_REVISION.takeUnless { it.isBlank() || it == "local" },
        licenses = "Open-source notices come with the app and its source.",
        privacy = "Your videos and settings are stored only on this phone.",
        diagnostics = "Technical details of each video. They stay on this phone unless you export them.",
        support = "github.com/ekkus93/offline-yt-player",
    )

    fun versionLabel(metadata: AboutMetadata): String =
        "${metadata.versionName} (build ${metadata.versionCode})"

    fun revisionLabel(metadata: AboutMetadata): String =
        metadata.sourceRevision?.take(12) ?: "local build"
}
