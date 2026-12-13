package com.ekkus.offlineytplayer.coregateway

import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLibraryDetailsGatewayMappingTest {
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

    class AssetRecord(
        val assetId: String,
        val kind: String,
        val relativePath: String,
        val bytes: Long,
        val mimeType: String?,
        val hasSha256: Boolean,
    )

    class DetailsRecord(
        val itemId: String = "item-1",
        val provider: String = "youtube",
        val mediaId: String = "abc123",
        val canonicalUrl: String? = "https://example.test/watch?v=abc123",
        val displayTitle: String = "Title",
        val durationMs: Long? = 90_000L,
        val qualityLabel: String = "720p",
        val completed: Boolean = true,
        val playbackPositionMs: Long = 12_000L,
        val totalBytes: Long = 4_096L,
        val assets: List<AssetRecord> = emptyList(),
    )

    class SnakeCaseAsset(
        @JvmField val asset_id: String,
        @JvmField val kind: String,
        @JvmField val relative_path: String,
        @JvmField val bytes: Long,
        @JvmField val mime_type: String?,
        @JvmField val has_sha256: Boolean,
    )

    class SnakeCaseDetails(
        @JvmField val item_id: String,
        @JvmField val provider: String,
        @JvmField val media_id: String,
        @JvmField val canonical_url: String?,
        @JvmField val display_title: String,
        @JvmField val duration_ms: Long?,
        @JvmField val quality_label: String,
        @JvmField val completed: Boolean,
        @JvmField val playback_position_ms: Long,
        @JvmField val total_bytes: Long,
        @JvmField val assets: List<SnakeCaseAsset>,
    )

    class ResultRecord(val details: Any?, val errorMessage: String?)

    class FakeService(private val response: Any?) {
        val requested = mutableListOf<String>()
        fun libraryDetails(itemId: String): Any? {
            requested += itemId
            return response
        }
    }

    class ServiceWithoutMethod

    private fun gateway(service: Any): GeneratedUniffiLibraryDetailsGateway {
        val ctor = GeneratedUniffiLibraryDetailsGateway::class.java.declaredConstructors.first { !it.isSynthetic }
        ctor.isAccessible = true
        return ctor.newInstance(service) as GeneratedUniffiLibraryDetailsGateway
    }

    @Test
    fun mapsEveryDetailAndAssetField() {
        val service = FakeService(
            ResultRecord(
                DetailsRecord(
                    assets = listOf(
                        AssetRecord("a1", "video", "media/a1.mp4", 2_048L, "video/mp4", true),
                        AssetRecord("a2", "subtitle", "media/a2.vtt", 7L, null, false),
                    ),
                ),
                null,
            ),
        )

        val result = gateway(service).getDetails("item-1")

        assertEquals(listOf("item-1"), service.requested)
        assertNull(result.error)
        assertTrue(result.isSuccess)
        val details = result.value!!
        assertEquals("item-1", details.itemId)
        assertEquals("youtube", details.provider)
        assertEquals("abc123", details.mediaId)
        assertEquals("https://example.test/watch?v=abc123", details.canonicalUrl)
        assertEquals("Title", details.displayTitle)
        assertEquals(90_000L, details.durationMs)
        assertEquals("720p", details.qualityLabel)
        assertTrue(details.completed)
        assertEquals(12_000L, details.playbackPositionMs)
        assertEquals(4_096L, details.totalBytes)
        assertEquals(
            listOf(
                CoreLibraryDetailAsset("a1", "video", "media/a1.mp4", 2_048L, "video/mp4", true),
                CoreLibraryDetailAsset("a2", "subtitle", "media/a2.vtt", 7L, null, false),
            ),
            details.assets,
        )
    }

    @Test
    fun nullableFieldsMapToNull() {
        val record = DetailsRecord(canonicalUrl = null, durationMs = null, completed = false)

        val details = gateway(FakeService(ResultRecord(record, null))).getDetails("item-1").value!!

        assertNull(details.canonicalUrl)
        assertNull(details.durationMs)
        assertFalse(details.completed)
        assertTrue(details.assets.isEmpty())
    }

    @Test
    fun readsSnakeCaseGeneratedFields() {
        val record = SnakeCaseDetails(
            "i", "p", "m", null, "t", 5L, "q", false, 1L, 2L,
            listOf(SnakeCaseAsset("a", "k", "r", 3L, "m/t", true)),
        )

        val details = gateway(FakeService(ResultRecord(record, null))).getDetails("i").value!!

        assertEquals("i", details.itemId)
        assertEquals("m", details.mediaId)
        assertEquals(5L, details.durationMs)
        assertEquals(1L, details.playbackPositionMs)
        assertEquals(2L, details.totalBytes)
        assertEquals(CoreLibraryDetailAsset("a", "k", "r", 3L, "m/t", true), details.assets.single())
    }

    @Test
    fun missingItemYieldsNullValueWithoutError() {
        val result = gateway(FakeService(ResultRecord(null, null))).getDetails("gone")

        assertNull(result.value)
        assertNull(result.error)
        assertTrue(result.isSuccess)
    }

    @Test
    fun errorMessageBecomesNonRetryableLibraryDetailsError() {
        val result = gateway(FakeService(ResultRecord(null, "db locked"))).getDetails("item-1")

        assertNull(result.value)
        assertEquals(CoreGatewayError("library_details", "db locked", false), result.error)
        assertFalse(result.isSuccess)
    }

    @Test(expected = IllegalStateException::class)
    fun missingRequiredPropertyFailsClosed() {
        gateway(FakeService(ResultRecord(Any(), null))).getDetails("item-1")
    }

    @Test(expected = IllegalStateException::class)
    fun serviceWithoutLibraryDetailsMethodFailsClosed() {
        gateway(ServiceWithoutMethod()).getDetails("item-1")
    }

    @Test(expected = IllegalStateException::class)
    fun nullServiceResultFailsClosed() {
        gateway(FakeService(null)).getDetails("item-1")
    }

    @Test
    fun closeIsIdempotent() {
        val gateway = gateway(FakeService(null))
        gateway.close()
        gateway.close()
    }
}
