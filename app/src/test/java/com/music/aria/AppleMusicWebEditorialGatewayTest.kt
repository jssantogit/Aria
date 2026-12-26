package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebCatalog
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebEditorialGateway
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebOutcome
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebTransport
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCallResult
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCapabilityPolicy
import com.music.aria.data.providers.ProviderChoice
import com.music.aria.data.providers.ProviderDescriptor
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadiness
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Safe boundary between public Apple Web catalog and canonical editorial callers. */
class AppleMusicWebEditorialGatewayTest {
    private val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
    private val search = ProviderCapability.CATALOG_SEARCH
    private val discography = ProviderCapability.EDITORIAL_DISCOGRAPHY

    private fun gate(vararg enabled: ProviderCapability): ProviderPolicyGate {
        val policy = ProviderCapabilityPolicy(
            descriptors = listOf(ProviderDescriptor(
                key = provider, capabilities = setOf(search, discography),
                readiness = ProviderReadiness.READY,
            )),
            choices = enabled.associateWith {
                listOf(ProviderChoice(provider, enabled = true, order = 0))
            },
        )
        return ProviderPolicyGate(policy)
    }

    @Test fun linkedSongBatchEnforcesRequestedIsrcAndCapability() = runBlocking {
        var calls = 0
        val transport=AppleMusicWebTransport { _,path,params ->
            calls++;assertEquals("/v1/catalog/br/songs",path)
            assertEquals("USAAA1234567",params["filter[isrc]"])
            """{"data":[{"id":"121","type":"songs","attributes":{"name":"Song","isrc":"USAAA1234567"}}],"next":"/v1/catalog/br/songs?offset=25"}"""
        }
        val denied=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(transport),gate(search))
        assertEquals(ProviderCallResult.Denied,denied.linkedSongMetadata(emptyList(),listOf("USAAA1234567"),"br"))
        assertEquals(0,calls)
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(transport),gate(discography))
        val result=gateway.linkedSongMetadata(emptyList(),listOf("USAAA1234567"),"br") as ProviderCallResult.Success
        val value=(result.value.outcome as AppleMusicWebOutcome.Complete).value
        assertTrue(value.truncated)
        assertEquals("121",value.rows.single().id)
        val wrong=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport { _,_,_ ->
            """{"data":[{"id":"121","type":"songs","attributes":{"name":"Song","isrc":"USAAA1234568"}}]}"""
        }),gate(discography))
        assertTrue(wrong.linkedSongMetadata(emptyList(),listOf("USAAA1234567"),"br") is ProviderCallResult.Failed)
    }

    @Test fun filteredMetadataPreservesNativeLinksAndMultiArtistEvidence() = runBlocking {
        val code="00036000291452"
        val transport=AppleMusicWebTransport { _,path,params ->
            assertEquals("/v1/catalog/br/albums",path)
            assertEquals(code,params["filter[upc]"])
            """{"data":[{"id":"10","type":"albums","attributes":{"name":"Album","upc":"00036000291452"},"relationships":{"artists":{"data":[{"id":"20","type":"artists"},{"id":"21","type":"artists"}]}}}],"meta":{"filters":{"upc":{"036000291452":[{"id":"10","type":"albums","href":"/v1/catalog/br/albums/10"}]}}}}"""
        }
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(transport),gate(discography))
        val result=gateway.filteredIdentityMetadata(AppleMusicWebKind.ALBUM,"upc",listOf(code),"br") as ProviderCallResult.Success
        val batch=(result.value.outcome as AppleMusicWebOutcome.Complete).value
        assertEquals(listOf("10"),batch.requestedLinks[code])
        assertEquals(listOf("20","21"),batch.rows.single().completeArtistIds)
        assertNull(batch.rows.single().item.artistId)
        assertFalse(batch.truncated)
        val denied=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(transport),gate(search))
        assertEquals(ProviderCallResult.Denied,denied.filteredIdentityMetadata(AppleMusicWebKind.ALBUM,"upc",listOf(code),"br"))
        assertTrue(gateway.filteredIdentityMetadata(AppleMusicWebKind.ALBUM,"upc",listOf("036000291453"),"br") is ProviderCallResult.Failed)
    }
    @Test fun equivalentIdsDoNotInferIdentityFromArrayOrder() = runBlocking {
        val transport=AppleMusicWebTransport { _,path,params ->
            assertEquals("/v1/catalog/jp/songs",path)
            assertEquals("100,101",params["filter[equivalents]"])
            """{"data":[{"id":"201","type":"songs","attributes":{"name":"A"},"relationships":{"artists":{"data":[{"id":"20","type":"artists"}],"next":"/v1/catalog/jp/songs/201/artists?offset=1"}}}],"meta":{"filters":{"equivalents":{"101":[{"id":"201","type":"songs","href":"/v1/catalog/jp/songs/201"}],"100":[{"id":"200","type":"songs","href":"/v1/catalog/jp/songs/200"}]}}}}"""
        }
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(transport),gate(discography))
        val result=gateway.filteredIdentityMetadata(AppleMusicWebKind.SONG,"equivalents",listOf("100","101"),"jp") as ProviderCallResult.Success
        val batch=(result.value.outcome as AppleMusicWebOutcome.Complete).value
        assertEquals(listOf("201"),batch.requestedLinks["101"])
        assertTrue(batch.truncated)
        assertNull(batch.rows.single().completeArtistIds)
        val wrong=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport { _,_,_ ->
            """{"data":[{"id":"201","type":"songs","attributes":{"name":"A"}}],"meta":{"filters":{"equivalents":{"999":[{"id":"201","type":"songs"}]}}}}"""
        }),gate(discography))
        assertTrue(wrong.filteredIdentityMetadata(AppleMusicWebKind.SONG,"equivalents",listOf("100"),"jp") is ProviderCallResult.Failed)
    }

    @Test fun searchDeniedBeforeTransportAndNeverFallsBackToItunes() = runBlocking {
        var requests = 0
        val gateway = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(
            AppleMusicWebTransport { _, _, _ -> requests++; fail("Network not authorized"); "{}" },
        ), gate())
        val outcome = gateway.search(AppleMusicWebKind.ARTIST, "BTS", "jp")
        assertEquals(ProviderCallResult.Denied, outcome)
        assertEquals(0, requests)
    }

    @Test fun searchCarriesAppleIdentityAndHonestPageCursorWithoutMbidsOrStreams() = runBlocking {
        val gateway = AppleMusicWebEditorialGateway(
            AppleMusicWebCatalog(AppleMusicWebTransport { cap, path, _ ->
                assertEquals(search, cap)
                assertEquals("/v1/catalog/br/search", path)
                """{"results":{"artists":{"data":[{"id":"121","type":"artists",
                    "attributes":{"name":"Artista"}}],"next":"/v1/catalog/br/search?offset=19"}}}"""
            }), gate(search),
        )
        val result = gateway.search(AppleMusicWebKind.ARTIST, "Artista", "BR")
        assertTrue(result is ProviderCallResult.Success)
        val value = (result as ProviderCallResult.Success).value
        assertEquals(provider, value.provider)
        assertEquals(search, value.capability)
        assertEquals("br", value.storefront)
        assertTrue(value.outcome is AppleMusicWebOutcome.Complete)
        val page = (value.outcome as AppleMusicWebOutcome.Complete).value
        assertTrue(page.hasMore)
        assertEquals("apple_music_web:br:artist:121", page.items.single().scopedId)
        assertNull(page.items.single().musicBrainzId)
        assertFalse(page.items.single().playable)
        assertNotEquals(BuiltInProviderKeys.ITUNES, value.provider)
    }

    @Test fun wrongSearchResourceTypeFailsRatherThanCrossContaminatingCatalog() = runBlocking {
        val gateway = AppleMusicWebEditorialGateway(
            AppleMusicWebCatalog(AppleMusicWebTransport { _, _, _ ->
                """{"results":{"songs":{"data":[{"id":"121","type":"artists",
                "attributes":{"name":"Not a song"}}]}}}"""
            }), gate(search),
        )
        val result = gateway.search(AppleMusicWebKind.SONG, "Song", "us")
        assertTrue(result is ProviderCallResult.Failed)
    }

    @Test fun duplicatedAppleResourceIdsOnOneSearchPageFailClosed() = runBlocking {
        val gateway = AppleMusicWebEditorialGateway(
            AppleMusicWebCatalog(AppleMusicWebTransport { _, _, _ ->
                """{"results":{"artists":{"data":[
                    {"id":"121","type":"artists","attributes":{"name":"A"}},
                    {"id":"121","type":"artists","attributes":{"name":"B"}}
                ]}}}"""
            }), gate(search),
        )
        assertTrue(gateway.search(AppleMusicWebKind.ARTIST, "test", "us") is ProviderCallResult.Failed)
    }

    @Test fun discographyPermissionCannotBeBorrowedFromSearch() = runBlocking {
        var requests = 0
        val gateway = AppleMusicWebEditorialGateway(
            AppleMusicWebCatalog(AppleMusicWebTransport { _, _, _ -> requests++; "{}" }),
            gate(search),
        )
        assertEquals(ProviderCallResult.Denied, gateway.artist("77", "br"))
        assertEquals(0, requests)
    }

    @Test fun revocationDuringSuspendedCatalogQueryNeverPublishesResult() = runBlocking {
        val active = gate(search)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val gateway = AppleMusicWebEditorialGateway(
            AppleMusicWebCatalog(AppleMusicWebTransport { _, _, _ ->
                entered.complete(Unit)
                release.await()
                """{"results":{"artists":{"data":[{"id":"77","type":"artists",
                    "attributes":{"name":"No stale publishing"}}]}}}"""
            }), active,
        )
        val request = async { gateway.search(AppleMusicWebKind.ARTIST, "BTS", "jp") }
        entered.await()
        active.replace(ProviderCapabilityPolicy(listOf(ProviderDescriptor(
            key = provider, capabilities = setOf(search, discography),
            readiness = ProviderReadiness.READY,
        ))))
        release.complete(Unit)
        assertEquals(ProviderCallResult.Stale, request.await())
    }

    @Test fun previewReadRequiresEditorialPermissionAndSuppressesRevokedResults() = runBlocking {
        val route = "apple_music_web:br:song:123"
        var calls = 0
        val denied = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(
            AppleMusicWebTransport { _, _, _ -> calls++; "{}" }),gate(search))
        assertEquals(ProviderCallResult.Denied,denied.songPreview(route))
        assertEquals(0,calls)
        val active = gate(discography)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val gateway = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(
            AppleMusicWebTransport { capability,path,args ->
                assertEquals(discography,capability)
                assertEquals("/v1/catalog/br/songs/123",path)
                assertTrue(args.isEmpty())
                entered.complete(Unit)
                release.await()
                """{"data":[{"id":"123","type":"songs","attributes":{"name":"Sample",
                    "previews":[{"url":"https://audio-ssl.itunes.apple.com/sample.m4a"}]}}]}"""
            }),active)
        val request = async { gateway.songPreview(route) }
        entered.await()
        active.replace(ProviderCapabilityPolicy(listOf(ProviderDescriptor(
            key=provider,capabilities=setOf(search,discography),readiness=ProviderReadiness.READY))))
        release.complete(Unit)
        assertEquals(ProviderCallResult.Stale,request.await())
    }

    @Test fun artistLinkageIsRecoveredByExactNativeIdOrRemainsPartial() = runBlocking {
        val requests = mutableListOf<String>()
        val gateway = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(
            AppleMusicWebTransport { _, path, _ ->
                requests += path
                if (path.endsWith("/songs/3")) {
                    """{"data":[{"id":"3","type":"songs"}]}"""
                } else if (path.endsWith("/view/top-songs")) {
                    """{"data":[{"id":"2","type":"songs","attributes":{"name":"Recovered"}},
                        {"id":"99","type":"songs","attributes":{"name":"Unrelated"}}]}"""
                } else {
                    """{"data":[{"id":"77","type":"artists","attributes":{"name":"Artist"},
                        "views":{"top-songs":{"data":[
                        {"id":"1","type":"songs","attributes":{"name":"First"}},
                        {"id":"2","type":"songs"},{"id":"3","type":"songs"}]}}}]}"""
                }
            }), gate(discography))
        val result = gateway.artist("77", "fr") as ProviderCallResult.Success
        val outcome = result.value.outcome as AppleMusicWebOutcome.Partial
        assertEquals(com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebCompleteness.UNRESOLVED_EDITORIAL_REFERENCES, outcome.reason)
        assertEquals(listOf("1", "2"), outcome.value.topSongs.map { it.id })
        assertEquals(1, outcome.value.unresolvedShelves.values.sum())
        assertEquals(listOf("/v1/catalog/fr/artists/77", "/v1/catalog/fr/artists/77/view/top-songs", "/v1/catalog/fr/songs/3"), requests)
    }

    @Test fun missingTopSongCanBeHydratedByExactSameStorefrontIdentity() = runBlocking {
        val requests = mutableListOf<String>()
        val gateway = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(
            AppleMusicWebTransport { cap, path, _ ->
                assertEquals(discography, cap)
                requests += path
                when (path) {
                    "/v1/catalog/fr/artists/77" -> """{"data":[{"id":"77","type":"artists",
                        "attributes":{"name":"Artist"},"views":{"top-songs":{"data":[
                        {"id":"3","type":"songs"}]}}}]}"""
                    "/v1/catalog/fr/artists/77/view/top-songs" -> """{"data":[{"id":"3","type":"songs"}]}"""
                    "/v1/catalog/fr/songs/3" -> """{"data":[{"id":"3","type":"songs",
                        "attributes":{"name":"Recovered","artistName":"Artist"}}]}"""
                    else -> error("Unexpected path")
                }
            }), gate(discography))
        val outcome = (gateway.artist("77", "fr") as ProviderCallResult.Success).value.outcome
            as AppleMusicWebOutcome.Complete
        assertEquals("apple_music_web:fr:song:3", outcome.value.topSongs.single().scopedId)
        assertEquals("Recovered", outcome.value.topSongs.single().title)
        assertEquals(3, requests.size)
    }

    @Test fun songAlbumLinkageDoesNotInventCollectionIdentityOrBorrowPermission() = runBlocking {
        var calls = 0
        val transport = AppleMusicWebTransport { cap, path, args ->
            calls++
            assertEquals(discography, cap)
            assertEquals("/v1/catalog/br/songs/3", path)
            assertEquals("albums", args["include"])
            """{"data":[{"id":"3","type":"songs","attributes":{"name":"Work","artistName":"Band"},
                "relationships":{"albums":{"data":[{"id":"10","type":"albums"}]}}}]}"""
        }
        val denied = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(transport), gate(search))
        assertEquals(ProviderCallResult.Denied, denied.songCollections("3", "br"))
        assertEquals(0, calls)
        val gateway = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(transport), gate(discography))
        val outcome = (gateway.songCollections("3", "br") as ProviderCallResult.Success).value.outcome
            as AppleMusicWebOutcome.Complete
        assertEquals(listOf("10"), outcome.value.albumIds)
        assertEquals("apple_music_web:br:song:3", outcome.value.song.scopedId)
        assertEquals(1, calls)
    }

    @Test fun malformedSongAlbumLinkageFailsClosed() = runBlocking {
        val gateway = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(
            AppleMusicWebTransport { _, _, _ ->
                """{"data":[{"id":"3","type":"songs","attributes":{"name":"Work"},
                    "relationships":{"albums":{"data":[{"id":"10","type":"artists"}]}}}]}"""
            }), gate(discography))
        assertTrue(gateway.songCollections("3", "br") is ProviderCallResult.Failed)
    }

    @Test fun missingRootIdentityIsNotReplacedByShelfLinkage() = runBlocking {
        val gateway = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(
            AppleMusicWebTransport { _, _, _ -> """{"data":[{"id":"77","type":"artists"}]}""" }),
            gate(discography))
        assertTrue(gateway.artist("77", "fr") is ProviderCallResult.Failed)
    }

    @Test fun albumPaginationFailureRemainsExplicitPartialWithSourceProvenance() = runBlocking {
        val gateway = AppleMusicWebEditorialGateway(
            AppleMusicWebCatalog(AppleMusicWebTransport { _, path, _ ->
                if (path.endsWith("relationships/tracks"))
                    """{"data":[],"next":"/v1/catalog/br/albums/10/relationships/tracks?offset=3"}"""
                else
                    """{"data":[{"id":"10","type":"albums","attributes":{"name":"Album"},
                        "relationships":{"tracks":{"data":[{"id":"1","type":"songs",
                            "attributes":{"name":"One"}}],
                        "next":"/v1/catalog/br/albums/10/relationships/tracks?offset=2"}}}]}"""
            }), gate(discography),
        )
        val result = gateway.album("10", "br")
        assertTrue(result is ProviderCallResult.Success)
        val value = (result as ProviderCallResult.Success).value
        assertEquals(provider, value.provider)
        assertEquals(discography, value.capability)
        assertTrue(value.outcome is AppleMusicWebOutcome.Partial)
        val partial = value.outcome as AppleMusicWebOutcome.Partial
        assertTrue(partial.value.possiblyTruncated)
        assertEquals(listOf("1"), partial.value.tracks.map { it.id })
    }

    @Test fun absentTracksRelationshipCannotBePublishedAsACompleteAlbum() = runBlocking {
        val gateway = AppleMusicWebEditorialGateway(
            AppleMusicWebCatalog(AppleMusicWebTransport { _, _, _ ->
                """{"data":[{"id":"10","type":"albums",
                    "attributes":{"name":"Pre-release"}}]}"""
            }), gate(discography),
        )
        val result = gateway.album("10", "br")
        assertTrue(result is ProviderCallResult.Success)
        val album = (result as ProviderCallResult.Success).value.outcome
        assertTrue(album is AppleMusicWebOutcome.Partial)
        val partial = album as AppleMusicWebOutcome.Partial
        assertTrue(partial.value.possiblyTruncated)
    }

    @Test fun declaredTrackCountCannotBeSilentlyIgnored() = runBlocking {
        val gateway = AppleMusicWebEditorialGateway(
            AppleMusicWebCatalog(AppleMusicWebTransport { _, _, _ ->
                """{"data":[{"id":"10","type":"albums",
                    "attributes":{"name":"Two tracks","trackCount":2},
                    "relationships":{"tracks":{"data":[{"id":"1","type":"songs",
                        "attributes":{"name":"Only one returned"}}]}}}]}"""
            }), gate(discography),
        )
        val result = gateway.album("10", "br")
        assertTrue(result is ProviderCallResult.Success)
        val outcome = (result as ProviderCallResult.Success).value.outcome
        assertTrue("Observed 1 of 2 tracks must stay partial", outcome is AppleMusicWebOutcome.Partial)
    }
}
