package com.ekkus.offlineytplayer.coregateway

import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class AppLibraryPlaybackGatewayMappingTest {
    private val realMainThreadCheck = isOnMainThread

    // Plain JVM: no Android looper, so these calls count as off the main thread.
    @Before
    fun runOffMainThread() {
        isOnMainThread = { false }
    }

    @After
    fun restoreMainThreadCheck() {
        isOnMainThread = realMainThreadCheck
    }

    class SubtitleRecord(
        val relativePath: String,
        val language: String,
        val format: String,
        val trackId: String,
        val mimeType: String,
    )

    class AudioTrackRecord(
        val relativePath: String,
        val language: String,
        val trackId: String,
        val displayName: String?,
    )

    class AssetRecord(
        val itemId: String,
        val videoRelativePath: String?,
        val audioRelativePath: String?,
        val playable: Boolean,
        val unavailableReason: String?,
        val subtitleTracks: List<SubtitleRecord> = emptyList(),
        val thumbnailRelativePath: String? = null,
        val totalBytes: Number? = null,
        val extraAudioTracks: List<AudioTrackRecord> = emptyList(),
        val audioLanguage: String? = null,
        val audioDisplayName: String? = null,
        val selectedAudioTrackId: String? = null,
    )

    class ResultRecord(val assets: List<AssetRecord>, val errorMessage: String? = null)

    class FakeService(private val response: Any?) {
        var calls = 0
        fun libraryPlaybackAssets(): Any? {
            calls++
            return response
        }
    }

    private fun gateway(service: Any): GeneratedUniffiLibraryPlaybackGateway {
        val ctor = GeneratedUniffiLibraryPlaybackGateway::class.java.declaredConstructors.first { !it.isSynthetic }
        ctor.isAccessible = true
        return ctor.newInstance(service, CoreCallDispatcher.singleThreaded()) as GeneratedUniffiLibraryPlaybackGateway
    }

    @Test
    fun mapsEveryPlaybackAssetField() {
        val record = AssetRecord(
            itemId = "item-1",
            videoRelativePath = "v/item-1.mp4",
            audioRelativePath = "a/item-1.m4a",
            playable = true,
            unavailableReason = null,
            subtitleTracks = listOf(SubtitleRecord("s/en.vtt", "en", "vtt", "t1", "text/vtt")),
            thumbnailRelativePath = "t/item-1.jpg",
            totalBytes = 1_234L,
            extraAudioTracks = listOf(
                AudioTrackRecord("a/en.4.m4a", "en", "en.4", "English"),
                AudioTrackRecord("a/es.3.m4a", "es", "es.3", null),
            ),
            audioLanguage = "ko",
            audioDisplayName = "Korean",
            selectedAudioTrackId = "en.4",
        )
        val gateway = gateway(FakeService(ResultRecord(listOf(record))))

        val result = gateway.listPlaybackAssets()

        assertNull(result.error)
        assertEquals(
            listOf(
                CoreLibraryPlaybackAsset(
                    itemId = "item-1",
                    videoRelativePath = "v/item-1.mp4",
                    audioRelativePath = "a/item-1.m4a",
                    playable = true,
                    unavailableReason = null,
                    subtitleTracks = listOf(
                        CoreLibraryPlaybackSubtitleTrack("s/en.vtt", "en", "vtt", "t1", "text/vtt"),
                    ),
                    thumbnailRelativePath = "t/item-1.jpg",
                    totalBytes = 1_234L,
                    extraAudioTracks = listOf(
                        CoreLibraryPlaybackAudioTrack("a/en.4.m4a", "en", "en.4", "English"),
                        CoreLibraryPlaybackAudioTrack("a/es.3.m4a", "es", "es.3", null),
                    ),
                    audioLanguage = "ko",
                    audioDisplayName = "Korean",
                    selectedAudioTrackId = "en.4",
                ),
            ),
            result.value,
        )
        gateway.close()
    }

    @Test
    fun unavailableAssetKeepsReasonAndNullPaths() {
        val record = AssetRecord("item-2", null, null, false, "missing file")

        val asset = gateway(FakeService(ResultRecord(listOf(record)))).listPlaybackAssets().value!!.single()

        assertFalse(asset.playable)
        assertNull(asset.videoRelativePath)
        assertNull(asset.audioRelativePath)
        assertEquals("missing file", asset.unavailableReason)
        assertTrue(asset.subtitleTracks.isEmpty())
        assertNull(asset.thumbnailRelativePath)
        assertNull(asset.totalBytes)
        assertTrue(asset.extraAudioTracks.isEmpty())
        assertNull(asset.audioLanguage)
        assertNull(asset.audioDisplayName)
    }

    @Test
    fun negativeTotalBytesAreDropped() {
        val record = AssetRecord("item-3", "v.mp4", null, true, null, totalBytes = -1L)

        val asset = gateway(FakeService(ResultRecord(listOf(record)))).listPlaybackAssets().value!!.single()

        assertNull(asset.totalBytes)
    }

    @Test
    fun zeroTotalBytesAreKept() {
        val record = AssetRecord("item-4", "v.mp4", null, true, null, totalBytes = 0)

        assertEquals(0L, gateway(FakeService(ResultRecord(listOf(record)))).listPlaybackAssets().value!!.single().totalBytes)
    }

    @Test
    fun errorMessageBecomesPersistenceError() {
        val result = gateway(FakeService(ResultRecord(emptyList(), "boom"))).listPlaybackAssets()

        assertEquals(CoreGatewayError("Persistence", "boom", false), result.error)
        assertTrue(result.value!!.isEmpty())
    }

    @Test
    fun asyncListRunsOnDispatcherThread() {
        val service = FakeService(ResultRecord(emptyList()))
        val gateway = gateway(service)

        val result = gateway.listPlaybackAssetsAsync().get(5, TimeUnit.SECONDS)

        assertTrue(result.isSuccess)
        assertEquals(1, service.calls)
        gateway.close()
    }

    @Test(expected = IllegalStateException::class)
    fun serviceWithoutMethodFailsClosed() {
        gateway(Any()).listPlaybackAssets()
    }

    @Test(expected = IllegalStateException::class)
    fun nullServiceResultFailsClosed() {
        gateway(FakeService(null)).listPlaybackAssets()
    }

    @Test
    fun closeShutsDownDispatcher() {
        val gateway = gateway(FakeService(ResultRecord(emptyList())))
        gateway.close()

        var rejected = false
        try {
            gateway.listPlaybackAssetsAsync()
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            rejected = true
        }
        assertTrue(rejected)
    }
}
