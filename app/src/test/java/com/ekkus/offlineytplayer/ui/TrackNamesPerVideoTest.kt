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
import com.ekkus.offlineytplayer.playback.LocalPlaybackAsset
import com.ekkus.offlineytplayer.playback.StoredAudioLanguages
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

    private fun downloadRows(vararg queued: Pair<String, String>): List<DownloadRowModel> {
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
            .toDownloadsScreenState(snapshots.associate { it.jobId to "Video" })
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
}
