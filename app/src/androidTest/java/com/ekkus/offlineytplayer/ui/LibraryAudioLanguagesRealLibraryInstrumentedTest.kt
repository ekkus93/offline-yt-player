package com.ekkus.offlineytplayer.ui

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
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
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.MainActivity
import com.ekkus.offlineytplayer.MainActivityDependencyOverrides
import com.ekkus.offlineytplayer.coregateway.AppDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.AppSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.CoreGatewayError
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreReplacedAudioRemoval
import com.ekkus.offlineytplayer.coregateway.CoreSourceAnalysis
import com.ekkus.offlineytplayer.coregateway.CoreSourceAudioTrack
import com.ekkus.offlineytplayer.coregateway.CoreSourceQualityChoice
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiDownloadControlGateway
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiLibraryMutationGateway
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Audio languages page of a real Library row (ADR 0008): the app, its database, its download
 * worker and its core are the production ones, and the media comes from a server on this device.
 * The videos are downloaded from plans written into the database, as the core stores them.
 *
 * Only a YouTube source names extra languages in a release, so these tests replace one thing: the
 * languages offered come from a fake analysis gateway. The core resolves the source again itself
 * to add one, so there the page's "add" is refused; the second test checks that, then queues the
 * language download the core would have queued and lets the app run it. A successful add from the
 * page is in [LibraryAddAudioLanguageFixtureSourceInstrumentedTest].
 */
@RunWith(AndroidJUnit4::class)
class LibraryAudioLanguagesRealLibraryInstrumentedTest : LibraryAudioLanguagesTestBase() {
    /** Replaces the core's answer to "add this language" where a test needs a certain failure. */
    @Volatile
    private var adding: ((String) -> CoreGatewayResult<String>)? = null

    private val analyzed = CopyOnWriteArrayList<String>()

    /** What the fake source answers; by default the original and German. */
    private var offering: (String) -> CoreGatewayResult<CoreSourceAnalysis> = { url ->
        offeringTracks(
            url,
            listOf(
                CoreSourceAudioTrack("en.1", "en", "English", true, null),
                CoreSourceAudioTrack("de.1", "de", "German", false, OfferedGermanBytes),
            ),
        )
    }

    override fun installOverrides() {
        MainActivityDependencyOverrides.installForInstrumentation(
            sourceFactory = { OfferingSource() },
            controlsFactory = { FaultyControls(GeneratedUniffiDownloadControlGateway.open(it)) },
        )
    }

    @Test
    fun removingALanguageDeletesItFromThePageTheDatabaseAndTheDisk() {
        val item = "audio-languages-remove"
        seedDownload(item, item, listOf(video(item), original(item), french(item), german(item)))

        openApp().use {
            awaitCompleted(item)
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "audio/fr.1.m4a", "video.mp4")
            openAudioLanguages("English, German, French")

            row("English").assertIsOn().assertIsNotEnabled()
            compose.onNode(isToggleable() and hasText("Original, always kept, ${size(OriginalFixture)}"))
                .assert(hasText("English")).assertIsOn().assertIsNotEnabled().assertHeightIsAtLeast(48.dp)
            row("French").assertIsOn().assertIsEnabled().assert(hasText(size(FrenchFixture)))
            row("German").assertIsOn().assertIsEnabled().assert(hasText(size(GermanFixture)))
            assertEquals(listOf(canonicalUrl(item)), analyzed.distinct())

            row("French").performClick()
            row("French").assertIsOff()
            compose.onNodeWithText("French is deleted from this phone.", substring = true).assertIsDisplayed()
            // Nothing is deleted before the page's action is pressed.
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "audio/fr.1.m4a", "video.mp4")
            compose.onNodeWithText("Use these languages").performClick()
            compose.onNodeWithText("Confirm removal").performClick()

            awaitSummary("English, German")
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "video.mp4")
            assertEquals(listOf("de.1"), playback(item).extraAudioTracks.map { it.trackId })
            assertEquals(listOf("audio", "audio:de:de.1", "video"), assetIds(item))

            compose.onNodeWithText("Audio languages").performClick()
            awaitRow("German")
            row("French").assertDoesNotExist()
            row("English").assertIsOn().assertIsNotEnabled()
        }

        // A new activity reads the Library again.
        openApp().use {
            openAudioLanguages("English, German")
            row("French").assertDoesNotExist()
            row("German").assertIsOn()
        }
    }

    /**
     * The source's default original is in another container than the stored one, so a language
     * added now is fetched in the stored one's: the row and the footer state that stream's size,
     * or that it is unknown, never the default's.
     */
    @Test
    fun offeredSizesAreThoseBesideTheStoredOriginalsContainer() {
        val item = "audio-languages-sizes"
        offering = { url ->
            offeringTracks(
                url,
                listOf(
                    CoreSourceAudioTrack("en.1", "en", "English", true, null),
                    CoreSourceAudioTrack(
                        "de.1", "de", "German", false, 9_900_000L,
                        mapOf("m4a" to OfferedGermanBytes, "webm" to 9_900_000L),
                    ),
                    CoreSourceAudioTrack(
                        "es.1", "es", "Spanish", false, 5_500_000L,
                        mapOf("m4a" to null, "webm" to 5_500_000L),
                    ),
                ),
            )
        }
        seedDownload(item, item, listOf(video(item), original(item)))
        val original = asset(OriginalFixture).size.toLong()

        openApp().use {
            awaitCompleted(item)
            openAudioLanguages("English")
            awaitRow("German")
            row("German").assert(hasText(DisplayFormat.bytes(OfferedGermanBytes)))
            scrollTo("Spanish")
            row("Spanish").assert(hasText("Size unknown"))

            scrollTo("German")
            row("German").performClick()
            compose.onNodeWithText("2 languages, ${DisplayFormat.bytes(original + OfferedGermanBytes)} of audio")
                .assertIsDisplayed()
            scrollTo("Spanish")
            row("Spanish").performClick()
            compose.onNodeWithText("3 languages, size unknown").assertIsDisplayed()
        }
    }

    @Test
    fun aLanguageDownloadedForALibraryVideoArrivesOnThePageAndPlays() {
        val item = "audio-languages-add"
        val languageJob = "audio:de:de.1@$item"
        seedDownload(item, item, listOf(video(item), original(item)))

        openApp().use {
            awaitCompleted(item)
            openAudioLanguages("English")
            row("English").assertIsOn().assertIsNotEnabled()
            awaitRow("German")
            row("German").assertIsOff().assertIsEnabled().assert(hasText(DisplayFormat.bytes(OfferedGermanBytes)))

            row("German").performClick()
            compose.onNodeWithText("Use these languages").performClick()
            // The production core cannot resolve a fixture source, and says so.
            compose.waitUntil(15_000) { exists(hasText("Could not add German", substring = true)) }
            assertEquals(listOf(item), downloads().map { it.first })
        }

        seedDownload(languageJob, item, listOf(german(item)))

        // Opening the app schedules the waiting download; its worker attaches it to the video.
        openApp().use {
            awaitCompleted(languageJob)
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "video.mp4")
            assertArrayEquals(asset(GermanFixture), File(itemDirectory(item), "audio/de.1.webm").readBytes())
            assertEquals(listOf("de.1"), playback(item).extraAudioTracks.map { it.trackId })
            assertEquals(listOf("audio", "audio:de:de.1", "video"), assetIds(item))

            openAudioLanguages("English, German")
            row("German").assertIsOn().assertIsEnabled().assert(hasText(size(GermanFixture)))

            // And from that real row to the Player.
            compose.onNodeWithContentDescription("Back to video details").performClick()
            compose.onNodeWithText("Play").performClick()
            awaitSampleRate(OriginalSampleRate)
            compose.tapAudioControl("English")
            compose.onNodeWithContentDescription("Audio: German").assertIsDisplayed()
            awaitSampleRate(GermanSampleRate)
        }
    }

    /**
     * A language file deleted outside the app (ADR 0008). The source no longer offers French, so
     * the stale record can only be removed, which needs an explicit confirmation.
     */
    @Test
    fun aDeletedLanguageFileIsShownAsMissingAndItsStaleRecordCanBeRemoved() {
        val item = "audio-languages-missing"
        seedDownload(item, item, listOf(video(item), original(item), french(item), german(item)))
        openApp().use { awaitCompleted(item) }
        assertTrue(File(itemDirectory(item), "audio/fr.1.m4a").delete())

        openApp().use {
            openAudioLanguages("English, German")
            compose.waitUntil(15_000) {
                exists(hasText("File is missing. The video no longer offers this language, so it can only be removed."))
            }
            // Never a new language to add, and the healthy ones are as before.
            compose.onNode(isToggleable() and hasText("French")).assertDoesNotExist()
            compose.onNodeWithContentDescription("Repair French audio").assertDoesNotExist()
            row("English").assertIsOn().assertIsNotEnabled()
            row("German").assertIsOn().assertIsEnabled()
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "video.mp4")
            assertEquals(listOf("audio", "audio:de:de.1", "audio:fr:fr.1", "video"), assetIds(item))

            compose.onNodeWithContentDescription("Back to video details").performClick()
            playOriginalThen("German", GermanSampleRate)
        }

        openApp().use {
            openAudioLanguages("English, German")
            compose.onNodeWithContentDescription("Remove French audio").performClick()
            compose.onNodeWithText("Remove French from this video? Its file is already missing.").assertIsDisplayed()
            compose.onNodeWithText("Cancel removal").performClick()
            assertEquals(listOf("audio", "audio:de:de.1", "audio:fr:fr.1", "video"), assetIds(item))

            compose.onNodeWithContentDescription("Remove French audio").performClick()
            compose.onNodeWithText("Confirm removal").performClick()
            awaitSummary("English, German")
            compose.waitUntil(15_000) { assetIds(item) == listOf("audio", "audio:de:de.1", "video") }
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "video.mp4")
            assertEquals(emptyList<String>(), downloads().map { it.first }.filter { it.startsWith("audio:") })
        }
    }

    /** A replacement the core cannot fetch: the language that was to go stays, and still plays. */
    @Test
    fun aFailedReplacementKeepsTheOldLanguageAndTheFailureOutlivesTheActivity() {
        val item = "audio-languages-replace"
        seedDownload(item, item, listOf(video(item), original(item), french(item)))

        openApp().use { app ->
            awaitCompleted(item)
            openAudioLanguages("English, French")
            awaitRow("German")
            row("French").performClick()
            row("German").performClick()
            compose.onNodeWithText("Use these languages").performClick()
            compose.waitUntil(15_000) { exists(hasText("Could not add German", substring = true)) }
            assertTrue(exists(hasText("French was kept.", substring = true)))
            row("French").assertIsOn()
            assertFrenchKept(item)

            app.recreate()
            compose.waitUntil(15_000) { exists(hasText("Could not add German", substring = true)) }
            assertFrenchKept(item)
        }

        // A new process reads the outcome again from storage.
        AudioLanguageChanges.forgetProcessForTests(context)
        openApp().use {
            openAudioLanguages("English, French")
            compose.waitUntil(15_000) { exists(hasText("Could not add German", substring = true)) }
            compose.onNodeWithText("Dismiss").performClick()
            compose.waitUntil(5_000) { !exists(hasText("Could not add German", substring = true)) }

            compose.onNodeWithContentDescription("Back to video details").performClick()
            playOriginalThen("French", FrenchSampleRate)
            awaitRemembered(item, "fr.1")
        }
    }

    @Test
    fun noKindOfFailedAdditionCostsTheViewerAStoredLanguage() {
        val item = "audio-languages-failures"
        offering = { url ->
            offeringTracks(
                url,
                listOf(
                    CoreSourceAudioTrack("en.1", "en", "English", true, null),
                    CoreSourceAudioTrack("de.1", "de", "German", false, OfferedGermanBytes),
                    CoreSourceAudioTrack("es.1", "es", "Spanish", false, null),
                ),
            )
        }
        seedDownload(item, item, listOf(video(item), original(item), french(item)))
        val refused = { kind: String, message: String ->
            CoreGatewayResult<String>(null, CoreGatewayError(kind, message, true))
        }
        val cases = listOf(
            Triple<String, (String) -> CoreGatewayResult<String>, String>(
                "space",
                { refused("Storage", "not enough storage space") },
                "Could not add German: not enough storage space. Free some space, then try again.",
            ),
            Triple(
                "batch",
                { track -> if (track == "es.1") CoreGatewayResult("audio:es:es.1@$item", null) else refused("Network", "connection reset") },
                "Could not add German: connection reset",
            ),
            Triple(
                "schedule",
                { refused("scheduler_rejected", "Android runtime scheduling was rejected") },
                "German audio was queued but Android could not start it.",
            ),
        )

        openApp().use {
            awaitCompleted(item)
            openAudioLanguages("English, French")
            cases.forEach { (name, result, expected) ->
                adding = result
                awaitRow("German")
                scrollTo("French")
                if (name == "space") row("French").performClick()
                scrollTo("German")
                row("German").performClick()
                if (name == "batch") {
                    scrollTo("Spanish")
                    row("Spanish").performClick()
                }
                compose.onNodeWithText("Use these languages").performClick()
                compose.waitUntil(15_000) { exists(hasText(expected, substring = true)) }
                assertFrenchKept(item)
            }
            compose.onNodeWithContentDescription("Back to video details").performClick()
            playOriginalThen("French", FrenchSampleRate)
        }
    }

    /**
     * German and Spanish replace French. The removal needs both, at the time it is offered and
     * at the time it is confirmed, whatever was dismissed or restarted in between.
     */
    @Test
    fun removingAReplacedLanguageNeedsEveryReplacementOnThisPhone() {
        val item = "audio-languages-required"
        offering = { url ->
            offeringTracks(
                url,
                listOf(
                    CoreSourceAudioTrack("en.1", "en", "English", true, null),
                    CoreSourceAudioTrack("de.1", "de", "German", false, OfferedGermanBytes),
                    CoreSourceAudioTrack("es.1", "es", "Spanish", false, null),
                ),
            )
        }
        adding = { track -> CoreGatewayResult("audio:${track.substringBefore('.')}:$track@$item", null) }
        seedDownload(item, item, listOf(video(item), original(item), french(item)))

        openApp().use {
            awaitCompleted(item)
            openAudioLanguages("English, French")
            awaitRow("German")
            scrollTo("French")
            row("French").performClick()
            scrollTo("German")
            row("German").performClick()
            scrollTo("Spanish")
            row("Spanish").performClick()
            compose.onNodeWithText("Use these languages").performClick()
            compose.waitUntil(15_000) { exists(hasText("French is kept until", substring = true)) }
        }
        rememberChoice(item, "fr.1")

        // German arrives; Spanish is still to come when the results are dismissed.
        val germanJob = "audio:de:de.1@$item"
        val germanFile = File(itemDirectory(item), "audio/de.1.webm")
        seedDownload(germanJob, item, listOf(german(item)))
        openApp().use {
            awaitCompleted(germanJob)
            openAudioLanguages("English, German, French")
            compose.waitUntil(15_000) { exists(hasText("German audio is saved.", substring = true)) }
            compose.onNodeWithText("Remove French").assertDoesNotExist()
            compose.onNodeWithText("Dismiss").performClick()
            compose.waitUntil(5_000) { !exists(hasText("German audio is saved.", substring = true)) }
        }

        // German is lost, then Spanish arrives, and a new process reads what is left.
        assertTrue(germanFile.delete())
        val spanishJob = "audio:es:es.1@$item"
        val spanishFile = File(itemDirectory(item), "audio/es.1.webm")
        seedDownload(
            spanishJob,
            item,
            listOf(
                planAsset(
                    item, "audio:es:es.1", "Audio", GermanFixture, "audio/es.1.webm", "audio/webm",
                    Triple("es", "es.1", "Spanish"),
                ),
            ),
        )
        AudioLanguageChanges.forgetProcessForTests(context)
        openApp().use { app ->
            awaitCompleted(spanishJob)
            compose.waitUntil(20_000) { exists(hasText(Title)) }
            compose.libraryAction("Details")
            compose.waitUntil(15_000) { exists(hasText("Audio languages")) }
            compose.onNodeWithText("Audio languages").performClick()
            compose.waitUntil(15_000) {
                exists(hasText("German needs attention: its file is missing.", substring = true))
            }
            compose.onNodeWithText("Remove French").assertDoesNotExist()

            // Back again, German unblocks the removal without fetching Spanish again.
            germanFile.writeBytes(asset(GermanFixture))
            awaitText("Remove French")
            compose.onNodeWithText("Remove French").performClick()
            compose.onNodeWithText("Confirm removal").assertIsEnabled()

            // Spanish is lost while the question is open.
            assertTrue(spanishFile.delete())
            val warning = hasText("French can't be removed now.", substring = true) and
                hasText("Spanish needs attention: its file is missing.", substring = true)
            compose.waitUntil(15_000) { exists(warning) }
            compose.onNodeWithText("Confirm removal").assertIsNotEnabled()
            app.recreate()
            compose.waitUntil(15_000) { exists(warning) }
            compose.onNodeWithText("Confirm removal").assertIsNotEnabled()
            app.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(5_000) { !exists(hasText("Confirm removal")) }

            // The core refuses on its own account too, and deletes nothing.
            GeneratedUniffiLibraryMutationGateway.open(database.absolutePath).use { mutations ->
                val refused = mutations.removeReplacedAudioLanguage(
                    context.filesDir.absolutePath, item, "fr.1", listOf("de.1", "es.1"), true,
                )
                assertNull(refused.error)
                assertEquals(CoreReplacedAudioRemoval(false, listOf("es.1")), refused.value)
            }
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "audio/fr.1.m4a", "video.mp4")
            assertArrayEquals(asset(FrenchFixture), File(itemDirectory(item), "audio/fr.1.m4a").readBytes())
            val all = listOf("audio", "audio:de:de.1", "audio:es:es.1", "audio:fr:fr.1", "video")
            assertEquals(all, assetIds(item))
            assertEquals("fr.1", playback(item).selectedAudioTrackId)

            spanishFile.writeBytes(asset(GermanFixture))
            awaitText("Remove French")
            compose.onNodeWithText("Remove French").performClick()
            assertEquals(all, assetIds(item))
            compose.onNodeWithText("Confirm removal").performClick()
            compose.waitUntil(15_000) { assetIds(item) == all - "audio:fr:fr.1" }
            assertFiles(item, "audio.m4a", "audio/de.1.webm", "audio/es.1.webm", "video.mp4")
            assertNull(playback(item).selectedAudioTrackId)
        }
    }

    @Test
    fun cancelingARemovalOfLongNamedLanguagesKeepsEveryFileAndConfirmingRemovesThoseListed() {
        val item = "audio-languages-long-names"
        val french = "Français (France), version doublée avec audiodescription pour les personnes aveugles"
        val german = "Deutsch (Deutschland), synchronisierte Fassung mit Audiodeskription und Erläuterungen"
        fun named(asset: org.json.JSONObject, language: String, track: String, name: String) = asset.put(
            "audio_label",
            org.json.JSONObject().put("language", language).put("track_id", track).put("display_name", name),
        )
        seedDownload(
            item,
            item,
            listOf(
                video(item), original(item),
                named(french(item), "fr", "fr.1", french), named(german(item), "de", "de.1", german),
            ),
        )
        val files = arrayOf("audio.m4a", "audio/de.1.webm", "audio/fr.1.m4a", "video.mp4")
        val assets = listOf("audio", "audio:de:de.1", "audio:fr:fr.1", "video")

        openApp().use {
            awaitCompleted(item)
            openAudioLanguages("English, $german, $french")
            val before = files.map { File(itemDirectory(item), it).readBytes() }
            listOf(french, german).forEach {
                scrollTo(it)
                row(it).performClick()
            }
            compose.onNodeWithText("Use these languages").performClick()
            compose.onNodeWithTag(removalReviewRowTag("To be removed", "fr.1")).assert(hasText(french))
            compose.onNodeWithTag(removalReviewRowTag("To be removed", "de.1")).assert(hasText(german))

            compose.onNodeWithText("Cancel removal").performClick()
            compose.waitForIdle()
            assertFiles(item, *files)
            files.zip(before).forEach { (file, bytes) ->
                assertArrayEquals(file, bytes, File(itemDirectory(item), file).readBytes())
            }
            assertEquals(assets, assetIds(item))

            compose.onNodeWithText("Use these languages").performClick()
            compose.onNodeWithText("Confirm removal").performClick()
            compose.waitUntil(15_000) { assetIds(item) == listOf("audio", "video") }
            assertFiles(item, "audio.m4a", "video.mp4")
            assertArrayEquals(before[0], File(itemDirectory(item), "audio.m4a").readBytes())
        }
    }

    /** The language the Player last chose, as the core stores it. No native call may be running. */
    private fun rememberChoice(item: String, trackId: String) {
        SQLiteDatabase.openDatabase(database.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL(
                "UPDATE library_items SET selected_audio_track_id = ? WHERE item_id = ?",
                arrayOf<Any>(trackId, item),
            )
        }
        assertEquals(trackId, playback(item).selectedAudioTrackId)
    }

    private fun assertFrenchKept(item: String) {
        assertFiles(item, "audio.m4a", "audio/fr.1.m4a", "video.mp4")
        assertArrayEquals(asset(FrenchFixture), File(itemDirectory(item), "audio/fr.1.m4a").readBytes())
        assertEquals(listOf("audio", "audio:fr:fr.1", "video"), assetIds(item))
        assertEquals(listOf("fr.1"), playback(item).extraAudioTracks.map { it.trackId })
    }

    private fun scrollTo(language: String) {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(isToggleable() and hasText(language))
    }

    private fun playOriginalThen(language: String, sampleRate: Int) {
        compose.onNode(hasClickAction() and (hasText("Play") or hasText("Continue at", substring = true))).performClick()
        compose.waitUntil(10_000) { exists(hasContentDescription("Audio: English")) }
        awaitSampleRate(OriginalSampleRate)
        compose.tapAudioControl("English")
        compose.onNodeWithContentDescription("Audio: $language").assertIsDisplayed()
        awaitSampleRate(sampleRate)
    }

    private inner class FaultyControls(
        private val real: AppDownloadControlGateway,
    ) : AppDownloadControlGateway by real {
        override fun addAudioLanguage(itemId: String, trackId: String): CoreGatewayResult<String> =
            adding?.invoke(trackId) ?: real.addAudioLanguage(itemId, trackId)
    }

    /**
     * Extra tracks whose ids are the words the page and the Player once used for their own rows,
     * with the real original and the note both on screen.
     */
    @Test
    fun tracksWithTheReservedLookingIdsAreListedPlayedRememberedAndRemoved() {
        val item = "audio-languages-ids"
        offering = { CoreGatewayResult(null, CoreGatewayError("NETWORK", "offline", true)) }
        seedDownload(
            item,
            item,
            listOf(
                video(item),
                original(item),
                extra(item, "fr", "original", "French", FrenchFixture, "m4a", "audio/mp4"),
                extra(item, "de", "library-audio-note", "German", GermanFixture, "webm", "audio/webm"),
            ),
        )
        val both = arrayOf("audio.m4a", "audio/library-audio-note.webm", "audio/original.m4a", "video.mp4")

        openApp().use {
            awaitCompleted(item)
            assertFiles(item, *both)
            openAudioLanguages("English, German, French")
            compose.waitUntil(15_000) { exists(hasText("More languages could not be listed", substring = true)) }
            listOf("English", "German", "French").forEach { language ->
                compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(language))
                row(language).assertIsDisplayed().assertIsOn()
            }
            compose.onNode(hasScrollToNodeAction())
                .performScrollToNode(hasText("More languages could not be listed", substring = true))
            row("English").assertIsNotEnabled()

            compose.onNodeWithContentDescription("Back to video details").performClick()
            compose.onNodeWithText("Play").performClick()
            awaitSampleRate(OriginalSampleRate)
            compose.tapAudioControl("English")
            awaitSampleRate(GermanSampleRate)
            compose.tapAudioControl("German")
            awaitSampleRate(FrenchSampleRate)
            compose.tapAudioControl("French")
            awaitSampleRate(OriginalSampleRate)
            compose.tapAudioControl("English")
            compose.tapAudioControl("German")
            awaitSampleRate(FrenchSampleRate)
            awaitRemembered(item, "original")
        }

        openApp().use {
            openAudioLanguages("English, German, French")
            compose.onNodeWithContentDescription("Back to video details").performClick()
            // Playing left a resume position, so the button may now read "Continue at …".
            compose.onNode(hasClickAction() and (hasText("Play") or hasText("Continue at", substring = true))).performClick()
            compose.waitUntil(10_000) { exists(hasContentDescription("Audio: French")) }
            awaitSampleRate(FrenchSampleRate)
        }

        openApp().use {
            openAudioLanguages("English, German, French")
            row("French").performClick()
            compose.onNodeWithText("French is deleted from this phone.", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Use these languages").performClick()
            compose.onNodeWithText("Confirm removal").performClick()
            awaitSummary("English, German")
            assertFiles(item, "audio.m4a", "audio/library-audio-note.webm", "video.mp4")
            assertEquals(listOf("library-audio-note"), playback(item).extraAudioTracks.map { it.trackId })
            assertNull(playback(item).selectedAudioTrackId)

            compose.onNodeWithText("Audio languages").performClick()
            awaitRow("German")
            row("German").performClick()
            compose.onNodeWithText("Use these languages").performClick()
            compose.onNodeWithText("Confirm removal").performClick()
            awaitText("English")
            assertFiles(item, "audio.m4a", "video.mp4")
            assertEquals(listOf("audio", "video"), assetIds(item))
        }
    }

    /** Two dubs the source names alike: the label says which is which, also once one is gone. */
    @Test
    fun tracksWithOneNameAreToldApartAndTheOneChosenForRemovalIsRemoved() {
        val item = "audio-languages-twins"
        val offered = listOf("es.3", "es.5").map { CoreSourceAudioTrack(it, "es", "Spanish", false, null) }
        offering = { offeringSpanish(it, offered) }
        seedDownload(
            item,
            item,
            listOf(
                video(item),
                original(item),
                extra(item, "es", "es.3", "Spanish", FrenchFixture, "m4a", "audio/mp4"),
                extra(item, "es", "es.5", "Spanish", GermanFixture, "webm", "audio/webm"),
            ),
        )
        val first = "Spanish (track es.3)"
        val second = "Spanish (track es.5)"

        openApp().use {
            awaitCompleted(item)
            openAudioLanguages("English, $first, $second")
            row(first).assertIsOn().assert(hasText(size(FrenchFixture)))
            row(second).assertIsOn().assert(hasText(size(GermanFixture)))
        }

        // The source now lists them the other way round.
        offering = { offeringSpanish(it, offered.reversed()) }
        openApp().use {
            openAudioLanguages("English, $first, $second")
            row(first).performClick()
            row(first).assertIsOff()
            row(second).assertIsOn()
            compose.onNodeWithText("$first is deleted from this phone.", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Use these languages").performClick()
            compose.onNodeWithText("Confirm removal").performClick()

            // The survivor keeps its label, though nothing else is called Spanish now.
            awaitSummary("English, $second")
            assertFiles(item, "audio.m4a", "audio/es.5.webm", "video.mp4")
            assertEquals(listOf("es.5"), playback(item).extraAudioTracks.map { it.trackId })

            compose.onNodeWithText("Play").performClick()
            awaitSampleRate(OriginalSampleRate)
            compose.tapAudioControl("English")
            compose.onNodeWithContentDescription("Audio: $second").assertIsDisplayed()
            awaitSampleRate(GermanSampleRate)
        }
    }

    /**
     * Two videos list a track "de.1" under different names. Every screen names it by its own
     * video, also in a new activity with the changes read again from disk, and removing one video
     * leaves the other's name and file.
     */
    @Test
    fun oneTrackIdInTwoVideosKeepsItsOwnNameOnEveryScreenAndRemovingOneLeavesTheOther() {
        val germany = "names-germany"
        val austria = "names-austria"
        val names = mapOf(germany to "German (Germany)", austria to "German (Austria)")
        val titles = mapOf(germany to "Harbor video", austria to "Mountain video")
        offering = { url ->
            offeringTracks(
                url,
                listOf(
                    CoreSourceAudioTrack("en.1", "en", "English", true, null),
                    CoreSourceAudioTrack("de.1", "de", "German (Switzerland)", false, OfferedGermanBytes),
                ),
            ).let { result ->
                result.copy(
                    value = result.value?.copy(
                        qualityOptions = listOf(CoreSourceQualityChoice("720p", 1_000_000, "q720", separateAudio = true)),
                    ),
                )
            }
        }
        listOf(germany, austria).forEach { item ->
            seedDownload(item, item, listOf(video(item), original(item)), title = titles.getValue(item))
        }
        openApp().use {
            awaitCompleted(germany)
            awaitCompleted(austria)
        }
        // Queued in the reverse of the order the videos were made.
        listOf(austria, germany).forEach { item ->
            val dub = planAsset(
                item, "audio:de:de.1", "Audio", GermanFixture, "audio/de.1.webm", "audio/webm",
                Triple("de", "de.1", names.getValue(item)),
            )
            seedDownload("audio:de:de.1@$item", item, listOf(dub), title = titles.getValue(item))
        }
        val held = CountDownLatch(1)
        server.holdGerman = held
        try {
            openApp().use {
                compose.waitUntil(20_000) { exists(hasText("Downloads")) }
                compose.onNodeWithText("Downloads").performClick()
                // While downloading the name comes from each video's queued plan.
                names.values.forEach { name -> awaitNamed("$name audio") }
                held.countDown()
                names.keys.forEach { awaitCompleted("audio:de:de.1@$it") }
                names.values.forEach { name -> awaitNamed("$name audio") }
            }
        } finally {
            held.countDown()
        }

        // Nothing kept in this process: only what is on disk.
        AudioLanguageChanges.forgetProcessForTests(context)
        listOf(germany, austria).forEach { item ->
            val name = names.getValue(item)
            val other = names.values.single { it != name }
            openApp().use {
                openVideo(titles.getValue(item))
                awaitSummary("English, $name")
                compose.onNodeWithText("Audio languages").performClick()
                awaitRow(name)
                row(name).assertIsOn().assert(hasText(size(GermanFixture)))
                assertTrue(!exists(hasText(other, substring = true)))

                row(name).performClick()
                compose.onNodeWithText("$name is deleted from this phone.", substring = true).assertIsDisplayed()
                compose.onNodeWithText("Use these languages").performClick()
                compose.onNodeWithText("Remove $name from this phone?", substring = true).assertIsDisplayed()
                compose.onNodeWithText("Cancel removal").performClick()

                compose.onNodeWithContentDescription("Back to video details").performClick()
                compose.onNodeWithText("Play").performClick()
                awaitSampleRate(OriginalSampleRate)
                compose.tapAudioControl("English")
                compose.onNodeWithContentDescription("Audio: $name").assertIsDisplayed()
                awaitSampleRate(GermanSampleRate)
            }
        }
        assertOnDisk("German (Austria)")

        // Add lists what the source says of the new video, not what another one stored.
        ActivityScenario.launch<MainActivity>(
            Intent(context, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "https://youtu.be/dQw4w9WgXcQ"),
        ).use {
            compose.waitUntil(20_000) { exists(hasText("Analyze")) }
            compose.onNodeWithText("Analyze").performClick()
            compose.waitUntil(15_000) { exists(hasText("Audio languages")) }
            compose.onNodeWithText("Audio languages").performClick()
            awaitRow("German (Switzerland)")
        }

        openApp().use {
            openVideo(titles.getValue(germany))
            compose.onNodeWithText("Remove").performClick()
            compose.onNodeWithText("Confirm remove").performClick()
            compose.waitUntil(15_000) { itemDirectory(germany).walkTopDown().none(File::isFile) }
        }

        val kept = File(itemDirectory(austria), "audio/de.1.webm")
        assertArrayEquals(asset(GermanFixture), kept.readBytes())
        assertFiles(austria, "audio.m4a", "audio/de.1.webm", "video.mp4")
        assertEquals(listOf("German (Austria)"), playback(austria).extraAudioTracks.map { it.displayName })
        openApp().use {
            openVideo(titles.getValue(austria))
            awaitSummary("English, German (Austria)")
        }
    }

    private fun openVideo(title: String) {
        val item = hasText(title, substring = true) and
            SemanticsMatcher("Library item") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Details" }
        compose.waitUntil(20_000) { exists(item) }
        compose.onNode(item).performClick()
    }

    private fun awaitNamed(words: String) = compose.waitUntil(20_000) {
        exists(hasText(words, substring = true)) || exists(hasContentDescription(words, substring = true))
    }

    /** The names survive the process: a fresh read of the preferences file has them. */
    private fun assertOnDisk(name: String) {
        val preferences = File(context.applicationInfo.dataDir, "shared_prefs")
        val copy = "names-read-again-${SystemClock.elapsedRealtime()}"
        File(preferences, "audio-track-names-by-video.xml").copyTo(File(preferences, "$copy.xml"))
        val read = context.getSharedPreferences(copy, Context.MODE_PRIVATE).all.values
        context.deleteSharedPreferences(copy)
        assertTrue("$name in $read", name in read)
    }

    private fun extra(
        item: String,
        language: String,
        trackId: String,
        name: String,
        fixture: String,
        extension: String,
        mime: String,
    ) = planAsset(
        item, "audio:$language:$trackId", "Audio", fixture, "audio/$trackId.$extension", mime,
        Triple(language, trackId, name),
    )

    private fun awaitRemembered(item: String, trackId: String) =
        compose.waitUntil(10_000) { playback(item).selectedAudioTrackId == trackId }

    private fun offeringSpanish(sourceUrl: String, spanish: List<CoreSourceAudioTrack>) =
        offeringTracks(sourceUrl, listOf(CoreSourceAudioTrack("en.1", "en", "English", true, null)) + spanish)

    private fun offeringTracks(sourceUrl: String, tracks: List<CoreSourceAudioTrack>) = CoreGatewayResult(
        CoreSourceAnalysis(
            sourceUrl = sourceUrl,
            title = Title,
            durationMs = 20_000,
            thumbnailUrl = null,
            qualityLabel = "720p",
            estimatedBytes = null,
            audioTracks = tracks,
        ),
        null,
    )

    /** What a source with dubbed audio would list; French is deliberately not offered again. */
    private inner class OfferingSource : AppSourceAnalysisGateway {
        override fun analyze(sourceUrl: String): CoreGatewayResult<CoreSourceAnalysis> {
            analyzed += sourceUrl
            return offering(sourceUrl)
        }

        override fun close() = Unit
    }

    private companion object {
        const val OriginalFixture = "lang_original_44k_20s.m4a"
        const val FrenchSampleRate = 32_000

        /** Unlike any fixture's size, so the offered row cannot be mistaken for a stored one. */
        const val OfferedGermanBytes = 7_700_000L
    }
}
