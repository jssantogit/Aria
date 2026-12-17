package com.music.aria.download

import org.junit.Assert.assertEquals
import org.junit.Test

class A4AcquiredCoverageWindowTest {
    private val providers=listOf("musicbrainz","apple_music_web","itunes")
    @Test fun indexedButUnverifiedAssetCannotContributeToCoverage() {
        val window=A4AcquiredCoverageWindow(providers)
        window.indexed("asset-a")
        window.linked("asset-a","itunes")
        assertEquals("1",window.metrics()["inspected_assets"])
        assertEquals("0",window.metrics()["verified_assets"])
        assertEquals("0",window.metrics()["trusted_itunes"])
    }
    @Test fun revocationRemovesEveryProviderAndDoesNotEraseIndexedDenominator() {
        val window=A4AcquiredCoverageWindow(providers)
        window.verified("asset-a",providers.toSet())
        window.verified("asset-b",setOf("musicbrainz"))
        window.invalidate("asset-a")
        assertEquals("2",window.metrics()["inspected_assets"])
        assertEquals("1",window.metrics()["verified_assets"])
        assertEquals("1",window.metrics()["trusted_musicbrainz"])
        assertEquals("0",window.metrics()["trusted_apple_music_web"])
        assertEquals("0",window.metrics()["trusted_itunes"])
    }
    @Test fun duplicateObservationsAndUpdatedSnapshotDoNotInflateNumerators() {
        val window=A4AcquiredCoverageWindow(providers)
        window.verified("asset-a",setOf("musicbrainz"))
        repeat(4) { window.linked("asset-a","itunes") }
        assertEquals("1",window.metrics()["trusted_itunes"])
        window.verified("asset-a",setOf("musicbrainz","apple_music_web"))
        assertEquals("1",window.metrics()["verified_assets"])
        assertEquals("0",window.metrics()["trusted_itunes"])
        assertEquals("1",window.metrics()["trusted_apple_music_web"])
    }
}
