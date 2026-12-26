package com.ekkus.offlineytplayer.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ekkus.offlineytplayer.coregateway.GeneratedUniffiSourceAnalysisGateway
import com.ekkus.offlineytplayer.coregateway.SourceAnalysisState
import com.ekkus.offlineytplayer.coregateway.SourceAnalysisUseCase
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The three refused links of the test-only source (scripts/owner_check.py) give the wording
 * the UI spec states, through the real core and the app's own mapping. No request is made.
 */
@RunWith(AndroidJUnit4::class)
class AddRefusedLinkFixtureSourceInstrumentedTest {
    @Test
    fun anUnavailableVideoSaysItIsUnavailable() = assertRefusal("unavailable", Unavailable)

    @Test
    fun anOfflineLiveStreamSaysTheSame() = assertRefusal("offline-live", Unavailable)

    @Test
    fun aVideoThatNeedsSignInSaysSo() = assertRefusal(
        "sign-in",
        "YouTube requires you to sign in for this video, which the app can't do. Analyzing again won't help.",
    )

    private fun assertRefusal(name: String, message: String) {
        val state = SourceAnalysisUseCase(GeneratedUniffiSourceAnalysisGateway.open()).use {
            it.analyzeBlocking("http://127.0.0.1/$name.oyp-refused.mp4")
        }
        // Without the feature these are ordinary direct links to a port nothing listens on.
        assumeTrue("core built without the fixture-sources feature", state !is SourceAnalysisState.NetworkFailure)
        assertEquals(message, (state as SourceAnalysisState.Failed).error.message)
    }

    private companion object {
        const val Unavailable = "This video is unavailable. It may be private or removed. Try another link."
    }
}
