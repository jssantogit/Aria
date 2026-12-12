package com.music.aria

import com.music.aria.data.catalog.metadata.AppleArtistTitleHintSource
import com.music.aria.data.catalog.metadata.MusicBrainzAppleArtistUrlResolver
import com.music.aria.data.catalog.metadata.MusicBrainzArtistUrlLookup
import com.music.aria.data.catalog.metadata.MusicBrainzArtistApplePortraitResolver
import com.music.aria.data.catalog.metadata.MusicBrainzArtistRelationsLookup
import com.music.aria.data.catalog.metadata.MusicBrainzArtistPortraitReason
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCapabilityPolicy
import com.music.aria.data.providers.ProviderChoice
import com.music.aria.data.providers.ProviderDescriptor
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadiness
import com.music.aria.data.catalog.metadata.VerifiedAppleArtistTitleHintSource
import com.music.aria.data.catalog.metadata.parseMusicBrainzArtistApplePortrait
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AppleMusicBrainzArtistUrlResolverTest {
    private val artistId = 136975L
    private val storeUrl = "https://music.apple.com/br/artist/the-beatles/136975?uo=4"
    private val canonicalUrl = "https://music.apple.com/br/artist/the-beatles/136975"
    private val mbid = "b10bbbfc-cf9e-42e0-be17-e2c3e1d2600d"
    private val other = "f2eaa98b-fef5-4327-9e7f-7d6500fdb973"
    private val appleMusicRelation = "64785d6c-2eeb-4f86-9418-b6c2d6c53c13"

    private fun relation(id: String, type: String = appleMusicRelation) =
        """{"target-type":"artist","type-id":"$type",
            "artist":{"id":"$id","name":"The Beatles"}}"""

    private fun response(url: String = storeUrl, vararg relations: String) =
        """{"id":"0b513786-47c9-4e03-8b05-1fd1b09077b2",
            "resource":"$url","relations":[${relations.joinToString(",")}]}"""

    private fun forwardRelation(url: String, type: String = appleMusicRelation, ended: Boolean = false) =
        """{"target-type":"url","type-id":"$type","ended":$ended,"url":{"resource":"$url"}}"""

    private fun forwardResponse(id: String = mbid, vararg relations: String) =
        """{"id":"$id","relations":[${relations.joinToString(",")}]}"""

    @Test fun forwardRelationRequiresExactMbidAndUnambiguousAppleArtistIdentity() {
        val valid = forwardRelation(storeUrl)
        val link = parseMusicBrainzArtistApplePortrait(mbid, forwardResponse(mbid, valid))?.link
        assertEquals("itunes:br:artist:136975", link?.browseId)
        assertEquals("https://music.apple.com/br/artist/136975", link?.pageUrl)
        assertNull(parseMusicBrainzArtistApplePortrait(mbid, forwardResponse(other, valid)))
        assertNull(parseMusicBrainzArtistApplePortrait(mbid, forwardResponse(mbid, valid,
            forwardRelation("https://music.apple.com/us/artist/123")))?.link)
        assertNotNull(parseMusicBrainzArtistApplePortrait(mbid, forwardResponse(mbid, valid,
            forwardRelation("https://music.apple.com/us/artist/136975")))?.link)
    }

    private fun identityGate(): ProviderPolicyGate {
        val key = BuiltInProviderKeys.MUSICBRAINZ
        return ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key, setOf(ProviderCapability.IDENTITY), ProviderReadiness.READY)),
            mapOf(ProviderCapability.IDENTITY to listOf(ProviderChoice(key, true, 0))),
        ))
    }

    @Test fun portraitResolverDistinguishesAndCachesValidNoLinkEvidence() = runBlocking {
        var calls = 0
        val source = MusicBrainzArtistRelationsLookup {
            calls++
            forwardResponse(mbid)
        }
        val resolver = MusicBrainzArtistApplePortraitResolver(source, clock = { 10_000L })
        val gate = identityGate()
        val first = resolver.resolveDetailed(mbid, gate, 7L) { true }
        assertEquals(MusicBrainzArtistPortraitReason.NO_EXACT_RELATION, first.reason)
        assertFalse(first.fromCache)
        val second = resolver.resolveDetailed(mbid, gate, 7L) { true }
        assertEquals(MusicBrainzArtistPortraitReason.NO_EXACT_RELATION, second.reason)
        assertTrue(second.fromCache)
        assertEquals(1, calls)
    }

    @Test fun portraitResolverDistinguishesAmbiguousLinksAndDoesNotCacheTransportFailures() = runBlocking {
        val ambiguous = forwardResponse(mbid,
            forwardRelation(storeUrl),
            forwardRelation("https://music.apple.com/us/artist/136976"))
        val gate = identityGate()
        val ambiguousResolver = MusicBrainzArtistApplePortraitResolver(
            MusicBrainzArtistRelationsLookup { ambiguous }, clock = { 10_000L },
        )
        assertEquals(MusicBrainzArtistPortraitReason.AMBIGUOUS_RELATIONS,
            ambiguousResolver.resolveDetailed(mbid, gate, 7L) { true }.reason)

        var calls = 0
        val unavailable = MusicBrainzArtistApplePortraitResolver(
            MusicBrainzArtistRelationsLookup {
                calls++
                throw java.io.IOException("temporary")
            }, clock = { 10_000L },
        )
        assertEquals(MusicBrainzArtistPortraitReason.UNAVAILABLE,
            unavailable.resolveDetailed(mbid, gate, 7L) { true }.reason)
        assertEquals(MusicBrainzArtistPortraitReason.UNAVAILABLE,
            unavailable.resolveDetailed(mbid, gate, 7L) { true }.reason)
        assertEquals(2, calls)
    }

    @Test fun portraitResolverDoesNotMisclassifyRevocationDuringHttpAsTransportFailure() = runBlocking {
        var authorized = true
        val resolver = MusicBrainzArtistApplePortraitResolver(
            MusicBrainzArtistRelationsLookup {
                authorized = false
                throw java.io.IOException("request cancelled by revoked policy")
            },
        )
        assertEquals(MusicBrainzArtistPortraitReason.NOT_AUTHORIZED,
            resolver.resolveDetailed(mbid, identityGate(), 7L) { authorized }.reason)
    }

    @Test fun portraitResolverNeverQueriesForInvalidIdentityOrRevokedAccess() = runBlocking {
        var calls = 0
        val resolver = MusicBrainzArtistApplePortraitResolver(
            MusicBrainzArtistRelationsLookup { calls++; forwardResponse(mbid) },
        )
        val gate = identityGate()
        assertEquals(MusicBrainzArtistPortraitReason.INVALID_IDENTITY,
            resolver.resolveDetailed("not-an-mbid", gate, 7L) { true }.reason)
        assertEquals(MusicBrainzArtistPortraitReason.NOT_AUTHORIZED,
            resolver.resolveDetailed(mbid, gate, 7L) { false }.reason)
        assertEquals(0, calls)
    }

    @Test fun forwardRelationRejectsNamesakesAlbumsAndExpiredLinks() {
        for (url in listOf("https://music.apple.com.evil.invalid/br/artist/136975",
            "https://music.apple.com/br/album/136975", "http://music.apple.com/br/artist/136975")) {
            assertNull(parseMusicBrainzArtistApplePortrait(mbid,
                forwardResponse(mbid, forwardRelation(url)))?.link)
        }
        assertNull(parseMusicBrainzArtistApplePortrait(mbid,
            forwardResponse(mbid, forwardRelation(storeUrl, ended = true)))?.link)
        assertNull(parseMusicBrainzArtistApplePortrait(mbid,
            forwardResponse(mbid, forwardRelation(storeUrl, type = "other")))?.link)
    }

    private class Fake(var raw: String) : MusicBrainzArtistUrlLookup {
        val calls = mutableListOf<String>()
        val perUrl = mutableMapOf<String, String>()
        override suspend fun lookup(url: String): String {
            calls += url
            return perUrl[url] ?: raw
        }
    }

    @Test fun exactAppleMusicRelationBindsTheAppleArtistIdToTheMbArtistId() = runBlocking {
        val fake = Fake(response(storeUrl, relation(mbid)))
        val result = MusicBrainzAppleArtistUrlResolver(fake).resolve(artistId, "br", storeUrl)
        assertEquals(mbid, result)
        assertEquals(listOf(canonicalUrl, storeUrl), fake.calls)
    }

    @Test fun removesAppleTrackingParametersForMusicBrainzLinkLookup() = runBlocking {
        val fake = Fake("not json")
        fake.perUrl[canonicalUrl] = response(canonicalUrl, relation(mbid))
        assertEquals(mbid, MusicBrainzAppleArtistUrlResolver(fake)
            .resolve(artistId, "br", storeUrl))
        assertEquals(listOf(canonicalUrl, storeUrl), fake.calls)
    }

    @Test fun contradictoryLinksAcrossTheTwoOfficialUrlFormsRemainUnverified() =
        runBlocking {
            val fake = Fake(response(storeUrl, relation(other)))
            fake.perUrl[canonicalUrl] = response(canonicalUrl, relation(mbid))
            assertNull(MusicBrainzAppleArtistUrlResolver(fake)
                .resolve(artistId, "br", storeUrl))
        }

    @Test fun wrongArtistIdOrStorefrontNeverQueriesMusicBrainz() = runBlocking {
        val fake = Fake(response(storeUrl, relation(mbid)))
        val resolver = MusicBrainzAppleArtistUrlResolver(fake)
        assertNull(resolver.resolve(136976L, "br", storeUrl))
        assertNull(resolver.resolve(artistId, "us", storeUrl))
        assertNull(resolver.resolve(artistId, "br", "https://music.apple.com.evil.org/br/artist/name/136975"))
        assertNull(resolver.resolve(artistId, "br", "https://music.apple.com/br/album/name/136975"))
        assertNull(resolver.resolve(artistId, "br", "http://music.apple.com/br/artist/name/136975"))
        assertTrue(fake.calls.isEmpty())
    }

    @Test fun sourceCannotClaimADifferentAppleArtistEvenIfMbArtistNameMatches() = runBlocking {
        val fake = Fake(response("https://music.apple.com/br/artist/the-beatles/123",
            relation(mbid)))
        assertNull(MusicBrainzAppleArtistUrlResolver(fake).resolve(artistId, "br", storeUrl))
    }

    @Test fun nonAppleMusicRelationOrMissingArtistTargetIsNotProof() = runBlocking {
        val fake = Fake(response(storeUrl, relation(mbid,
            "63cc5d1f-f096-4c94-a43f-ecb32ea94161")))
        val resolver = MusicBrainzAppleArtistUrlResolver(fake)
        assertNull(resolver.resolve(artistId, "br", storeUrl))
        fake.raw = """{"resource":"$storeUrl","relations":[
            {"target-type":"release-group","type-id":"$appleMusicRelation",
             "release-group":{"id":"$mbid"}}]}"""
        assertNull(resolver.resolve(artistId, "br", storeUrl))
    }

    @Test fun conflictingMusicBrainzArtistLinksFailClosed() = runBlocking {
        val fake = Fake(response(storeUrl, relation(mbid), relation(other)))
        assertNull(MusicBrainzAppleArtistUrlResolver(fake).resolve(artistId, "br", storeUrl))
        fake.raw = response(storeUrl, relation(mbid), relation(mbid))
        assertEquals(mbid, MusicBrainzAppleArtistUrlResolver(fake)
            .resolve(artistId, "br", storeUrl))
    }

    @Test fun unverifiedOrMalformedResourceDoesNotProduceArtistLink() = runBlocking {
        val fake = Fake("""{"relations":[${relation(mbid)}]}""")
        val resolver = MusicBrainzAppleArtistUrlResolver(fake)
        assertNull(resolver.resolve(artistId, "br", storeUrl))
        fake.raw = "not json"
        assertNull(resolver.resolve(artistId, "br", storeUrl))
    }

    @Test fun hintSourceReceivesMbidOnlyForVerifiedAppleArtistAndFallsBackOnFailure() =
        runBlocking {
            val fake = Fake(response(storeUrl, relation(mbid)))
            val resolver = MusicBrainzAppleArtistUrlResolver(fake)
            val received = mutableListOf<String?>()
            val base = AppleArtistTitleHintSource { _, id ->
                received += id
                listOf("Abbey Road")
            }
            val source = VerifiedAppleArtistTitleHintSource(
                artistId, "br", storeUrl, resolver, base,
            )
            assertEquals(listOf("Abbey Road"), source.suggest("The Beatles", null))
            assertEquals(listOf(mbid), received)

            fake.raw = response(storeUrl, relation(mbid), relation(other))
            assertEquals(listOf("Abbey Road"), source.suggest("The Beatles", null))
            assertEquals(listOf(mbid, null), received)
        }
}
