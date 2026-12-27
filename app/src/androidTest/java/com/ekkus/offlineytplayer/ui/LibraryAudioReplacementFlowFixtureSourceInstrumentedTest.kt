package com.ekkus.offlineytplayer.ui

// Needs a core built with `cargo build -p offline-yt-core --features fixture-sources` and is
// skipped with any other. Do not add it to the default smoke lists, which build the default core
// and must not contain a skipped test.

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.MainActivityDependencyOverrides
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiLibraryPlaybackGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiSourceAnalysisGateway
import com.ekkus.offlineytplayer.playback.playingAudioPath
import com.ekkus.offlineytplayer.playback.stopPlaybackServiceIfRunning
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * One video's audio languages from first addition to the removal of a replaced one (ADR 0008), in
 * one flow through the Library: French is added, German and Spanish replace it, one of them fails
 * and is retried, a replacement file is deleted and another damaged, both are repaired, and only
 * then is French removed. Three fetches fail on the way, each a different way:
 *
 * - at resolve time: the manifest cannot be read when an addition and a repair are asked for;
 * - for lack of space: the manifest declares a file larger than this device's free space;
 * - at scheduling: the core queues the download and the app is told Android refused it, which is
 *   the one answer this test fakes.
 *
 * After each step the records, the files and their bytes, the download queue, the inventory and
 * the remembered choice are compared with what is expected. Playback is through the real Player,
 * with the fixture server closing every connection, and finally stopped.
 */
@RunWith(AndroidJUnit4::class)
class LibraryAudioReplacementFlowFixtureSourceInstrumentedTest : LibraryAudioLanguagesTestBase() {
    private class Language(val name: String, val trackId: String, val fixture: String, val sampleRate: Int) {
        val original get() = trackId == "en.1"
        val assetId get() = if (original) "audio" else "audio:${trackId.substringBefore('.')}:$trackId"
        val file get() = if (original) "audio.m4a" else "audio/$trackId.${fixture.substringAfterLast('.')}"
    }

    private val english = Language("English", "en.1", "lang_original_44k_20s.m4a", OriginalSampleRate)
    private val french = Language("French", "fr.1", FrenchFixture, 32_000)
    private val german = Language("German", "de.1", GermanFixture, GermanSampleRate)
    private val spanish = Language("Spanish", "es.1", "lang_long_16k_30s.m4a", 16_000)

    /** The next request to fetch a language again is queued and reported as not scheduled. */
    @Volatile
    private var refuseScheduling = false
    private val refused = CopyOnWriteArrayList<String>()

    private lateinit var manifestUrl: String
    private lateinit var item: String

    // What the Library, its directory and the queue must hold now.
    private val files = sortedMapOf<String, ByteArray>()
    private val assets = sortedSetOf<String>()
    private val queue = mutableMapOf<String, CoreDownloadState>()
    private val tracks = mutableMapOf<String, Pair<CoreAudioFileState, CoreDownloadState?>>()
    private var remembered: String? = null

    override fun installOverrides() {
        MainActivityDependencyOverrides.installForInstrumentation(
            sourceFactory = { GeneratedUniffiSourceAnalysisGateway.open() },
            controlsFactory = { RefusingControls(GeneratedUniffiDownloadControlGateway.open(it)) },
        )
    }

    @Test
    fun aReplacedLanguageGoesOnlyAfterFailuresLossAndRepairAreBehindIt() {
        manifestUrl = server.url(ManifestFile)
        server.manifest = manifest()
        assumeFixtureSource(manifestUrl)
        item = itemOf(manifestUrl)

        downloadTheVideo()
        addFrenchAfterAResolveFailure()
        playOffline(files = 2, english, french)
        replaceFrenchWithSpanishTooLargeForTheDevice()
        playOffline(files = 3, french, german, french)
        retrySpanishFirstRefusedByTheScheduler()
        playOffline(files = 4, french, spanish, german)
        loseGerman()
        // German is still the choice, its file gone: the original plays and the choice stays.
        playOffline(files = 3, english)
        repairGermanAfterAResolveFailure()
        playOffline(files = 4, german)
        damageSpanishWhileTheRemovalIsAskedAbout()
        playOffline(files = 3, german, french, german)
        repairSpanishAfterASpaceFailure()
        playOffline(files = 4, german, spanish, french)
        removeFrench()
        everythingKeptPlaysWithTheServerGone()
    }

    private fun downloadTheVideo() {
        seedDownload(manifestUrl, item, listOf(video(item), original(item)), manifestUrl)
        openApp().use {
            awaitCompleted(manifestUrl)
            openPage()
            row("English").assertIsOn().assertIsNotEnabled()
            listOf(french, german, spanish).forEach {
                scrollTo(isToggleable() and hasText(it.name))
                row(it.name).assertIsOff().assertIsEnabled()
            }
            files["video.mp4"] = asset("lang_video_20s.mp4")
            files[english.file] = asset(english.fixture)
            assets += listOf("audio", "video")
            queue[manifestUrl] = CoreDownloadState.COMPLETED
            assertState("the video is downloaded")
        }
    }

    private fun addFrenchAfterAResolveFailure() {
        openApp().use {
            openPage()
            toggle(french)
            server.manifest = null
            useTheseLanguages()
            awaitNotice("Could not add French: The fixture server could not be reached.")
            assertEquals(0, requestsFor(french))
            assertState("French could not be resolved")

            server.manifest = manifest()
            toggle(french)
            useTheseLanguages()
            arrives(french)
            assertState("French is added")
        }
        assertEquals(1, requestsFor(french))
    }

    private fun replaceFrenchWithSpanishTooLargeForTheDevice() {
        assertTrue("the declared file has to be larger than the free space", context.filesDir.usableSpace < TooLarge)
        server.manifest = manifest(oversized = spanish)
        openApp().use {
            openPage()
            toggle(french)
            toggle(german)
            toggle(spanish)
            compose.onNodeWithText(
                "German, Spanish are downloaded first. French stays on this phone until you remove it.",
                substring = true,
            ).assertIsDisplayed()
            useTheseLanguages()
            arrives(german)
            awaitState(job(spanish), CoreDownloadState.FAILED)
            queue[job(spanish)] = CoreDownloadState.FAILED
            tracks[spanish.trackId] = CoreAudioFileState.NotSaved to CoreDownloadState.FAILED
        }
        server.manifest = manifest()
        // Refused before a byte of it was asked for.
        assertEquals(0, requestsFor(spanish))
        openApp().use {
            openPage()
            awaitNotice("Could not add Spanish: not enough storage space. Free some space, then try again.")
            awaitNotice("French was kept.")
            assertRemovalNotOffered()
            scrollTo(hasText("Download failed: not enough storage space", substring = true))
            scrollTo(isToggleable() and hasText("French"))
            row("French").assertIsOn()
            assertState("Spanish did not fit")
        }
    }

    private fun retrySpanishFirstRefusedByTheScheduler() {
        openApp().use {
            openPage()
            refuseScheduling = true
            tap(hasContentDescription("Retry Spanish audio"))
            awaitNotice("Spanish audio was queued but Android could not start it.")
            assertEquals(listOf(spanish.trackId), refused.toList())
            queue[job(spanish)] = CoreDownloadState.QUEUED
            tracks[spanish.trackId] = CoreAudioFileState.NotSaved to CoreDownloadState.QUEUED
            awaitNotice("French was kept.")
            assertRemovalNotOffered()
            scrollTo(hasText("Queued, but Android could not start it."))
            assertEquals(0, requestsFor(spanish))
            assertState("Spanish is queued and was not started")

            // Android is asked again, by the real scheduler.
            tap(hasContentDescription("Retry Spanish audio"))
            arrives(spanish)
            awaitNotice("Spanish audio is saved.")
            awaitNotice("French is still on this phone.")
            assertRemovalOffered()
            assertState("Spanish is saved and French is only offered for removal")
        }
        assertEquals(1, requestsFor(spanish))
    }

    private fun loseGerman() {
        assertTrue(file(german).delete())
        files.remove(german.file)
        tracks[german.trackId] = CoreAudioFileState.Missing to null
        openApp().use {
            openPage()
            awaitNotice("German needs attention: its file is missing.")
            assertRemovalNotOffered()
            scrollTo(hasText("File is missing. Repair it or remove it."))
            compose.onNode(isToggleable() and hasText("German")).assertDoesNotExist()
            assertState("German's file is deleted")
        }
    }

    private fun repairGermanAfterAResolveFailure() {
        openApp().use {
            openPage()
            awaitTheSourceRead()
            server.manifest = null
            tap(hasContentDescription("Repair German audio"))
            awaitNotice("Could not repair German: The fixture server could not be reached.")
            assertRemovalNotOffered()
            assertState("German could not be resolved")

            server.manifest = manifest()
            tap(hasContentDescription("Repair German audio"))
            arrives(german)
            awaitNotice("German audio is repaired.")
            assertRemovalOffered()
            assertState("German is repaired")
        }
        assertEquals(2, requestsFor(german))
    }

    private fun damageSpanishWhileTheRemovalIsAskedAbout() {
        val damaged = "not the Spanish audio".toByteArray()
        openApp().use {
            openPage()
            awaitNotice("French is still on this phone.")
            tap(hasText("Remove French"))
            compose.onNodeWithText("Confirm removal").assertIsEnabled()

            file(spanish).writeBytes(damaged)
            files[spanish.file] = damaged
            tracks[spanish.trackId] = CoreAudioFileState.Damaged to null
            val warning = hasText("French can't be removed now.", substring = true) and
                hasText("Spanish needs attention: its file is damaged.", substring = true)
            compose.waitUntil(15_000) { exists(warning) }
            compose.onNodeWithText("Confirm removal").assertIsNotEnabled()
            compose.onNodeWithText("Cancel removal").performClick()
            awaitNotice("Spanish needs attention: its file is damaged.")
            assertRemovalNotOffered()
            scrollTo(hasText("File is damaged. Repair it or remove it."))
            assertState("Spanish's file is damaged")
        }
    }

    private fun repairSpanishAfterASpaceFailure() {
        server.manifest = manifest(oversized = spanish)
        openApp().use {
            openPage()
            awaitTheSourceRead()
            tap(hasContentDescription("Repair Spanish audio"))
            awaitState(job(spanish), CoreDownloadState.FAILED)
            queue[job(spanish)] = CoreDownloadState.FAILED
            tracks[spanish.trackId] = CoreAudioFileState.Damaged to CoreDownloadState.FAILED
            awaitNotice("Could not repair Spanish: not enough storage space. Free some space, then try again.")
            assertRemovalNotOffered()
            assertEquals(1, requestsFor(spanish))
            assertState("the repair of Spanish did not fit")

            server.manifest = manifest()
            tap(hasContentDescription("Retry Spanish audio"))
            arrives(spanish)
            awaitNotice("Spanish audio is repaired.")
            assertRemovalOffered()
            assertState("Spanish is repaired")
        }
        assertEquals(2, requestsFor(spanish))
    }

    private fun removeFrench() {
        openApp().use {
            openPage()
            awaitNotice("French is still on this phone.")
            tap(hasText("Remove French"))
            compose.onNodeWithText("Remove French from this phone? Frees ${size(french.fixture)}.").assertIsDisplayed()
            compose.onNodeWithText("Cancel removal").performClick()
            assertState("the removal is canceled")

            awaitNotice("French is still on this phone.")
            tap(hasText("Remove French"))
            compose.onNodeWithText("Confirm removal").performClick()
            compose.waitUntil(15_000) { "audio:fr:fr.1" !in assetIds(manifestUrl) }
            files.remove(french.file)
            assets.remove(french.assetId)
            queue.remove(job(french))
            tracks.remove(french.trackId)
            // French was the choice.
            remembered = null
            assertState("French is removed")
        }
    }

    private fun everythingKeptPlaysWithTheServerGone() {
        server.close()
        AudioLanguageChanges.forgetProcessForTests(context)
        openApp().use {
            openPage()
            listOf(english, german, spanish).forEach {
                scrollTo(isToggleable() and hasText(it.name))
                row(it.name).assertIsOn()
            }
            // Neither stored nor, with no source to ask, offered.
            scrollTo(hasText("More languages could not be listed.", substring = true))
            compose.onNode(hasText("French", substring = true) and isToggleable()).assertDoesNotExist()
            assertState("the page with the server gone")
        }
        playOffline(files = 3, english, german, spanish)
        // The last choice is the one the video opens with.
        playOffline(files = 3, spanish)
        assertState("after playing with the server gone")
    }

    /**
     * Opens the video in a new activity and player with the server answering nothing. The first
     * language is what it must open with; each later one is chosen with the Audio control. Every
     * one has to be the selected track, with its own file, and play on.
     */
    private fun playOffline(files: Int, first: Language, vararg then: Language) {
        server.offline = true
        val requests = server.requests.size
        openApp().use {
            compose.waitUntil(20_000) { exists(hasText(Title)) }
            compose.libraryAction("Details")
            val play = hasClickAction() and (hasText("Play") or hasText("Continue at", substring = true))
            compose.waitUntil(15_000) { exists(play) }
            compose.onNode(play).performClick()
            assertPlays(first, files)
            then.forEach {
                choose(it)
                assertPlays(it, files)
                remembered = it.trackId.takeUnless { _ -> it.original }
                compose.waitUntil(10_000) { playback(manifestUrl).selectedAudioTrackId == remembered }
            }
        }
        stopPlaybackServiceIfRunning()
        assertEquals("playback asked the server for something", requests, server.requests.size)
        server.offline = false
        assertState("after playing ${(listOf(first) + then).joinToString { it.name }}")
    }

    private fun assertPlays(language: Language, files: Int) {
        val control = hasContentDescription("Audio: ${language.name}")
        compose.waitUntil(20_000) { exists(control) }
        awaitPlayer("${language.name} selected") {
            playbackState == Player.STATE_READY || playbackState == Player.STATE_ENDED
        }
        // From the start: these videos are 20 seconds long and keep their position.
        instrumentation.runOnMainSync {
            servicePlayer?.seekTo(0L)
            servicePlayer?.play()
        }
        val expected = file(language).canonicalPath
        awaitPlayer("${language.name} playing") {
            isPlaying && playingAudioPath()?.let { File(it).canonicalPath } == expected &&
                audioFormat?.sampleRate == language.sampleRate
        }
        var from = 0L
        instrumentation.runOnMainSync { from = requireNotNull(servicePlayer).currentPosition }
        awaitPlayer("${language.name} advancing") { isPlaying && currentPosition >= from + 500 }
        instrumentation.runOnMainSync {
            val player = requireNotNull(servicePlayer)
            assertNull(player.playerError)
            assertEquals(
                "audio files loaded",
                files,
                player.currentTracks.groups.count { it.type == C.TRACK_TYPE_AUDIO },
            )
        }
    }

    private fun awaitPlayer(what: String, condition: androidx.media3.exoplayer.ExoPlayer.() -> Boolean) {
        var seen = false
        var last = ""
        runCatching {
            compose.waitUntil(20_000) {
                instrumentation.runOnMainSync {
                    val player = servicePlayer
                    seen = player != null && player.condition()
                    last = player?.run {
                        "state=$playbackState playing=$isPlaying at=$currentPosition " +
                            "rate=${audioFormat?.sampleRate} file=${playingAudioPath()}"
                    } ?: "no player"
                }
                seen
            }
        }.onFailure { throw AssertionError("$what: $last", it) }
    }

    /** Taps the Audio control until it names [language]. */
    private fun choose(language: Language) {
        repeat(4) {
            val shown = shownAudio()
            if (shown == language.name) return
            compose.tapAudioControl(shown)
            compose.waitUntil(10_000) { shownAudio() != shown }
        }
        assertEquals(language.name, shownAudio())
    }

    private fun shownAudio(): String = compose.onNode(hasContentDescription("Audio: ", substring = true))
        .fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single().removePrefix("Audio: ")

    private fun openPage() {
        compose.waitUntil(20_000) { exists(hasText(Title)) }
        compose.libraryAction("Details")
        compose.waitUntil(15_000) { exists(hasText("Audio languages")) }
        compose.onNodeWithText("Audio languages").performClick()
        compose.waitUntil(10_000) { exists(isToggleable() and hasText("English")) }
    }

    /** The source has been read, so a later change to the manifest is met by the request made next. */
    private fun awaitTheSourceRead() =
        compose.waitUntil(15_000) { !exists(hasText("Looking for more languages…")) }

    /** Waits until the page's list holds [matcher], and brings it into view. */
    private fun scrollTo(matcher: SemanticsMatcher) =
        compose.waitUntil(20_000) {
            runCatching { compose.onNode(hasScrollToNodeAction()).performScrollToNode(matcher) }.isSuccess
        }

    private fun tap(matcher: SemanticsMatcher) {
        scrollTo(matcher)
        compose.onNode(matcher and hasClickAction()).performClick()
    }

    private fun toggle(language: Language) = tap(isToggleable() and hasText(language.name))

    private fun useTheseLanguages() = compose.onNodeWithText("Use these languages").performClick()

    /** The results are one item of the list, so the removal buttons are there when a notice is. */
    private fun awaitNotice(text: String) = scrollTo(hasText(text, substring = true))

    private fun assertRemovalNotOffered() = compose.onNodeWithText("Remove French").assertDoesNotExist()

    private fun assertRemovalOffered() {
        compose.waitUntil(15_000) { exists(hasText("Remove French")) }
    }

    private fun job(language: Language) = "${language.assetId}@$manifestUrl"

    private fun file(language: Language) = File(itemDirectory(item), language.file)

    private fun requestsFor(language: Language) = server.requests.count { it == language.fixture }

    /** The queued file of [language] arrives and is exactly the source's. */
    private fun arrives(language: Language) {
        val bytes = asset(language.fixture)
        // The file too: a repair starts beside the finished record of the download before it.
        compose.waitUntil(60_000) {
            file(language).let { it.isFile && it.readBytes().contentEquals(bytes) } &&
                downloads().any { it.first == job(language) && it.second == CoreDownloadState.COMPLETED }
        }
        files[language.file] = bytes
        assets += language.assetId
        queue[job(language)] = CoreDownloadState.COMPLETED
        tracks[language.trackId] = CoreAudioFileState.Present to null
    }

    private fun awaitState(jobId: String, state: CoreDownloadState) =
        compose.waitUntil(60_000) { downloads().any { it.first == jobId && it.second == state } }

    private fun assertState(step: String) {
        val directory = itemDirectory(item)
        val found = directory.walkTopDown().filter(File::isFile).associateBy { it.relativeTo(directory).path }
        assertEquals("files after: $step", files.keys.toList(), found.keys.sorted())
        files.forEach { (name, bytes) ->
            assertArrayEquals("bytes of $name after: $step", bytes, found.getValue(name).readBytes())
        }
        assertEquals("records after: $step", assets.toList(), assetIds(manifestUrl))
        assertEquals("queue after: $step", queue.toMap(), downloads().toMap())
        assertEquals("remembered choice after: $step", remembered, playback(manifestUrl).selectedAudioTrackId)
        GeneratedUniffiLibraryPlaybackGateway.open(database.absolutePath).use { gateway ->
            val inventory = gateway.listAudioInventory(context.filesDir.absolutePath)
            assertNull(inventory.error)
            assertEquals(
                "inventory after: $step",
                tracks.toMap(),
                requireNotNull(inventory.value)[manifestUrl].orEmpty()
                    .associate { it.trackId to (it.fileState to it.downloadState) },
            )
        }
    }

    private fun manifest(oversized: Language? = null): ByteArray {
        val listed = listOf(english, french, german, spanish).map {
            JSONObject()
                .put("track_id", it.trackId)
                .put("language", it.trackId.substringBefore('.'))
                .put("name", it.name)
                .put("original", it.original)
                .put("file", it.fixture)
                .put("bytes", if (it === oversized) TooLarge else asset(it.fixture).size.toLong())
        }
        return JSONObject()
            .put("title", Title)
            .put("duration_ms", 20_000)
            .put("audio_tracks", JSONArray(listed))
            .toString()
            .toByteArray()
    }

    private inner class RefusingControls(
        private val real: AppDownloadControlGateway,
    ) : AppDownloadControlGateway by real {
        /** The core queues it as ever; only Android's answer is replaced. */
        override fun repairAudioLanguage(
            libraryRoot: String,
            itemId: String,
            trackId: String,
        ): CoreGatewayResult<String> {
            val added = real.repairAudioLanguage(libraryRoot, itemId, trackId)
            if (!refuseScheduling || added.value == null) return added
            refuseScheduling = false
            refused += trackId
            return CoreGatewayResult(
                value = null,
                error = CoreGatewayError("scheduler_rejected", "Android runtime scheduling was rejected", true),
            )
        }
    }

    private companion object {
        /** Under the core's own limit on a file, and more than a test device has free. */
        const val TooLarge = 60L * 1024 * 1024 * 1024
    }
}
