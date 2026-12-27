package com.ekkus.offlineytplayer.ui

import com.ekkus.offlineytplayer.coregateway.CoreAudioFileState
import com.ekkus.offlineytplayer.coregateway.CoreAudioInventoryTrack
import com.ekkus.offlineytplayer.coregateway.CoreAudioLanguageDownload
import com.ekkus.offlineytplayer.coregateway.CoreDownloadSnapshot
import com.ekkus.offlineytplayer.coregateway.CoreDownloadState
import com.ekkus.offlineytplayer.coregateway.CoreGatewayResult
import com.ekkus.offlineytplayer.coregateway.CoreSourceAudioTrack
import com.ekkus.offlineytplayer.playback.AudioLanguagePolicy
import com.ekkus.offlineytplayer.playback.AudioNameMemory
import com.ekkus.offlineytplayer.playback.AudioTrackNames
import com.ekkus.offlineytplayer.playback.LocalExtraAudioTrack
import com.ekkus.offlineytplayer.playback.NamedSubtitle
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
import com.ekkus.offlineytplayer.playback.SubtitleNames
import com.ekkus.offlineytplayer.toDownloadsScreenState
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * Two videos can list one provider track id, "de.1", for one language. What a track is called
 * in one of them never depends on the other (ADR 0008).
 */
class TrackNamesPerVideoTest {
    private val first = "https://video.invalid/first"
    private val second = "https://video.invalid/second"

    /** What the app keeps on disk; a new [Memory] over it is a cold restart. */
    private val disk = mutableMapOf<String, String>()

    private class Memory(private val disk: MutableMap<String, String>) : AudioNameMemory {
        override fun get(key: String): String? = disk[key]

        override fun put(key: String, value: String) {
            disk[key] = value
        }
    }

    private lateinit var locale: Locale

    @Before
    fun setUp() {
        locale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        restart()
    }

    @After
    fun tearDown() {
        Locale.setDefault(locale)
        restart()
    }

    private fun restart() {
        AudioTrackNames.memory = Memory(disk)
    }

    private fun addScreenNames(item: String, vararg tracks: Pair<String, String>): List<String> {
        val choice = DownloadSetupState(
            sourceUrl = item,
            title = "Video",
            durationLabel = "",
            qualityLabel = "1080p",
            estimatedSizeLabel = "",
            readyForDownload = true,
            audioTracks = listOf(SetupAudioTrack("ko.4", "ko", "Korean", isOriginal = true, estimatedBytes = 1)) +
                tracks.map { (id, name) -> SetupAudioTrack(id, "de", name, isOriginal = false, estimatedBytes = 1) },
        ).audioLanguageChoice()
        return choice.tracks.drop(1).map(choice::name)
    }

    private fun stored(id: String, name: String?) =
        CoreAudioInventoryTrack(id, "de", name, CoreAudioFileState.Present, sizeBytes = 1)

    private fun row(item: String, vararg tracks: CoreAudioInventoryTrack) = LibraryRowModel(
        id = item,
        title = "Video",
        detail = "",
        videoPath = "/library/video.mp4",
        audioPath = "/library/audio.m4a",
        storedAudio = StoredAudioLanguages(
            originalLanguage = "ko",
            originalDisplayName = "Korean",
            extraTracks = tracks.map { LocalExtraAudioTrack(it.trackId, "/library/${it.trackId}.m4a", "de", it.displayName) },
        ),
        audioInventory = tracks.toList(),
    )

    private fun pageNames(row: LibraryRowModel, offered: List<CoreSourceAudioTrack> = emptyList()): List<String> =
        libraryAudioRows(row, null, offered).drop(1).map { it.name }

    private fun playerNames(row: LibraryRowModel): List<String> =
        AudioLanguagePolicy.entries(checkNotNull(LibraryPlaybackRoute.assetFor(row))).drop(1).map { it.label }

    private fun detailsNames(row: LibraryRowModel): List<String> = libraryLanguageNames(row).drop(1)

    private fun downloadRows(
        vararg queued: Pair<String, String>,
        inventory: Map<String, List<CoreAudioInventoryTrack>>? = null,
    ): List<DownloadRowModel> {
        val snapshots = queued.map { (item, id) ->
            CoreDownloadSnapshot(
                jobId = "audio:de:$id@$item",
                state = CoreDownloadState.QUEUED,
                bytesDownloaded = 0,
                totalBytes = 1,
                attempt = 0,
                retryAtEpochMs = null,
                lastError = null,
                audioLanguage = CoreAudioLanguageDownload(item, "de", id),
            )
        }
        val state = CoreGatewayResult(value = snapshots, error = null)
            .toDownloadsScreenState(
                snapshots.associate { it.jobId to "Video" },
                audioInventory = inventory?.let { CoreGatewayResult(value = it, error = null) },
            )
        return (state as DownloadsScreenState.Ready).rows
    }

    private fun downloadNames(vararg queued: Pair<String, String>): List<String?> =
        downloadRows(*queued).map { it.audioLanguage?.languageName }

    // Two videos, one track id, different names.

    @Test
    fun downloadsNamesEachVideosTrackByItsOwnName() {
        addScreenNames(first, "de.1" to "German (Germany)")
        addScreenNames(second, "de.1" to "German (Austria)")

        assertEquals(
            listOf("German (Germany)", "German (Austria)"),
            downloadNames(first to "de.1", second to "de.1"),
        )
    }

    @Test
    fun downloadsSpokenSubjectNamesEachVideosOwnTrackInReverseOrderAfterARestart() {
        pageNames(row(first, stored("de.1", "German (Germany)")))
        pageNames(row(second, stored("de.1", "German (Austria)")))
        restart()

        assertEquals(
            listOf("Video, German (Austria) audio", "Video, German (Germany) audio"),
            downloadRows(second to "de.1", first to "de.1").map(DownloadPresentationPolicy::subject),
        )
    }

    // The first video has two tracks of one name; the second has one of them.

    private fun seeTwinsInTheFirstVideo() {
        addScreenNames(first, "de.1" to "German", "de.2" to "German")
        pageNames(row(first, stored("de.1", "German"), stored("de.2", "German")))
    }

    @Test
    fun addDoesNotMarkAnotherVideosOnlyTrack() {
        seeTwinsInTheFirstVideo()

        assertEquals(listOf("German"), addScreenNames(second, "de.1" to "German"))
    }

    @Test
    fun theLibraryAudioPageAndItsRemovalTextDoNotMarkAnotherVideosTrack() {
        seeTwinsInTheFirstVideo()
        val other = row(second, stored("de.1", "German"))
        val rows = libraryAudioRows(other, null, emptyList())

        assertEquals(listOf("German"), rows.drop(1).map { it.name })
        assertEquals("Remove German from this phone?", libraryAudioRemovalQuestion(rows.drop(1)).substringBefore(" Frees"))
        assertEquals(
            "German is deleted from this phone.",
            libraryAudioRemovalWarning(rows, setOf(rows.first().key)),
        )
    }

    @Test
    fun videoDetailsAndTheLibraryListDoNotMarkAnotherVideosTrack() {
        seeTwinsInTheFirstVideo()
        val other = row(second, stored("de.1", "German"))

        assertEquals("Korean, German", libraryAudioSummary(other))
        assertEquals(listOf("German"), detailsNames(other))
    }

    @Test
    fun thePlayerDoesNotMarkAnotherVideosTrack() {
        seeTwinsInTheFirstVideo()
        restart()

        assertEquals(listOf("German"), playerNames(row(second, stored("de.1", "German"))))
    }

    @Test
    fun downloadsDoesNotMarkAnotherVideosTrack() {
        seeTwinsInTheFirstVideo()

        assertEquals(listOf("German"), downloadNames(second to "de.1"))
    }

    @Test
    fun aLegacyTrackWithoutANameIsNotNamedOrMarkedFromAnotherVideo() {
        addScreenNames(first, "de.1" to "Austrian German")
        seeTwinsInTheFirstVideo()
        restart()
        val legacy = row(second, stored("de.1", null))

        assertEquals(listOf("German"), pageNames(legacy))
        assertEquals(listOf("German"), playerNames(legacy))
        assertEquals(listOf("German"), downloadNames(second to "de.1"))
    }

    // Within one video.

    @Test
    fun twinsOfOneVideoKeepTheirLabelsInAStoredSubsetInAnyOrderAndAfterARestart() {
        assertEquals(
            listOf("German (track de.2)", "German (track de.1)"),
            addScreenNames(first, "de.2" to "German", "de.1" to "German"),
        )
        restart()
        val subset = row(first, stored("de.2", "German"))

        assertEquals(listOf("German (track de.2)"), pageNames(subset))
        assertEquals(listOf("German (track de.2)"), detailsNames(subset))
        assertEquals(listOf("German (track de.2)"), playerNames(subset))
        assertEquals(listOf("German (track de.2)"), downloadNames(first to "de.2"))
    }

    @Test
    fun downloadsTakeEachVideosNameFromItsOwnInventoryWithNothingSeenBefore() {
        val inventory = mapOf(
            first to listOf(stored("de.1", "German (Germany)")),
            second to listOf(queuedTrack("de.1", "German (Austria)")),
        )

        assertEquals(
            listOf("Video, German (Austria) audio", "Video, German (Germany) audio"),
            downloadRows(second to "de.1", first to "de.1", inventory = inventory).map(DownloadPresentationPolicy::subject),
        )
    }

    @Test
    fun aQueuedTwinIsToldApartFromTheOneItsOwnVideoStores() {
        val inventory = mapOf(
            first to listOf(stored("de.1", "German"), queuedTrack("de.2", "German")),
            second to listOf(queuedTrack("de.1", "German")),
        )

        assertEquals(
            listOf("German (track de.2)", "German"),
            downloadRows(first to "de.2", second to "de.1", inventory = inventory).map { it.audioLanguage?.languageName },
        )
    }

    @Test
    fun aLegacyGlobalEntryIsNeverRead() {
        // What earlier builds kept, for no video in particular.
        disk["name\u0000de.1\u0000de"] = "German (Austria)"
        disk["shared\u0000de.1\u0000german"] = "true"
        val legacy = row(second, stored("de.1", null))

        assertEquals(listOf("German"), pageNames(legacy))
        assertEquals(listOf("German"), playerNames(legacy))
        assertEquals(listOf("German"), downloadNames(second to "de.1"))
    }

    @Test
    fun theOriginalsMarkStaysWithItsOwnVideo() {
        val dubbed = row(first, stored("ko.9", "Korean"))
        assertEquals("Korean (original)", libraryLanguageNames(dubbed).first())
        restart()

        assertEquals("Korean (original)", libraryLanguageNames(row(first)).first())
        assertEquals("Korean", libraryLanguageNames(row(second)).first())
    }

    @Test
    fun removalAndBlockedReplacementTextNameTheTrackOfTheVideoInHand() {
        seeTwinsInTheFirstVideo()
        val germany = libraryAudioRows(row(first, stored("de.1", "German (Germany)")), null, emptyList()).drop(1)
        val austria = libraryAudioRows(row(second, stored("de.1", "German (Austria)")), null, emptyList()).drop(1)

        assertEquals("Remove German (Austria) from this phone?", libraryAudioRemovalQuestion(austria).substringBefore(" Frees"))
        assertEquals("Remove German (Germany) from this phone?", libraryAudioRemovalQuestion(germany).substringBefore(" Frees"))
    }

    @Test
    fun selectionAndRemovalGoByTrackIdWhateverTheLabelSays() {
        seeTwinsInTheFirstVideo()
        val twins = libraryAudioRows(row(first, stored("de.2", "German"), stored("de.1", "German")), null, emptyList())

        assertEquals(listOf(null, "de.2", "de.1"), twins.map { it.key.trackId })
        assertEquals(listOf("German (track de.2)", "German (track de.1)"), twins.drop(1).map { it.name })
        assertEquals("German (track de.1) is deleted from this phone.", libraryAudioRemovalWarning(twins, setOf(twins[0].key, twins[1].key)))
    }

    @Test
    fun removingOneVideoLeavesTheOthersNameAndFile() {
        val kept = row(second, stored("de.1", "German (Austria)"))
        pageNames(row(first, stored("de.1", "German (Germany)")))
        pageNames(kept)
        AudioChangeLog(
            object : AudioChangeStorage {
                override fun read(): String? = null

                override fun write(value: String) = Unit
            },
        ).forget(first)
        restart()

        assertEquals(listOf("German (Austria)"), pageNames(kept))
        assertEquals("/library/de.1.m4a", AudioLanguagePolicy.entries(checkNotNull(LibraryPlaybackRoute.assetFor(kept)))[1].path)
        assertEquals(listOf("German (Austria)"), downloadNames(second to "de.1"))
    }

    @Test
    fun aQueuedSubtitleIsNamedByItsOwnVideosTrack() {
        fun track(name: String) = NamedSubtitle("de.1", "de", name, autoGenerated = false)
        SubtitleNames.remember(first, track("German (Germany)"))
        SubtitleNames.remember(second, track("German (Austria)"))
        restart()

        assertEquals("German (Germany)", SubtitleNames.queued(first, "de.1", "de"))
        assertEquals("German (Austria)", SubtitleNames.queued(second, "de.1", "de"))
        assertEquals("German", SubtitleNames.queued("https://video.invalid/third", "de.1", "de"))
        assertEquals("Swiss German", SubtitleNames.queued(first, "de.1", "de", track("Swiss German")))
    }

    private fun queuedTrack(id: String, name: String) = CoreAudioInventoryTrack(
        id, "de", name, CoreAudioFileState.NotSaved, sizeBytes = 1, downloadState = CoreDownloadState.QUEUED,
    )
}
