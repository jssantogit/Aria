package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LastFmCommunityCacheTest {
    @Test fun sameCredentialReusesCacheButNewCredentialOrExpiryDoesNot() = runBlocking {
        val provider = BuiltInProviderKeys.LASTFM
        val cap = ProviderCapability.COMMUNITY_DISCOVERY
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(provider, setOf(cap), ProviderReadiness.READY)),
            mapOf(cap to listOf(ProviderChoice(provider, true, 0))),
        ))
        var key = "fixture-key"
        var now = 1L
        var calls = 0
        val adapter = AuthorizedLastFmPublicGenreReader(
            LastFmPublicGenreReader(LastFmPublicTagTransport {
                calls++
                LastFmPublicTagResponse(200, """{"toptags":{"tag":[{"name":"Jazz","count":100}]}}""")
            }), gate = { gate }, endpoint = { "" }, apiKey = { key }, nowMillis = { now },
        )
        assertTrue(adapter.currentHints().isEmpty())
        assertTrue(adapter.readTopTags() is LastFmPublicGenreRead.Success)
        assertEquals(listOf(LastFmCommunityGenreEvidence("jazz", 100)), adapter.currentHints())
        adapter.readTopTags()
        assertEquals(1, calls)
        key = "another-fixture-key"
        assertTrue(adapter.currentHints().isEmpty())
        adapter.readTopTags()
        assertEquals(2, calls)
        now += 6L * 60 * 60 * 1000
        assertTrue(adapter.currentHints().isEmpty())
        adapter.readTopTags()
        assertEquals(3, calls)
    }

    @Test fun rateLimitHasCooldownAndDeniedGateNeverReturnsCachedEvidence() = runBlocking {
        val provider = BuiltInProviderKeys.LASTFM
        val cap = ProviderCapability.COMMUNITY_DISCOVERY
        val allowed = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(provider, setOf(cap), ProviderReadiness.READY)),
            mapOf(cap to listOf(ProviderChoice(provider, true, 0))),
        ))
        var gate: ProviderPolicyGate? = allowed
        var now = 1L
        var calls = 0
        val adapter = AuthorizedLastFmPublicGenreReader(
            LastFmPublicGenreReader(LastFmPublicTagTransport {
                calls++
                LastFmPublicTagResponse(429, "")
            }), gate = { gate }, endpoint = { "" }, apiKey = { "fixture-key" }, nowMillis = { now },
        )
        assertEquals(LastFmPublicGenreRead.RateLimited, adapter.readTopTags())
        assertEquals(LastFmPublicGenreRead.RateLimited, adapter.readTopTags())
        assertEquals(1, calls)
        now += 5L * 60 * 1000
        adapter.readTopTags()
        assertEquals(2, calls)
        gate = null
        assertEquals(LastFmPublicGenreRead.Denied, adapter.readTopTags())
        gate = allowed
        adapter.readTopTags()
        assertEquals(3, calls)
    }
}
