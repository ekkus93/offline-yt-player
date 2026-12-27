package com.ekkus.offlineytplayer.ui

import android.content.ComponentName
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.Density
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.filters.SdkSuppress
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreSourceAnalysis
import com.ekkus.offlineytplayer.coregateway.CoreSourceAudioChoice
import com.ekkus.offlineytplayer.coregateway.CoreSourceAudioTrack
import com.ekkus.offlineytplayer.coregateway.CoreSourceQualityChoice
import com.ekkus.offlineytplayer.coregateway.CoreSourceSubtitleChoice
import com.ekkus.offlineytplayer.playback.AudioTrackKey
import com.ekkus.offlineytplayer.playback.LocalAudioTrack
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.LocalSubtitleTrack
import com.ekkus.offlineytplayer.playback.PlaybackSessionService
import com.ekkus.offlineytplayer.playback.playingAudioPath
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import com.ekkus.offlineytplayer.settings.AppSettingsSnapshot
import com.ekkus.offlineytplayer.settings.AppearanceSetting
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@SdkSuppress(minSdkVersion = 29, maxSdkVersion = 29)
class ProductionComposeGoldenTest {
    @get:Rule
    // Same theme as the Compose test ComponentActivity, and it handles rotation itself, which the
    // fullscreen goldens need.
    val compose = createAndroidComposeRule<FullscreenTestHostActivity>()

    private val lightSettings = AppSettingsSnapshot(appearance = AppearanceSetting.Light)
    private val darkSettings = AppSettingsSnapshot(appearance = AppearanceSetting.Dark)

    @Test
    fun golden_library_empty() {
        setGoldenContent {
            LibraryScreen(onAdd = {}, onPlay = {}, state = LibraryScreenState.Ready(emptyList()), settings = lightSettings,
                onUpdateSettings = {},
                onQueryChanged = {},
            )
        }
        compose.onNodeWithText("Nothing saved yet").assertIsDisplayed()
        assertGolden("library_empty")
    }

    @Test
    fun golden_library_populated() = libraryPopulated(AppearanceSetting.Light, "library_populated")

    @Test
    fun golden_library_populated_dark() = libraryPopulated(AppearanceSetting.Dark, "library_populated_dark")

    private fun libraryPopulated(theme: AppearanceSetting, name: String) {
        val rows = listOf(
            // A partly watched, playable item exercises the Continue watching card,
            // the duration badge and the watched-progress strip.
            LibraryRowModel(
                "sourdough", "Sourdough starter, day one", "1080p · 286 MB",
                videoPath = "/data/local/tmp/golden-sourdough.mp4",
                resumePositionMs = 5 * 60_000L, durationMs = 17 * 60_000L + 40_000L,
                thumbnailPath = goldenThumbnail("sourdough", 0xFF4F6AA8.toInt(), 0xFF1F6F69.toInt()),
                totalBytes = 286_000_000, quality = "1080p",
            ),
            LibraryRowModel(
                "boulder", "Bouldering footwork drills for beginners", "720p · 412 MB",
                videoPath = "/data/local/tmp/golden-boulder.mp4", durationMs = 18 * 60_000L + 4_000L,
                thumbnailPath = goldenThumbnail("boulder", 0xFF7A5BA8.toInt(), 0xFF2B4F8C.toInt()),
                totalBytes = 412_000_000, quality = "720p",
            ),
            LibraryRowModel(
                "lisbon", "Lisbon walking tour, Alfama at dawn", "1080p · 1.2 GB",
                videoPath = "/data/local/tmp/golden-lisbon.mp4", durationMs = 42 * 60_000L + 10_000L,
                thumbnailPath = goldenThumbnail("lisbon", 0xFFB5835B.toInt(), 0xFF276F68.toInt()),
                totalBytes = 1_200_000_000, quality = "1080p",
            ),
            LibraryRowModel(
                "sink", "Fixing a slow-draining sink", "720p · 168 MB", completed = false,
                durationMs = 7 * 60_000L + 32_000L,
                thumbnailPath = goldenThumbnail("sink", 0xFF3F7C76.toInt(), 0xFF5B76B5.toInt()),
            ),
        )
        setGoldenContent(theme = theme) {
            LibraryScreen(
                onAdd = {}, onPlay = {}, state = LibraryScreenState.Ready(rows), settings = settingsFor(theme),
                onUpdateSettings = {},
                onQueryChanged = {},
            )
        }
        compose.onNodeWithText("Continue,", substring = true).assertIsDisplayed()
        awaitLibraryThumbnails()
        assertGolden(name)
    }

    @Test
    fun golden_add_invalid() {
        setGoldenContent {
            OfflineYTPlayerApp(initialSharedUrl = "not-a-video-url", sourceAnalysisGateway = RejectingSourceAnalysisGateway(), settingsSnapshot = lightSettings,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("Enter a YouTube or media file link").assertIsDisplayed() }.isSuccess
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertGolden("add_invalid")
    }

    @Test
    fun golden_add_resolved() {
        setResolvedAddContent()
        assertGolden("add_resolved")
    }

    @Test
    fun golden_add_resolved_dark() {
        setResolvedAddContent(AppearanceSetting.Dark)
        assertGolden("add_resolved_dark")
    }

    @Test
    fun golden_download_setup_options() {
        setResolvedAddContent()
        compose.onNodeWithText("Subtitles").performClick()
        compose.onNodeWithText("No subtitles").assertIsDisplayed()
        compose.waitForIdle()
        assertGolden("download_setup")
    }

    @Test
    fun golden_downloads_active() = downloadsActive(AppearanceSetting.Light, "downloads_active")

    @Test
    fun golden_downloads_active_dark() = downloadsActive(AppearanceSetting.Dark, "downloads_active_dark")

    @Test
    fun golden_downloads_failure() = downloadsFailure(AppearanceSetting.Light, "downloads_failure")

    @Test
    fun golden_downloads_failure_dark() = downloadsFailure(AppearanceSetting.Dark, "downloads_failure_dark")

    // Sizes, speed and time left use the production wording (toDownloadsScreenState).
    private fun downloadsActive(theme: AppearanceSetting, name: String) {
        setGoldenContent(theme = theme) {
            DownloadsScreen(state = DownloadsScreenState.Ready(listOf(
                DownloadRowModel("active", "Lisbon walking tour, Alfama at dawn", DownloadUiState.Active, 45, "540 MB of 1.2 GB", stateLabel = "Downloading", speedLabel = "2.4 MB/s", etaLabel = "4 min left"),
                DownloadRowModel("paused", "Knife skills: the rolling cut", DownloadUiState.Paused, 31, "96 MB of 310 MB", stateLabel = "Paused"),
                DownloadRowModel("done", "Bouldering footwork drills for beginners", DownloadUiState.Completed, 100, "412 MB", stateLabel = "Completed"),
            )))
        }
        compose.onNodeWithText("Lisbon walking tour, Alfama at dawn").assertIsDisplayed()
        assertGolden(name)
    }

    private fun downloadsFailure(theme: AppearanceSetting, name: String) {
        setGoldenContent(theme = theme) {
            DownloadsScreen(state = DownloadsScreenState.Ready(listOf(
                DownloadRowModel("failed", "Fixing a slow-draining sink", DownloadUiState.Failed, 37, "62 MB of 168 MB", error = "Network connection lost", stateLabel = "Failed", speedLabel = "Speed unavailable", etaLabel = "ETA unavailable"),
                DownloadRowModel("done", "Bouldering footwork drills for beginners", DownloadUiState.Completed, 100, "412 MB", stateLabel = "Completed"),
                DownloadRowModel("canceled", "Sourdough starter, day one", DownloadUiState.Canceled, 12, "34 MB of 286 MB", stateLabel = "Canceled"),
            )))
        }
        compose.onNodeWithText("Stopped: no connection").assertIsDisplayed()
        assertGolden(name)
    }

    @Test
    fun golden_player() = player(AppearanceSetting.Light, "player")

    @Test
    fun golden_player_dark() = player(AppearanceSetting.Dark, "player_dark")

    // The media files do not exist, so playback never starts: the screenshot shows the
    // pre-roll art, the paused controls and no size line. The start position stays 0: a
    // later one is shown or not depending on when the failed controller reports.
    private fun player(theme: AppearanceSetting, name: String) {
        setGoldenContent(theme = theme) {
            PortraitPlayerScreen(
                asset = LocalPlaybackAsset(
                    videoPath = "/data/local/tmp/golden-video.mp4",
                    audioPath = "/data/local/tmp/golden-audio.m4a",
                    title = "Lisbon walking tour, Alfama at dawn",
                    subtitleTracks = listOf(LocalSubtitleTrack("/data/local/tmp/golden-en.vtt", "en", "English", "text/vtt")),
                    audioTracks = listOf(LocalAudioTrack("/data/local/tmp/golden-audio-en.m4a", "en", "Main")),
                ),
                settings = settingsFor(theme), onUpdateSettings = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Lisbon walking tour, Alfama at dawn").assertIsDisplayed()
        compose.waitForIdle()
        assertGolden(name)
    }

    // Fullscreen (ADR 0006): the host rotates to landscape and hides the system bars. The video
    // looks the same in both themes, so one theme is enough. Missing media: playback never
    // starts, so the controls stay up until tapped away.
    @Test
    fun golden_player_fullscreen() {
        setFullscreenPlayer()
        compose.onNodeWithContentDescription("Exit fullscreen").assertIsDisplayed()
        assertGolden("player_fullscreen")
    }

    @Test
    fun golden_player_fullscreen_hidden() {
        setFullscreenPlayer()
        // Left of centre: the centre of the screen is the play/pause button.
        compose.onNodeWithTag(FullscreenVideoTag).performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 0.15f, height * 0.5f)) }
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("Exit fullscreen")).fetchSemanticsNodes().isEmpty() }
        assertGolden("player_fullscreen_hidden")
    }

    private fun setFullscreenPlayer() {
        setGoldenContent {
            PortraitPlayerScreen(
                asset = LocalPlaybackAsset(
                    videoPath = "/data/local/tmp/golden-video.mp4",
                    audioPath = "/data/local/tmp/golden-audio.m4a",
                    title = "Lisbon walking tour, Alfama at dawn",
                ),
                settings = lightSettings, onUpdateSettings = {}, onBack = {},
                initialFullscreen = true,
            )
        }
        compose.waitUntil(10_000) {
            compose.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
                compose.activity.window.decorView.let { it.width > it.height }
        }
        compose.waitForIdle()
        // The window is landscape before the display has finished rotating and hiding the system
        // bars, and Compose cannot see either: wait until the screen itself has gone quiet.
        InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(1_000, 10_000)
        compose.waitForIdle()
    }

    @Test
    fun golden_settings_hub() = settingsHub(AppearanceSetting.Light, "settings_hub")

    @Test
    fun golden_settings_hub_dark() = settingsHub(AppearanceSetting.Dark, "settings_hub_dark")

    private fun settingsHub(theme: AppearanceSetting, name: String) {
        setGoldenContent(theme = theme) { OfflineYTPlayerApp(settingsSnapshot = settingsFor(theme),
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            ) }
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Network, quality and concurrency").assertIsDisplayed()
        assertGolden(name)
    }

    @Test
    fun golden_smallest_supported_portrait() {
        setGoldenContent {
            LibraryScreen(onAdd = {}, onPlay = {}, state = LibraryScreenState.Ready(listOf(LibraryRowModel("compact", "Knife skills: the rolling cut", "720p · 310 MB", completed = false, durationMs = 9 * 60_000L + 15_000L))), settings = lightSettings,
                onUpdateSettings = {},
                onQueryChanged = {},
            )
        }
        compose.onNodeWithText("Knife skills: the rolling cut").assertIsDisplayed()
        assertGolden("smallest_portrait")
    }

    @Test
    fun golden_large_font_library() {
        setGoldenContent(fontScale = 1.30f) {
            LibraryScreen(onAdd = {}, onPlay = {}, state = LibraryScreenState.Ready(listOf(LibraryRowModel("large-font", "Fixing a slow-draining sink", "720p · 168 MB", completed = false, durationMs = 7 * 60_000L + 32_000L))), settings = lightSettings,
                onUpdateSettings = {},
                onQueryChanged = {},
            )
        }
        compose.onNodeWithText("Fixing a slow-draining sink").assertIsDisplayed()
        assertGolden("large_font_library")
    }

    @Test
    fun golden_large_font_settings() {
        setGoldenContent(fontScale = 1.30f) { OfflineYTPlayerApp(settingsSnapshot = lightSettings,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            ) }
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("About").assertIsDisplayed()
        assertGolden("large_font_settings")
    }

    // Audio languages (ADR 0008). The subpage cases are Add's page, the one the ADR calls the
    // Audio languages subpage. Choices are confirmed and the page reopened before the capture,
    // so no press ripple is left on a row.
    @Test
    fun golden_add_audio_summary() {
        setAudioAddContent(shortAudioTracks)
        chooseAudioLanguages("Spanish", "French")
        // Three names do not fit the row at this width, so it counts them and reads them out.
        compose.onNodeWithText("Korean + 2 more", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Audio languages, Korean, Spanish, French").assertIsDisplayed()
        compose.onNodeWithText("About ", substring = true).assertIsDisplayed()
        settle()
        assertGolden("add_audio_summary")
    }

    @Test
    fun golden_add_audio_languages_short() {
        setAudioAddContent(shortAudioTracks)
        chooseAudioLanguages("French")
        openAudioLanguagesPage()
        compose.onNodeWithText("Original, always kept, ", substring = true).assertIsDisplayed()
        compose.onNodeWithText("German").assertIsDisplayed()
        compose.onNodeWithText("Use these languages").assertIsDisplayed()
        settle()
        assertGolden("add_audio_languages_short")
    }

    @Test
    fun golden_add_audio_languages_long() {
        setAudioAddContent(longAudioTracks)
        chooseAudioLanguages("English (track en.4)", "French")
        openAudioLanguagesPage()
        // Dutch at the top: the original and two more rows are scrolled away above it.
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(longAudioTracks.indexOfFirst { it.displayName == "Dutch" })
        compose.onNodeWithText("English (track en.3)").assertIsDisplayed()
        compose.onNodeWithText("English (track en.4)").assertIsDisplayed()
        compose.onNodeWithText("Use these languages").assertIsDisplayed()
        settle()
        assertGolden("add_audio_languages_long")
    }

    // Real media, so the player loads as it does for a Library video: the length and size show,
    // and French plays from its own file with no fallback. A second controller on the same
    // session then pauses it at the start and turns the video track off, which leaves the
    // pre-roll art in the video area as in the other portrait Player goldens: a decoded frame
    // on a surface is not in a window capture. Nothing is tapped, so no ripple is drawn.
    @Test
    fun golden_player_audio_languages() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val directory = File(context.cacheDir, "golden-audio-languages")
        directory.deleteRecursively()
        check(directory.mkdirs())
        fun media(name: String) = File(directory, name).also { file ->
            instrumentation.context.assets.open("playback/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
        }.absolutePath
        val french = media("lang_aac_32k_20s.m4a")
        val asset = LocalPlaybackAsset(
            videoPath = media("lang_video_16x9_20s.mp4"),
            audioPath = media("lang_original_44k_20s.m4a"),
            title = "Lisbon walking tour, Alfama at dawn",
            storedAudio = StoredAudioLanguages(
                originalLanguage = "pt", originalDisplayName = "Portuguese",
                extraTracks = listOf(
                    LocalExtraAudioTrack("en.1", media("lang_long_16k_30s.m4a"), "en", "English"),
                    LocalExtraAudioTrack("fr.1", french, "fr", "French"),
                    LocalExtraAudioTrack("de.1", media("lang_opus_20s.webm"), "de", "German"),
                ),
            ),
        )
        var session: MediaController? = null
        try {
            setGoldenContent {
                PortraitPlayerScreen(
                    asset = asset, settings = lightSettings, onUpdateSettings = {}, onBack = {},
                    rememberedAudioLanguageId = AudioTrackKey.Extra("fr.1"),
                    quality = "720p",
                )
            }
            val token = SessionToken(context, ComponentName(context, PlaybackSessionService::class.java))
            val controller = MediaController.Builder(context, token).buildAsync().get(10, TimeUnit.SECONDS)
            session = controller
            fun <T> onPlayer(read: MediaController.() -> T): T {
                var value: T? = null
                instrumentation.runOnMainSync { value = controller.read() }
                @Suppress("UNCHECKED_CAST")
                return value as T
            }
            // The screen has started playing by itself once its own play() has arrived.
            compose.waitUntil(10_000) {
                onPlayer { playbackState == Player.STATE_READY && playWhenReady && duration > 0L }
            }
            onPlayer {
                pause()
                seekTo(0L)
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                    .build()
            }
            compose.waitUntil(10_000) {
                onPlayer {
                    playbackState == Player.STATE_READY && !isPlaying && currentPosition == 0L &&
                        !currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
                }
            }
            // The screen reads the player every 250 ms.
            Thread.sleep(1_000)
            settle()
            assertEquals(french, onPlayer { playingAudioPath() })
            compose.onNodeWithContentDescription("Audio: French").assertIsDisplayed()
            compose.onNodeWithContentDescription("Position 0:00").assertIsDisplayed()
            compose.onNodeWithText("0:20").assertIsDisplayed()
            compose.onNodeWithText("720p, ", substring = true).assertIsDisplayed()
            assertGolden("player_audio_languages")
        } finally {
            session?.let { controller ->
                instrumentation.runOnMainSync {
                    // The session player outlives this screen: give the video track back.
                    controller.trackSelectionParameters = controller.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                        .build()
                    controller.release()
                }
            }
            directory.deleteRecursively()
        }
    }

    private fun setAudioAddContent(tracks: List<CoreSourceAudioTrack>) {
        setGoldenContent {
            OfflineYTPlayerApp(initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ", sourceAnalysisGateway = GoldenSourceAnalysisGateway(audioAnalysis(tracks)), settingsSnapshot = lightSettings,
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText(GoldenSourceTitle).assertIsDisplayed() }.isSuccess }
    }

    private fun openAudioLanguagesPage() {
        compose.onNodeWithText("Audio languages").performClick()
        compose.onNodeWithText("Use these languages").assertIsDisplayed()
    }

    private fun chooseAudioLanguages(vararg names: String) {
        openAudioLanguagesPage()
        names.forEach { name ->
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(name))
            compose.onNodeWithText(name).performClick()
            compose.onNodeWithText(name).assertIsOn()
        }
        compose.onNodeWithText("Use these languages").performClick()
        compose.onNodeWithText(GoldenSourceTitle).assertIsDisplayed()
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    private fun setResolvedAddContent(theme: AppearanceSetting = AppearanceSetting.Light) {
        setGoldenContent(theme = theme) {
            OfflineYTPlayerApp(initialSharedUrl = "https://youtu.be/dQw4w9WgXcQ", sourceAnalysisGateway = GoldenSourceAnalysisGateway(), settingsSnapshot = settingsFor(theme),
                onLibraryQueryChanged = {},
                onUpdateSettings = {},
            )
        }
        compose.onNodeWithText("Analyze").performClick()
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText(GoldenSourceTitle).assertIsDisplayed() }.isSuccess }
    }

    private fun settingsFor(theme: AppearanceSetting) = if (theme == AppearanceSetting.Dark) darkSettings else lightSettings

    private fun setGoldenContent(fontScale: Float = 1.0f, theme: AppearanceSetting = AppearanceSetting.Light, content: @Composable () -> Unit) {
        compose.setContent {
            val deviceDensity = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density = deviceDensity, fontScale = fontScale)) {
                OfflineYTPlayerTheme(theme) { Surface(modifier = Modifier.fillMaxSize()) { content() } }
            }
        }
        compose.waitForIdle()
    }

    /** Thumbnails decode off the main thread: wait until every one on screen has its image. */
    private fun awaitLibraryThumbnails() {
        compose.waitUntil(5_000) {
            val shown = compose.onAllNodesWithTag(LibraryThumbnailTag, useUnmergedTree = true).fetchSemanticsNodes().size
            val loaded = compose.onAllNodesWithTag(LibraryThumbnailLoadedTag, useUnmergedTree = true).fetchSemanticsNodes().size
            shown > 0 && loaded == shown
        }
        compose.waitForIdle()
    }

    /**
     * Soft two-glow art like the design's thumbnails, drawn in software and written as a
     * lossless PNG so the decoded pixels are the same on every run.
     */
    private fun goldenThumbnail(name: String, glowA: Int, glowB: Int): String {
        val bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(AndroidColor.rgb(28, 32, 44))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = RadialGradient(235f, 55f, 150f, glowA, AndroidColor.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 320f, 180f, paint)
        paint.shader = RadialGradient(65f, 145f, 130f, glowB, AndroidColor.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 320f, 180f, paint)
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "golden-thumbnail-$name.png")
        FileOutputStream(file).use { stream -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) }
        return file.absolutePath
    }

    private fun assertGolden(name: String) {
        compose.waitForIdle()
        val bitmap = compose.onRoot(useUnmergedTree = true).captureToImage().asAndroidBitmap()
        val outputDirectory = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "goldens").apply { mkdirs() }
        val output = File(outputDirectory, "$name.png")
        FileOutputStream(output).use { stream -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "Failed to encode golden screenshot $name" } }
        val actual = bitmapRasterSha256(bitmap)
        File(outputDirectory, "golden-raster-sha256.txt").appendText("$name=$actual\n")
        persistGoldenEvidence(output, name, actual)
        // A case with no pinned hash yet fails like a changed one, so its PNG reaches the CI log.
        val expected = expectedHashes[name].orEmpty()
        assertTrue("Golden '$name' changed. Review the PNG artifact before updating pinned raster SHA-256 variants. actual=$actual expected=${expected.sorted()}", actual in expected)
    }

    private fun persistGoldenEvidence(output: File, name: String, actual: String) {
        // Golden smoke runs on API 29. Instrumentation must publish as the app,
        // not via UiAutomation shell/run-as: those identities cannot reliably
        // traverse app-scoped external storage on the emulator.
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "Golden evidence export requires Android API 29 or later"
        }
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val destination = Environment.DIRECTORY_DOWNLOADS + "/offline-yt-player-goldens/"

        fun publish(filename: String, mimeType: String, bytes: ByteArray) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, destination)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)) {
                "MediaStore refused golden export: $filename"
            }
            try {
                val stream = checkNotNull(resolver.openOutputStream(uri)) {
                    "Cannot open MediaStore golden export: $filename"
                }
                stream.use { it.write(bytes) }
                val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                check(resolver.update(uri, published, null, null) == 1) {
                    "Cannot publish golden export: $filename"
                }
            } catch (failure: Exception) {
                resolver.delete(uri, null, null)
                throw failure
            }
        }

        publish("$name.png", "image/png", output.readBytes())
        publish("$name.sha256", "text/plain", "$name=$actual\n".toByteArray(Charsets.UTF_8))
    }

    private fun bitmapRasterSha256(bitmap: Bitmap): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun updateInt(value: Int) {
            digest.update(((value ushr 24) and 0xff).toByte()); digest.update(((value ushr 16) and 0xff).toByte()); digest.update(((value ushr 8) and 0xff).toByte()); digest.update((value and 0xff).toByte())
        }
        updateInt(bitmap.width); updateInt(bitmap.height)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        pixels.forEach(::updateInt)
        return digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    companion object {
        private val expectedHashes = mapOf(
            "library_empty" to setOf("5b97acb6e5d74c5e4f115dc71bb5d7913689bdccd10de081e9e7275f1bb3560e"),
            "library_populated" to setOf("ccd3b8dfd8b681e6a0e63bf8d9fb4657f82d3c6a425483392afd00adb1d2fa84"),
            "add_invalid" to setOf("b991606f7b2f45b12145810766c8ea03ab5eb7140b76739f39d38a67bbcd43f7", "5d298a0e9a7cf8c2c555b67c69c02cf96c00cb71d80637c406a5629fbb73eae2"),
            "add_resolved" to setOf("091ece8b33a196cc733c2d9b37f8f01bd4f12403866fc76318db730961eed629", "73dddaebcc3998dfd128a203fce4fd57d94f622df2f7fa99253f6d129ed91c86"),
            "download_setup" to setOf("0bda1de4079901e4fa8c63c0195a7187d24423b8c5f41c3820c81a42a74d33c3", "bb5d30cc6a16b11590a1584dea549508a1aa8f3a862ea2ac2fb1da16de8f177d"),
            "downloads_active" to setOf("47a72b1a4f632ac758310896e6ed69ecf9714e0b4563aebfcc93610a9326b9c4", "35fe67e4115fb0aa3f7347730ebcffbe13caed7303f6c753247b38e274c5697d"),
            "downloads_failure" to setOf("a3346bcb43e17a3e3b8d9466e895f2943933cedf1783d44cab5fe9224def4f5a", "b06bb6fc00bb0ceaee5a3447c02fa791056fce587dac49f60f2adc102bd9d81b"),
            "player" to setOf("a512e014ad474cbab4499d541de05346b1eaae8b753d3d5f46f22b593f5c7a83", "8188e84e722a09bf5373b56a73b9849514d38e1c008db1d7b56441072db5e49c"),
            "settings_hub" to setOf("a68cc7567ef4882bdd48cc33d33843bc3e1c0c809b0e87d7a5adb2bc1cdd276c"),
            "smallest_portrait" to setOf("3ed5f9fcbf0d71b9d6bbb9da2cad15f15ff660282ec3f48c7c6cf05346214308"),
            "large_font_library" to setOf("e7c9287fde8983b149af7ff7c62ef6ae776bbbe06319256013ba1fae9cf18d2c"),
            "large_font_settings" to setOf("91bca90a1034e9b9fcf3812f4234f8358629212317c1c8b34c2e60daa58e51fd", "d417704f3024082fe178b853f70623aed0dfd23d614b90aa09c0cc9c81d4c649"),
            "library_populated_dark" to setOf("c4e590ce4e5b4a942ff0963e3d4dc8721918dfcb5baae4e45bc45710d7d48e9e", "cfdf1dbaaa46499cffe6a52251abda58992afe2e7b4971804196015ce614cb5c"),
            "add_resolved_dark" to setOf("b650a1297943b2895f32c6fb8871d7eeaa1f8379ac2ae5a85805068ba89df8aa", "10fafbe810fe4c303619452fe857a6f3fc7a2307ec79fb0ed5b6838a61e38063"),
            "downloads_active_dark" to setOf("4f24c478230a8d72b1c412600866795ca21ec021abbf73c64e54566e4c44d09e", "9f47ad5cac8634c5c1dc4f52d9f1414ac9922a9edc66d070ebf57e7b581990f7"),
            "downloads_failure_dark" to setOf("97c8c5d023ecc4b3b1ffecdec46d9fa640bd15651ab5995ea55a901a646ec7c2", "dd8f684fa2a7a67995faa4e45a694e5bdee59a84f47bf67019c42afa1bd9cd73"),
            "player_dark" to setOf("1f1aaee4138dfd8e9f6c2967bffcb490163fef8f6d2b70c92b7cb4e67c3f851f"),
            "settings_hub_dark" to setOf("f7566f0d3ab0d2c4ef786c201d3a0d1469127b78e654d7ed3fa45944ad716216", "bec2cebd2d85e2cbdbbfe4d13f8b543577998ef2818aaf6b568c5319bc327ae9"),
            "player_fullscreen" to setOf("4ca7362a4730e89f92c04b8874d75b186b38dd51d4af2d128695dd5a5445b6b4"),
            "player_fullscreen_hidden" to setOf("95690d70db37deb20d39b15cc3e4f284368603c738e6c1003d7b18f02c40a27f"),
            "add_audio_summary" to setOf("444f24ce313bc5748f7366801894c57dc21ca0fa206cbcc02dd3aee2c077e4d8", "55c58cbb3b27280eb79f9b35869b60e5dc4305a23d5680449a09e08f21f32520"),
            "add_audio_languages_short" to setOf("4e013d086f5a9092158e8d4773f5f2c1fa2b7c87220d7d730c2166baf74aa235", "9641240056da1881da241dad5fb262d6decb79d266e2dc31556af5ea4a265e3f"),
            "add_audio_languages_long" to setOf("0276e76aaa7a6a23872cc926fd95ee0a8745eb4e0504805acb93e0370a4dcadf", "abd3694097a1e78e4769b7bf220a2b3c345ca8db41a56339987c8c5987a9b1c6"),
            "player_audio_languages" to setOf("0bfddf62acd0930f44a28022ac520b893b56a0a619502b3d83afa20c15d3f49d", "de030a5977063edc79cb1a0081e9a94de6737ddbcf836252439dfe86bde52d0e"),
        )
    }
}

private const val GoldenSourceTitle = "Bouldering footwork drills for beginners"

// No thumbnail URL: the card draws its placeholder art without any network attempt.
private class GoldenSourceAnalysisGateway(
    private val analysis: CoreSourceAnalysis = CoreSourceAnalysis(
        sourceUrl = "https://youtu.be/dQw4w9WgXcQ", title = GoldenSourceTitle, durationMs = 18 * 60_000L + 4_000L,
        thumbnailUrl = null, qualityLabel = "720p", estimatedBytes = 412_000_000,
        qualityOptions = listOf(
            CoreSourceQualityChoice("1080p", 780_000_000), CoreSourceQualityChoice("720p", 412_000_000),
            CoreSourceQualityChoice("480p", 220_000_000), CoreSourceQualityChoice("Audio only", 18_000_000),
        ),
        subtitleOptions = listOf(CoreSourceSubtitleChoice("en", "en", "English", "vtt", false)),
        sourceProvider = "youtube",
    ),
) : AppSourceAnalysisGateway {
    override fun analyze(sourceUrl: String): CoreGatewayResult<CoreSourceAnalysis> = CoreGatewayResult(value = analysis, error = null)
    override fun close() = Unit
}

private fun audioTrack(trackId: String, language: String, name: String, megabytes: Int, original: Boolean = false) =
    CoreSourceAudioTrack(trackId, language, name, original, megabytes * 1_000_000L)

private val shortAudioTracks = listOf(
    audioTrack("ko.1", "ko", "Korean", 18, original = true),
    audioTrack("es.1", "es", "Spanish", 17),
    audioTrack("fr.1", "fr", "French", 19),
    audioTrack("de.1", "de", "German", 16),
)

// Longer than the page, with two tracks that share a name.
private val longAudioTracks = listOf(
    audioTrack("ko.1", "ko", "Korean", 18, original = true),
    audioTrack("ar.1", "ar", "Arabic", 17),
    audioTrack("bn.1", "bn", "Bengali", 16),
    audioTrack("nl.1", "nl", "Dutch", 17),
    audioTrack("en.3", "en", "English", 18),
    audioTrack("en.4", "en", "English", 21),
    audioTrack("fr.1", "fr", "French", 19),
    audioTrack("de.1", "de", "German", 16),
    audioTrack("hi.1", "hi", "Hindi", 17),
    audioTrack("id.1", "id", "Indonesian", 16),
    audioTrack("it.1", "it", "Italian", 17),
    audioTrack("ja.1", "ja", "Japanese", 18),
    audioTrack("pt.1", "pt", "Portuguese", 17),
    audioTrack("es.1", "es", "Spanish", 17),
    audioTrack("tr.1", "tr", "Turkish", 16),
    audioTrack("vi.1", "vi", "Vietnamese", 16),
)

// The qualities keep their audio in a separate file, so extra languages can be chosen; their
// sizes are the video alone, and the original audio is added to them.
private fun audioAnalysis(tracks: List<CoreSourceAudioTrack>) = CoreSourceAnalysis(
    sourceUrl = "https://youtu.be/dQw4w9WgXcQ", title = GoldenSourceTitle, durationMs = 18 * 60_000L + 4_000L,
    thumbnailUrl = null, qualityLabel = "720p", estimatedBytes = 394_000_000,
    qualityOptions = listOf(
        CoreSourceQualityChoice("1080p", 762_000_000, separateAudio = true),
        CoreSourceQualityChoice("720p", 394_000_000, separateAudio = true),
        CoreSourceQualityChoice("480p", 202_000_000, separateAudio = true),
    ),
    subtitleOptions = listOf(CoreSourceSubtitleChoice("en", "en", "English", "vtt", false)),
    audioOptions = listOf(CoreSourceAudioChoice("140", "AAC", "m4a", 128_000, 18_000_000, isDefault = true)),
    sourceProvider = "youtube",
    audioTracks = tracks,
)

private class RejectingSourceAnalysisGateway : AppSourceAnalysisGateway {
    override fun analyze(sourceUrl: String): CoreGatewayResult<CoreSourceAnalysis> = CoreGatewayResult(value = null, error = CoreGatewayError(kind = "invalid_fixture", message = "Invalid fixture URL", retryable = false))
    override fun close() = Unit
}
