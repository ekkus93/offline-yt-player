package com.ekkus.offlineytplayer.coregateway

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.core.FfiProductionSourceService
import com.ekkus.offlineytplayer.core.FfiCancellationToken
import com.ekkus.offlineytplayer.core.FfiErrorKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies the real APK-packaged Rust/UniFFI source boundary on the CI emulator.
 * Gateway.open() performs a deterministic native call using a URL no production
 * source claims; it must never depend on network availability or test-only injection.
 */
@RunWith(AndroidJUnit4::class)
class GeneratedUniffiSourceGatewaySmokeTest {
    @Test
    fun repeatedNativeResolverOpenCloseAndPreCanceledRequestsDoNotLeakState() {
        // Startup must load the native library through the actual Android app
        // gateway before invoking generated UniFFI constructors.
        repeat(12) { iteration ->
            GeneratedUniffiSourceAnalysisGateway.open().use { gateway ->
                assertNotNull(gateway)
            }
            FfiProductionSourceService().use { service ->
                FfiCancellationToken().use { token ->
                    token.cancel()
                    val resolved = service.resolve(
                        "https://www.youtube.com/watch?v=AACwyjlk8ko", token,
                    )
                    assertNull("iteration=$iteration", resolved.media)
                    assertEquals(
                        "iteration=$iteration",
                        FfiErrorKind.CANCELED,
                        resolved.error?.kind,
                    )
                    assertEquals(false, resolved.error?.retryable)
                }
                // The direct-link adapter honours pre-cancellation without network access too.
                FfiCancellationToken().use { token ->
                    token.cancel()
                    val resolved = service.resolve("https://example.invalid/clip.mp4", token)
                    assertNull("iteration=$iteration", resolved.media)
                    assertEquals(FfiErrorKind.CANCELED, resolved.error?.kind)
                }
            }
        }
    }

    @Test
    fun packagedYouTubeResolverInitializesWithoutNetwork() {
        // Start through the same production path as MainActivity first: it explicitly
        // loads the packaged Rust library before constructing generated UniFFI types.
        // This avoids relying on incidental native-library loading from another test.
        GeneratedUniffiSourceAnalysisGateway.open().use { gateway ->
            assertNotNull(gateway)
        }
        // Exercise the generated Kotlin constructors directly as a second check.
        // The old reflection erroneously searched for .new(), disabling Analyze.
        FfiProductionSourceService().use { service ->
            FfiCancellationToken().use { token ->
                val result = service.resolve(
                    "https://unsupported.invalid/watch?v=AACwyjlk8ko", token,
                )
                assertEquals(FfiErrorKind.UNSUPPORTED_SOURCE, result.error?.kind)
            }
        }
    }
}
