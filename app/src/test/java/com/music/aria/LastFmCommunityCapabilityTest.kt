package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LastFmCommunityCapabilityTest {
    private val key = BuiltInProviderKeys.LASTFM
    private val capability = ProviderCapability.COMMUNITY_DISCOVERY
    @Test fun publicAndScrobblingReadinessAreIndependent() {
        val inventory = ProviderCapabilityRegistry.inventory(lastfmPublicConfigured = true)
        assertEquals(ProviderReadiness.READY, inventory.single { it.key == key && it.capability == capability }.readiness)
        assertEquals(ProviderReadiness.NEEDS_CONFIGURATION, inventory.single { it.key == key && it.capability == ProviderCapability.LISTENING_STATISTICS }.readiness)
        val descriptors = ProviderCapabilityRegistry.descriptorsFrom(inventory)
        val policy = ProviderCapabilityPolicy(descriptors, mapOf(ProviderCapability.LISTENING_STATISTICS to listOf(ProviderChoice(key, true, 0))))
        assertFalse(policy.permits(capability, key))
    }
    @Test fun customEndpointCannotAuthorizeOfficialRead() = runBlocking {
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key, setOf(capability), ProviderReadiness.READY)),
            mapOf(capability to listOf(ProviderChoice(key, true, 0))),
        ))
        var calls = 0
        val adapter = AuthorizedLastFmPublicGenreReader(LastFmPublicGenreReader(LastFmPublicTagTransport {
            calls++; LastFmPublicTagResponse(200, """{"toptags":{"tag":[]}}""")
        }), gate = { gate }, endpoint = { "https://libre.fm/2.0/" }, apiKey = { "test-key" })
        assertFalse(isOfficialLastFmPublicConfiguration("https://libre.fm/2.0/", "test-key"))
        assertTrue(isOfficialLastFmPublicConfiguration("https://ws.audioscrobbler.com/2.0/", "test-key"))
        assertEquals(LastFmPublicGenreRead.NeedsConfiguration, adapter.readTopTags())
        assertEquals(0, calls)
    }
}
