package com.music.aria.ui

import com.music.aria.data.catalog.metadata.AuthorizedLastFmPublicGenreReader
import com.music.aria.data.catalog.metadata.LastFmPublicGenreReader
import com.music.aria.data.catalog.metadata.LastFmPublicTagResponse
import com.music.aria.data.catalog.metadata.LastFmPublicTagTransport
import com.music.aria.data.providers.*
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LastFmGenreDiscoveryReadTest {
    @Test fun editorialDiscoveryRequiresIndependentIdentityAndCommunityCapabilities() {
        val expected = setOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.ITUNES,
            ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
            ProviderCapability.COMMUNITY_DISCOVERY to BuiltInProviderKeys.LASTFM,
        )
        assertEquals(expected, lastFmGenreDiscoveryCapabilities(BuiltInProviderKeys.ITUNES).toSet())
        assertEquals(
            expected - (ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.ITUNES) +
                (ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB),
            lastFmGenreDiscoveryCapabilities(BuiltInProviderKeys.APPLE_MUSIC_WEB).toSet(),
        )
        assertEquals(
            setOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ,
                ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
                ProviderCapability.COMMUNITY_DISCOVERY to BuiltInProviderKeys.LASTFM,
            ),
            lastFmGenreDiscoveryCapabilities(BuiltInProviderKeys.MUSICBRAINZ).toSet(),
        )
    }

    @Test fun discogsAddsItsOwnCatalogSearchPermissionWithoutReplacingOtherProofs() {
        assertEquals(
            setOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.DISCOGS,
                ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
                ProviderCapability.COMMUNITY_DISCOVERY to BuiltInProviderKeys.LASTFM,
                ProviderCapability.CATALOG_SEARCH to BuiltInProviderKeys.DISCOGS,
            ),
            lastFmGenreDiscoveryCapabilities(BuiltInProviderKeys.DISCOGS).toSet(),
        )
    }

    @Test fun lastfmCannotActAsTheEditorialIdentityProvider() = runBlocking {
        var requests = 0
        val reader = AuthorizedLastFmPublicGenreReader(
            LastFmPublicGenreReader(LastFmPublicTagTransport {
                requests++
                LastFmPublicTagResponse(200, "{}")
            }),
            gate = { null },
            endpoint = { "" },
            apiKey = { "test-key" },
        )
        assertNull(readLastFmGenreDiscovery(
            reader, "native:genre", "Jazz", BuiltInProviderKeys.LASTFM,
        ) { listOf("unverified") })
        assertEquals(0, requests)
    }

    private val mbid = "11111111-1111-4111-8111-111111111111"
    private val proof = NativeGenreRecordingEvidence(BuiltInProviderKeys.ITUNES,
        "itunes:br:track:123", mbid, "Song", "Artist", "itunes:br:album:456")

    private fun policy(editorialEnabled: Boolean = true) = ProviderCapabilityPolicy(
        listOf(
            ProviderDescriptor(BuiltInProviderKeys.LASTFM, setOf(ProviderCapability.COMMUNITY_DISCOVERY), ProviderReadiness.READY),
            ProviderDescriptor(BuiltInProviderKeys.ITUNES, setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY), ProviderReadiness.READY),
            ProviderDescriptor(BuiltInProviderKeys.MUSICBRAINZ, setOf(ProviderCapability.IDENTITY), ProviderReadiness.READY),
        ),
        mapOf(
            ProviderCapability.COMMUNITY_DISCOVERY to listOf(ProviderChoice(BuiltInProviderKeys.LASTFM, true, 0)),
            ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(ProviderChoice(BuiltInProviderKeys.ITUNES, editorialEnabled, 0)),
            ProviderCapability.IDENTITY to listOf(ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ, true, 0)),
        ),
    )

    private class DiscoveryTransport : LastFmPublicTagTransport {
        var calls = 0
        var onRead: () -> Unit = {}
        override suspend fun topTags(apiKey: String): LastFmPublicTagResponse = error("unexpected taxonomy")
        override suspend fun topTracks(apiKey: String, tag: String): LastFmPublicTagResponse {
            calls++
            onRead()
            return LastFmPublicTagResponse(200,
                """{"tracks":{"track":[{"name":"Song","mbid":"11111111-1111-4111-8111-111111111111","artist":{"name":"Artist"},"@attr":{"rank":"1"}}],"@attr":{"tag":"$tag","page":"1"}}}""")
        }
    }

    @Test fun productionReadAndSelectionShareCacheButNeverReviveAnOldPolicyOwner() = runBlocking {
        var owner = ProviderPolicyGate(policy())
        var now = 0L
        val transport = DiscoveryTransport()
        val reader = AuthorizedLastFmPublicGenreReader(LastFmPublicGenreReader(transport),
            gate = { owner }, endpoint = { "" }, apiKey = { "test-key" }, nowMillis = { now })
        suspend fun read() = readLastFmGenreDiscovery(
            reader, "jazz", "Jazz", BuiltInProviderKeys.ITUNES, gate = { owner },
        ) { listOf(proof) }
        fun select(snapshot: LastFmGenreDiscoverySnapshot<NativeGenreRecordingEvidence>?) =
            selectAppleGenreDiscovery("jazz", "Jazz", BuiltInProviderKeys.ITUNES,
                snapshot, listOf(proof), true)
        val original = requireNotNull(read())
        assertEquals(listOf(proof), select(original))
        assertEquals(listOf(proof), select(read()))
        assertEquals(1, transport.calls)
        owner = ProviderPolicyGate(policy())
        assertFalse(original.isCurrent())
        assertTrue(select(original).isEmpty())
        val renewed = requireNotNull(read())
        assertEquals(2, transport.calls)
        assertEquals(listOf(proof), select(renewed))
        now += 6L * 60 * 60 * 1000
        assertFalse(renewed.isCurrent())
        assertTrue(select(renewed).isEmpty())
    }

    @Test fun emptyProofsRevokedEditorialAndLostMembershipDoNotPublish() = runBlocking {
        val owner = ProviderPolicyGate(policy())
        val transport = DiscoveryTransport()
        val reader = AuthorizedLastFmPublicGenreReader(LastFmPublicGenreReader(transport),
            gate = { owner }, endpoint = { "" }, apiKey = { "test-key" }, nowMillis = { 0L })
        var rows = emptyList<NativeGenreRecordingEvidence>()
        suspend fun read() = readLastFmGenreDiscovery(
            reader, "jazz", "Jazz", BuiltInProviderKeys.ITUNES, gate = { owner },
        ) { rows }
        assertNull(read())
        assertEquals(0, transport.calls)
        rows = listOf(proof)
        owner.replace(policy(editorialEnabled = false))
        assertNull(read())
        assertEquals(0, transport.calls)
        owner.replace(policy())
        transport.onRead = { rows = emptyList() }
        assertNull(read())
        assertEquals(1, transport.calls)
        rows = listOf(proof)
        val valid = read()
        assertNotNull(valid)
        assertEquals(1, transport.calls)
        owner.replace(policy(editorialEnabled = false))
        assertFalse(requireNotNull(valid).isCurrent())
    }
}
