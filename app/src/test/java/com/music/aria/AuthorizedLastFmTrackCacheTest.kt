package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AuthorizedLastFmTrackCacheTest {
    private val provider = BuiltInProviderKeys.LASTFM
    private val capability = ProviderCapability.COMMUNITY_DISCOVERY
    private fun policy(enabled: Boolean) = ProviderCapabilityPolicy(
        listOf(ProviderDescriptor(provider, setOf(capability), readiness = ProviderReadiness.READY)),
        mapOf(capability to listOf(ProviderChoice(provider, enabled, 0))),
    )
    private class Transport : LastFmPublicTagTransport {
        var calls = 0
        var status = 200
        override suspend fun topTags(apiKey: String): LastFmPublicTagResponse =
            error("unexpected tag request")
        override suspend fun topTracks(apiKey: String, tag: String): LastFmPublicTagResponse {
            calls++
            return LastFmPublicTagResponse(status, """{"tracks":{"track":[{"name":"Song","mbid":"11111111-1111-4111-8111-111111111111","artist":{"name":"Artist"},"@attr":{"rank":"1"}}],"@attr":{"tag":"$tag","page":"1"}}}""")
        }
    }

    @Test fun cacheRespectsCredentialGateAndExpiry() = runBlocking {
        val gate = ProviderPolicyGate(policy(true))
        val transport = Transport()
        var key = "test-key"
        var now = 0L
        val reader = AuthorizedLastFmPublicGenreReader(LastFmPublicGenreReader(transport),
            gate = { gate }, endpoint = { "" }, apiKey = { key }, nowMillis = { now })
        val original = reader.readTopTracks("Jazz") as LastFmGenreTrackRead.Success
        assertSame(original, reader.readTopTracks(" jazz "))
        assertTrue(reader.isCurrentTrackRead("jazz", original))
        assertEquals(1, transport.calls)
        key = "changed-key"
        assertFalse(reader.isCurrentTrackRead("jazz", original))
        val refreshed = reader.readTopTracks("jazz") as LastFmGenreTrackRead.Success
        assertFalse(reader.isCurrentTrackRead("jazz", original))
        assertTrue(reader.isCurrentTrackRead("jazz", refreshed))
        assertEquals(2, transport.calls)
        gate.replace(policy(false))
        assertFalse(reader.isCurrentTrackRead("jazz", refreshed))
        assertEquals(LastFmGenreTrackRead.Denied, reader.readTopTracks("jazz"))
        gate.replace(policy(true))
        assertTrue(reader.readTopTracks("jazz") is LastFmGenreTrackRead.Success)
        assertEquals(3, transport.calls)
        val active = reader.readTopTracks("jazz") as LastFmGenreTrackRead.Success
        now += 6L * 60 * 60 * 1000
        assertFalse(reader.isCurrentTrackRead("jazz", active))
        assertTrue(reader.readTopTracks("jazz") is LastFmGenreTrackRead.Success)
        assertEquals(4, transport.calls)
    }

    @Test fun globalBackoffDoesNotSendOtherTagUntilDeadline() = runBlocking {
        val gate = ProviderPolicyGate(policy(true))
        val transport = Transport().apply { status = 429 }
        var now = 0L
        val reader = AuthorizedLastFmPublicGenreReader(LastFmPublicGenreReader(transport),
            gate = { gate }, endpoint = { "" }, apiKey = { "test-key" }, nowMillis = { now })
        assertEquals(LastFmGenreTrackRead.RateLimited, reader.readTopTracks("jazz"))
        transport.status = 200
        assertEquals(LastFmGenreTrackRead.RateLimited, reader.readTopTracks("rock"))
        assertEquals(1, transport.calls)
        now += 5L * 60 * 1000
        assertTrue(reader.readTopTracks("rock") is LastFmGenreTrackRead.Success)
        assertEquals(2, transport.calls)
    }

    @Test fun customEndpointAndRollingBudgetCannotBeBypassedByDifferentTags() = runBlocking {
        val gate = ProviderPolicyGate(policy(true))
        val transport = Transport()
        var endpoint = "https://example.invalid"
        var now = 0L
        val reader = AuthorizedLastFmPublicGenreReader(LastFmPublicGenreReader(transport),
            gate = { gate }, endpoint = { endpoint }, apiKey = { "test-key" }, nowMillis = { now })
        assertEquals(LastFmGenreTrackRead.Unavailable, reader.readTopTracks("jazz"))
        assertEquals(0, transport.calls)
        endpoint = ""
        repeat(12) { assertTrue(reader.readTopTracks("genre $it") is LastFmGenreTrackRead.Success) }
        assertEquals(LastFmGenreTrackRead.RateLimited, reader.readTopTracks("another genre"))
        assertEquals(12, transport.calls)
        now += 6L * 60 * 60 * 1000
        assertTrue(reader.readTopTracks("another genre") is LastFmGenreTrackRead.Success)
        assertEquals(13, transport.calls)
    }
}
