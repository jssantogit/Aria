package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AppleMusicWebCuratorsTest {
    @Test fun expandedStyleSeedsRequireExactPublicIdentityCreditAndPlaylistType() {
        val fixtures = mapOf(
            "arabic pop" to listOf(
                AppleMusicWebItem("pl.13ed4275930a49a3840a9ea81913cc63",
                    AppleMusicWebKind.PLAYLIST,"br","Pop árabe: essenciais",
                    artistName="Apple Music: árabe",playlistType="editorial"),
                AppleMusicWebItem("pl.6fcb091df0ea47ba8226a0c45ec3a060",
                    AppleMusicWebKind.PLAYLIST,"br","Pop árabe: hits",
                    artistName="Apple Music: árabe",playlistType="editorial"),
            ),
            "uplifting trance" to listOf(
                AppleMusicWebItem("pl.11e22f7be86b45e5aa78071fad254c08",
                    AppleMusicWebKind.PLAYLIST,"br","Uplifting & Euphoric Trance",
                    artistName="Enhanced Music",playlistType="external"),
                AppleMusicWebItem("pl.9267a69da5b845a5a6ab6bb3278bc6da",
                    AppleMusicWebKind.PLAYLIST,"br","Uplifting Trance - Pure Euphoria & Energy",
                    artistName="Black Hole Recordings",playlistType="external"),
            ),
            "música caipira" to listOf(
                AppleMusicWebItem("pl.49e0acaa794846e5b339eabe5cacdc4e",
                    AppleMusicWebKind.PLAYLIST,"br","Música caipira: essenciais",
                    artistName="Apple Music",playlistType="editorial"),
            ),
        )
        assertEquals(40,amsEditorialBaselineStyleParents.size)
        assertEquals(3,amsEditorialExpandedStyleParents.size)
        assertEquals(fixtures.keys,amsEditorialExpandedStyleParents.keys)
        for ((tag,items) in fixtures) {
            assertTrue(amsSupportsEditorialTag(tag))
            assertEquals(items.map { it.id }.toSet(),amsStylePublicPlaylistCandidates(tag,"br").toSet())
            assertTrue(amsStylePublicPlaylistCandidates(tag,"us").isEmpty())
            for (item in items) {
                assertTrue(amsVerifiedSearchedStylePlaylist(item,tag,"br"))
                assertFalse(amsVerifiedSearchedStylePlaylist(item.copy(title="Wrong title"),tag,"br"))
                assertFalse(amsVerifiedSearchedStylePlaylist(item.copy(artistName="Wrong curator"),tag,"br"))
                assertFalse(amsVerifiedSearchedStylePlaylist(
                    item.copy(playlistType=if(item.playlistType=="external") "editorial" else "external"),tag,"br"))
                assertFalse(amsVerifiedSearchedStylePlaylist(item.copy(storefront="us"),tag,"us"))
                assertFalse(amsVerifiedSearchedStylePlaylist(item,"death metal","br"))
                assertFalse(amsVerifiedExpandedStylePlaylist(item.copy(id="pl.unknown"),tag,"br"))
            }
        }
        assertFalse(amsSupportsEditorialTag("p-pop"))
        assertTrue(appleMusicWebGenreNameMatches("Pop árabe","arabic pop"))
        assertFalse(appleMusicWebGenreNameMatches("Pop","arabic pop"))
        assertFalse(appleMusicWebGenreNameMatches("Arabic","arabic pop"))
        assertFalse(appleMusicWebGenreNameMatches("Trance","uplifting trance"))
        assertFalse(appleMusicWebGenreNameMatches("Sertanejo","música caipira"))
        assertFalse(appleMusicWebGenreNameMatches("Sertanejo raiz","música caipira"))
    }

    private val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
    private val search = ProviderCapability.CATALOG_SEARCH
    private val editorial = ProviderCapability.EDITORIAL_DISCOGRAPHY
    private fun gate(vararg caps: ProviderCapability) = ProviderPolicyGate(ProviderCapabilityPolicy(
        listOf(ProviderDescriptor(key, setOf(search,editorial), ProviderReadiness.READY)),
        caps.associateWith { listOf(ProviderChoice(key,true,0)) },
    ))

    private val curator = """{"data":[{"id":"123","type":"apple-curators","attributes":{"name":"Apple Music Metal"},
      "relationships":{"grouping":{"data":[{"relationships":{"tabs":{"data":[{"relationships":{"children":{"data":[
      {"attributes":{"name":"Lançamentos recentes"},"relationships":{"room":{"data":[{"id":"456","type":"rooms"}]}}},
      {"attributes":{"name":"Playlists"},"relationships":{"room":{"data":[{"id":"789","type":"rooms"}]}}}
      ]}}}]}}}]}}}]}"""

    @Test fun curatorKeepsNativeIdentityAndRoomProvenance() = runBlocking {
        var requests = 0
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { cap,path,args ->
            requests++
            assertEquals(editorial,cap)
            assertEquals("/v1/catalog/br/apple-curators/123",path)
            assertEquals("grouping,playlists",args["include"])
            curator
        })
        assertEquals(ProviderCallResult.Denied, AppleMusicWebEditorialGateway(catalog,gate(search)).appleCurator("123","br"))
        assertEquals(0,requests)
        val outcome = (AppleMusicWebEditorialGateway(catalog,gate(editorial)).appleCurator("123","br")
            as ProviderCallResult.Success).value.outcome as AppleMusicWebOutcome.Complete
        val value = outcome.value
        assertEquals("123",value.identity.id)
        assertEquals(listOf("456"),value.rooms.filter(::isAppleMusicWebCuratorReleaseRoom).map { it.id })
        assertTrue(value.rooms.all { it.curatorId == "123" && it.genreId == null })
        assertNull(resolveAppleMusicWebHomeRoom(value.rooms,"br",AppleMusicWebHomeShelf.RECENT_RELEASES))
    }

    @Test fun curatorSearchCannotSelectParentExternalOrAmbiguousIdentity() = runBlocking {
        val ref = AppleMusicWebCuratorRef("123","br","Apple Music Metal")
        assertEquals(ref,resolveAppleMusicWebGenreCurator(listOf(ref),"br","metal"))
        assertNull(resolveAppleMusicWebGenreCurator(listOf(ref),"br","hard rock"))
        assertNull(resolveAppleMusicWebGenreCurator(listOf(ref),"fr","metal"))
        assertNull(resolveAppleMusicWebGenreCurator(listOf(ref,ref.copy(id="456")),"br","metal"))
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { _,_,_ ->
            """{"results":{"apple-curators":{"data":[{"id":"123","type":"curators","attributes":{"name":"Apple Music Metal"}}]}}}"""
        })
        assertTrue(AppleMusicWebEditorialGateway(catalog,gate(search)).searchAppleCurators("Metal","br") is ProviderCallResult.Failed)
    }

    @Test fun localizedCuratorNamesAndPublicReferenceRemainScoped() {
        val rnb = AppleMusicWebCuratorRef("123","br","Apple Music: R&B")
        val electronic = AppleMusicWebCuratorRef("124","br","Apple Music: eletrônica")
        assertEquals(rnb,resolveAppleMusicWebGenreCurator(listOf(rnb),"br","rnb"))
        assertEquals(electronic,resolveAppleMusicWebGenreCurator(listOf(electronic),"br","electronic"))
        assertNull(resolveAppleMusicWebGenreCurator(listOf(electronic),"br","house"))
        assertEquals("976439543",appleMusicWebPublicCuratorReference("br","metal"))
        assertNull(appleMusicWebPublicCuratorReference("us","metal"))
        assertNull(appleMusicWebPublicCuratorReference("br","folk"))
        assertTrue("R&B" in appleMusicWebCuratorQueries("rnb"))
        assertTrue("eletrônica" in appleMusicWebCuratorQueries("electronic"))
    }

    @Test fun sparseSubgenrePlaylistQueriesOnlyNominateExactVerifiedTitles() {
        assertTrue("death metal hits" in amsStylePlaylistDiscoveryQueries("death metal"))
        assertTrue("technical death metal" in amsStylePlaylistDiscoveryQueries("death metal"))
        assertEquals(listOf("jazz fusion", "fusion jazz"), amsStyleDiscoveryQueries("jazz fusion"))
        assertTrue("fusion jazz" in amsStylePlaylistDiscoveryQueries("jazz fusion"))
        assertTrue("jazz fusion hits" in amsStylePlaylistDiscoveryQueries("jazz fusion"))
        assertTrue("jazz rock essentials" in amsStylePlaylistDiscoveryQueries("jazz fusion"))
        assertTrue(amsExactStylePlaylistTitle("Death Metal Hits", "death metal"))
        assertTrue(amsExactStylePlaylistTitle("Jazz Fusion Hits", "jazz fusion"))
        assertTrue(amsExactStylePlaylistTitle("Fusion Jazz Hits", "jazz fusion"))
        assertTrue(amsExactStylePlaylistTitle("Technical death metal: essenciais", "death metal"))
        assertTrue(amsExactStylePlaylistTitle("Fusion: Jazz-Rock in the '70s", "jazz fusion"))
        assertFalse(amsExactStylePlaylistTitle("Jazz Rock Hits", "jazz fusion"))
        assertFalse(amsExactStylePlaylistTitle("Jazz rock: essenciais", "jazz fusion"))
        assertFalse(amsExactStylePlaylistTitle("Deathcore: essenciais", "death metal"))
        assertFalse(amsExactStylePlaylistTitle("Black Metal Hits", "death metal"))
    }

    @Test fun sparsePlaylistCandidateOrderingKeepsAllExactSeedsInsideBound() {
        val death = amsStylePrimaryPlaylistCandidates(
            "death metal","br",listOf("search-1","search-2","search-3"),emptySet(),
        )
        assertEquals(listOf(
            "search-1","search-2",
            "pl.018ddac105ed408187a8f1297570a08d",
            "pl.09be37a1c57d408ca9308e6fe0b640c7",
            "pl.1056bc6abc6c40f396e35b6a836679b9",
            "pl.642867a8628840ac89b53163dcd4ad91",
        ),death)
        val jazz = amsStylePrimaryPlaylistCandidates(
            "jazz fusion","br",listOf("search-1","search-2","search-3"),emptySet(),
        )
        assertEquals(listOf(
            "search-1","search-2",
            "pl.9679c739b5bd40dc847bd212c03d5567",
            "pl.a0d04141a1a54fb7981090431f6e60c3",
            "pl.f20c60696db248228236e39cf75fd440",
        ),jazz)
        val excludingFirstSeed = amsStylePrimaryPlaylistCandidates(
            "jazz fusion","br",listOf("search-1","search-2","search-3"),
            setOf("apple_music_web:br:playlist:pl.9679c739b5bd40dc847bd212c03d5567"),
        )
        assertFalse("pl.9679c739b5bd40dc847bd212c03d5567" in excludingFirstSeed)
        assertTrue("pl.f20c60696db248228236e39cf75fd440" in excludingFirstSeed)
        assertTrue(amsStylePrimaryPlaylistCandidates("jazz fusion","us",emptyList(),emptySet()).isEmpty())
    }

    @Test fun sparseSubgenresGetLargerBoundedPlaylistBudgetAndRequireActualYield() {
        assertEquals(150,AMS_STYLE_PLAYLIST_HYDRATION_ID_BUDGET)
        assertEquals(6,amsStylePrimaryPlaylistCandidateLimit("death metal"))
        assertEquals(5,amsStylePrimaryPlaylistCandidateLimit("jazz fusion"))
        assertEquals(4,amsStylePrimaryPlaylistCandidateLimit("indie pop"))
        assertEquals(1,amsStylePlaylistMinimumCount("música caipira"))
        assertEquals(2,amsStylePlaylistMinimumCount("arabic pop"))
        assertEquals(2,amsStylePlaylistMinimumCount("uplifting trance"))
        assertFalse(amsStylePlaylistYieldSatisfied(2,24,0))
        assertFalse(amsStylePlaylistYieldSatisfied(2,11,12))
        assertFalse(amsStylePlaylistYieldSatisfied(1,24,12))
        assertTrue(amsStylePlaylistYieldSatisfied(2,12,12))
        assertTrue(amsStylePlaylistYieldSatisfied(3,18,15,3))
        assertFalse(amsStylePlaylistCoverageSatisfied(2,12,12,4,4))
        assertFalse(amsStylePlaylistCoverageSatisfied(2,12,12,8,3))
        assertTrue(amsStylePlaylistCoverageSatisfied(2,12,12,8,4))
        assertTrue(amsStylePlaylistCoverageSatisfied(3,24,18,10,5,3))
        assertTrue(amsStylePlaylistCoverageSatisfied(1,24,12,8,4,amsStylePlaylistMinimumCount("música caipira")))
        assertFalse(amsStylePlaylistCoverageSatisfied(1,24,12,7,4,amsStylePlaylistMinimumCount("música caipira")))
        assertFalse(amsStylePlaylistCoverageSatisfied(1,24,12,8,3,amsStylePlaylistMinimumCount("música caipira")))
    }

    @Test fun verifiedBrazilianDeathMetalAndJazzFusionPlaylistsAreNominatedByExactIdentity() {
        val deathId = "pl.018ddac105ed408187a8f1297570a08d"
        val technicalDeathId = "pl.09be37a1c57d408ca9308e6fe0b640c7"
        val jazzId = "pl.9679c739b5bd40dc847bd212c03d5567"
        val fusionJazzRockId = "pl.a0d04141a1a54fb7981090431f6e60c3"
        val jazzRockFallbackId = "pl.f20c60696db248228236e39cf75fd440"
        val folkId = "pl.ad5fb94a637445e7913da978dbe91e55"
        val indiePopId = "pl.9d8a8fd0612545f88a509e396c4f1d12"
        val baroqueId = "pl.4f94ca7ffe7d48538bd0e2606f1d3bbb"
        assertEquals(listOf(deathId, technicalDeathId), amsStylePublicPlaylistCandidates("death metal", "br"))
        assertEquals(listOf(jazzId, fusionJazzRockId, jazzRockFallbackId), amsStylePublicPlaylistCandidates("jazz fusion", "br"))
        assertEquals(listOf(folkId), amsStylePublicPlaylistCandidates("indie folk", "br"))
        assertEquals(listOf(indiePopId), amsStylePublicPlaylistCandidates("indie pop", "br"))
        assertEquals(listOf(baroqueId), amsStylePublicPlaylistCandidates("baroque", "br"))
        assertTrue(amsStylePublicPlaylistCandidates("death metal", "us").isEmpty())
        val death = AppleMusicWebItem(
            deathId, AppleMusicWebKind.PLAYLIST, "br", "Death metal: essenciais",
            artistName = "Apple Music Metal", playlistType = "editorial",
        )
        val technicalDeath = AppleMusicWebItem(
            technicalDeathId, AppleMusicWebKind.PLAYLIST, "br", "Technical death metal: essenciais",
            artistName = "Apple Music Metal", playlistType = "editorial",
        )
        val jazz = AppleMusicWebItem(
            jazzId, AppleMusicWebKind.PLAYLIST, "br", "Pioneiros do jazz fusion",
            artistName = "Apple Music", playlistType = "editorial",
        )
        val fusionJazzRock = AppleMusicWebItem(
            fusionJazzRockId, AppleMusicWebKind.PLAYLIST, "br", "Fusion: Jazz-Rock in the '70s",
            artistName = "Apple Music", playlistType = "editorial",
        )
        val jazzRockFallback = AppleMusicWebItem(
            jazzRockFallbackId, AppleMusicWebKind.PLAYLIST, "br", "Jazz rock: essenciais",
            artistName = "Apple Music: jazz", playlistType = "editorial",
        )
        val folk = AppleMusicWebItem(
            folkId, AppleMusicWebKind.PLAYLIST, "br", "Indie folk",
            artistName = "Apple Music Indie", playlistType = "editorial",
        )
        val indiePop = AppleMusicWebItem(
            indiePopId, AppleMusicWebKind.PLAYLIST, "br", "Indie Pop Essentials",
            artistName = "Apple Music Alternative", playlistType = "editorial",
        )
        val baroque = AppleMusicWebItem(
            baroqueId, AppleMusicWebKind.PLAYLIST, "br", "Baroque Essentials",
            artistName = "Apple Music Baroque", playlistType = "editorial",
        )
        assertTrue(amsVerifiedSearchedStylePlaylist(death, "death metal", "br"))
        assertTrue(amsVerifiedSearchedStylePlaylist(technicalDeath, "death metal", "br"))
        assertTrue(amsVerifiedSearchedStylePlaylist(jazz, "jazz fusion", "br"))
        assertTrue(amsVerifiedSearchedStylePlaylist(fusionJazzRock, "jazz fusion", "br"))
        assertTrue(amsVerifiedSearchedStylePlaylist(jazzRockFallback, "jazz fusion", "br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(jazzRockFallback.copy(id = "pl.unverified"), "jazz fusion", "br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(jazzRockFallback.copy(artistName = "Apple Music"), "jazz fusion", "br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(technicalDeath.copy(title = "Deathcore: essenciais"), "death metal", "br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(fusionJazzRock.copy(artistName = "User"), "jazz fusion", "br"))
        assertTrue(amsVerifiedSearchedStylePlaylist(folk, "indie folk", "br"))
        assertTrue(amsVerifiedSearchedStylePlaylist(indiePop, "indie pop", "br"))
        assertTrue(amsVerifiedSearchedStylePlaylist(baroque, "baroque", "br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(jazz.copy(storefront = "us"), "jazz fusion", "br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(jazz.copy(playlistType = "user"), "jazz fusion", "br"))
    }

    @Test fun parentCuratorRejectionReasonsSeparateIdentityFromMissingGenreEvidence() {
        val parent = AppleMusicWebCuratorRef("976439543","br","Apple Music Metal")
        val album = AppleMusicWebItem("1",AppleMusicWebKind.ALBUM,"br","A",genreNames=listOf("Metal"))
        val releaseRoom = AppleMusicWebRoomRef("br",null,"456","Lançamentos recentes",parent.id)
        assertEquals(AppleMusicWebCuratedAlbumRejectionReason.NO_EXACT_GENRE,
            appleMusicWebCuratedAlbumRejection(parent,"death metal",album,releaseRoom))
        assertNull(appleMusicWebCuratedAlbumRejection(parent,"death metal",
            album.copy(genreNames=listOf("Death Metal")),releaseRoom))
        assertEquals(AppleMusicWebCuratedAlbumRejectionReason.WRONG_KIND,
            appleMusicWebCuratedAlbumRejection(parent,"death metal",album.copy(kind=AppleMusicWebKind.SONG),releaseRoom))
        assertEquals(AppleMusicWebCuratedAlbumRejectionReason.WRONG_STOREFRONT,
            appleMusicWebCuratedAlbumRejection(parent,"death metal",album.copy(storefront="us"),releaseRoom))
        assertEquals(AppleMusicWebCuratedAlbumRejectionReason.CURATOR_MISMATCH,
            appleMusicWebCuratedAlbumRejection(parent.copy(id="999"),"death metal",album,releaseRoom))
        assertEquals(AppleMusicWebCuratedAlbumRejectionReason.ROOM_MISMATCH,
            appleMusicWebCuratedAlbumRejection(parent,"death metal",album,releaseRoom.copy(curatorId="999")))
    }

    @Test fun parentCuratorRequiresExactStyleEvidenceAndDoesNotInventAlbums() {
        val parent = AppleMusicWebCuratorRef("976439543","br","Apple Music Metal")
        val album = AppleMusicWebItem("1",AppleMusicWebKind.ALBUM,"br","A",genreNames=listOf("Metal"))
        val room = AppleMusicWebRoomRef("br",null,"123","Playlists",parent.id)
        assertTrue(amsSupportsEditorialTag("death metal"))
        assertNull(resolveAppleMusicWebGenreCurator(listOf(parent),"br","death metal"))
        assertTrue(amsVerifiedStyleParent(parent,"death metal"))
        assertFalse(amsVerifiedStyleParent(parent.copy(id="999"),"death metal"))
        assertFalse(appleMusicWebCuratedAlbumMatches(parent,"death metal",album))
        assertTrue(appleMusicWebCuratedAlbumMatches(parent,"death metal",album.copy(genreNames=listOf("Death Metal"))))
        val playlist = AppleMusicWebItem("pl.123",AppleMusicWebKind.PLAYLIST,"br","Death Metal Essentials")
        assertTrue(appleMusicWebCuratedPlaylistMatches(parent,"death metal",playlist,room))
        assertFalse(appleMusicWebCuratedPlaylistMatches(parent,"thrash metal",playlist,room))
        assertFalse(appleMusicWebCuratedPlaylistMatches(parent,"death metal",playlist.copy(title="Best of Metal"),room))
        assertFalse(appleMusicWebCuratedPlaylistMatches(parent,"death metal",playlist,room.copy(curatorId="999")))
    }

    @Test fun classicMetalReferenceAndLinkedAlbumMembershipStayScoped() {
        assertTrue(amsExactStylePlaylistTitle("Metal clássico: essenciais","heavy metal"))
        assertFalse(amsExactStylePlaylistTitle("Metal clássico","death metal"))
        val identity=AppleMusicWebItem("pl.cd0d991ea9b74d6298e094799ea94ee7",AppleMusicWebKind.PLAYLIST,"br","Metal clássico",artistName="Apple Music: metal")
        assertTrue(amsVerifiedStylePlaylistReference(identity,"heavy metal","br"))
        assertFalse(amsVerifiedStylePlaylistReference(identity.copy(artistName="User"),"heavy metal","br"))
        val song=AppleMusicWebItem("123",AppleMusicWebKind.SONG,"br","Song",storeUrl="https://music.apple.com/br/album/album/456?i=123")
        val album=AppleMusicWebItem("456",AppleMusicWebKind.ALBUM,"br","Album")
        val playlist=AppleMusicWebPlaylist(identity,listOf(song,song.copy(id="999"),song.copy(storefront="us")))
        assertEquals("456",com.music.aria.ui.amsStyleSongAlbumId(song,"br"))
        assertNull(com.music.aria.ui.amsStyleSongAlbumId(song.copy(albumId="789"),"br"))
        val shelf=com.music.aria.ui.amsStylePlaylistAlbumShelf(playlist,"br",listOf(album,album.copy(id="789")))
        assertEquals("Álbuns das playlists",shelf?.title)
        assertEquals(listOf(album.scopedId),shelf?.items?.map { it.browseId })
    }

    @Test fun sharedCuratorDoesNotMakeEveryAlbumBelongToBothGenres() {
        val shared = AppleMusicWebCuratorRef("982356287","br","Apple Music: pagode e samba")
        val samba = AppleMusicWebItem("1",AppleMusicWebKind.ALBUM,"br","A",genreNames=listOf("Samba"))
        val pagode = samba.copy(id="2",genreNames=listOf("Pagode"))
        assertTrue(appleMusicWebCuratorMatches(shared,"br","samba"))
        assertTrue(appleMusicWebCuratorMatches(shared,"br","pagode"))
        assertTrue(appleMusicWebCuratedAlbumMatches(shared,"samba",samba))
        assertFalse(appleMusicWebCuratedAlbumMatches(shared,"pagode",samba))
        assertTrue(appleMusicWebCuratedAlbumMatches(shared,"pagode",pagode))
        assertFalse(appleMusicWebCuratedAlbumMatches(shared,"samba",pagode))
        assertFalse(appleMusicWebCuratedAlbumMatches(shared,"pagode",samba.copy(genreNames=emptyList())))
        assertFalse(appleMusicWebCuratorMatches(shared.copy(id="999"),"br","pagode"))
        assertEquals(15,amsEditorialGenreCorpus.distinct().size)
        assertEquals(listOf("pop","rock","rap","electronic","jazz","k-pop","metal","rnb",
            "soul","samba","blues","pagode","forro","reggae","indie"),amsEditorialGenreCorpus)
        assertTrue(amsEditorialGenreCorpus.none { it in setOf("folk","hard rock","house","techno","trance","smooth jazz","bluegrass","trap") })
    }

    @Test fun forroSharedCuratorRequiresExplicitGenreEvidence() {
        val ref = AppleMusicWebCuratorRef("1586015196","br","Apple Music Forró e piseiro")
        val album = AppleMusicWebItem("1",AppleMusicWebKind.ALBUM,"br","A",genreNames=listOf("Forró"))
        assertEquals("1586015196",appleMusicWebPublicCuratorReference("br","forro"))
        assertNull(appleMusicWebPublicCuratorReference("us","forro"))
        assertTrue("forró" in appleMusicWebCuratorQueries("forro"))
        assertTrue("Apple Music forró e piseiro" in appleMusicWebCuratorQueries("forro"))
        assertTrue(appleMusicWebCuratorMatches(ref,"br","forro"))
        assertTrue(appleMusicWebCuratorIsSharedForTag(ref,"forro"))
        assertTrue(appleMusicWebCuratedAlbumMatches(ref,"forro",album))
        assertFalse(appleMusicWebCuratedAlbumMatches(ref,"forro",album.copy(genreNames=listOf("Piseiro"))))
        assertFalse(appleMusicWebCuratedAlbumMatches(ref,"forro",album.copy(genreNames=listOf("Brazilian"))))
        assertFalse(appleMusicWebCuratedAlbumMatches(ref,"forro",album.copy(genreNames=emptyList())))
        assertFalse(appleMusicWebCuratedAlbumMatches(ref,"forro",album.copy(storefront="us")))
        assertFalse(appleMusicWebCuratorMatches(ref.copy(id="999"),"br","forro"))
    }

    @Test fun soulCombinedLabelRequiresVerifiedSoulReleaseRoom() {
        val ref = AppleMusicWebCuratorRef("976439585","br","Apple Music Soul e funk")
        val room = AppleMusicWebRoomRef("br",null,"123","Lançamentos recentes",ref.id)
        val combined = AppleMusicWebItem("6779424635",AppleMusicWebKind.ALBUM,"br","Mood 2",genreNames=listOf("R&B/Soul"))
        assertEquals(AppleMusicWebCuratedAlbumEvidence.SOUL_COMBINED_LABEL,
            appleMusicWebCuratedAlbumEvidence(ref,"soul",combined,room))
        assertEquals(AppleMusicWebCuratedAlbumEvidence.EXACT_GENRE_LABEL,
            appleMusicWebCuratedAlbumEvidence(ref,"soul",combined.copy(genreNames=listOf("Soul")),room))
        assertFalse(appleMusicWebGenreNameMatches("R&B/Soul","soul"))
        assertFalse(appleMusicWebCuratedAlbumMatches(ref,"soul",combined))
        assertFalse(appleMusicWebCuratedAlbumMatches(ref,"soul",combined,room.copy(curatorId="999")))
        assertFalse(appleMusicWebCuratedAlbumMatches(ref,"soul",combined,room.copy(storefront="us")))
        assertFalse(appleMusicWebCuratedAlbumMatches(ref,"soul",combined,room.copy(title="Playlists")))
        assertFalse(appleMusicWebCuratedAlbumMatches(ref,"soul",combined,room.copy(genreId="21")))
        for (labels in listOf(listOf("Funk"),listOf("R&B"),listOf("Hip-Hop/Rap"),listOf("Music"),emptyList())) {
            assertFalse(appleMusicWebCuratedAlbumMatches(ref,"soul",combined.copy(genreNames=labels),room))
        }
        assertFalse(appleMusicWebCuratedAlbumMatches(ref,"soul",combined.copy(storefront="us"),room))
        assertFalse(appleMusicWebCuratedAlbumMatches(ref.copy(id="999"),"soul",combined,room.copy(curatorId="999")))
        assertFalse(appleMusicWebCuratedAlbumMatches(ref,"samba",combined,room))
    }

    @Test fun reggaeCuratorIsExactAndDoesNotBorrowRapIdentity() {
        val ref = AppleMusicWebCuratorRef("976439552","br","Apple Music: reggae")
        val album = AppleMusicWebItem("1",AppleMusicWebKind.ALBUM,"br","A")
        assertEquals("976439552",appleMusicWebPublicCuratorReference("br","reggae"))
        assertNull(appleMusicWebPublicCuratorReference("us","reggae"))
        assertNull(appleMusicWebPublicCuratorReference("br","trap"))
        assertTrue(appleMusicWebCuratorMatches(ref,"br","reggae"))
        assertFalse(appleMusicWebCuratorIsSharedForTag(ref,"reggae"))
        assertTrue(appleMusicWebCuratedAlbumMatches(ref,"reggae",album))
        assertFalse(appleMusicWebCuratedAlbumMatches(ref,"reggae",album.copy(storefront="us")))
        assertFalse(appleMusicWebCuratorMatches(AppleMusicWebCuratorRef("989061413","br","Apple Music: hip-hop/rap"),"br","reggae"))
        assertEquals(15,amsEditorialGenreCorpus.distinct().size)
        assertTrue("reggae" in amsEditorialGenreCorpus && "trap" !in amsEditorialGenreCorpus)
    }

    @Test fun wrongCuratorIdentityOrTypeCannotPublishRooms() = runBlocking {
        for (body in listOf(curator.replace("\"id\":\"123\"","\"id\":\"124\""),
            curator.replace("\"apple-curators\"","\"curators\""))) {
            val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { _,_,_ -> body })
            assertTrue(AppleMusicWebEditorialGateway(catalog,gate(editorial)).appleCurator("123","br") is ProviderCallResult.Failed)
        }
        assertFalse(AppleMusicWebOperationRegistry.allows(search,"/v1/catalog/br/apple-curators/123"))
        assertFalse(AppleMusicWebOperationRegistry.allows(editorial,"/v1/catalog/br/apple-curators/123/playlists"))
    }

    @Test fun liveKnownMetalPage() = runBlocking {
        org.junit.Assume.assumeTrue(System.getenv("AMS_CURATOR_LIVE") == "1")
        val gate = gate(search,editorial)
        val gateway = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission = RateLimitedProviderTransport { gate },
        )),gate)
        // Exact public reference supplied by the user. Test anchor only;
        // production discovery does not hardcode this ID.
        val response = gateway.appleCurator("976439543","br")
        val page = ((response as? ProviderCallResult.Success)?.value?.outcome as? AppleMusicWebOutcome.Complete)?.value
        println("AMS_CURATOR|tag=metal|stage=detail|rooms=" + (page?.rooms?.size ?: 0) +
            "|reason=" + when (val cause = (response as? ProviderCallResult.Failed)?.cause) {
                is AppleMusicWebHttpException -> "http_" + cause.status
                is AppleMusicWebProtocolException -> "protocol"
                else -> if (page != null) "success" else "unavailable"
            })
        assertNotNull(page)
        assertNotNull(resolveAppleMusicWebGenreCurator(listOf(page!!.identity),"br","metal"))
        val releases = page.rooms.filter(::isAppleMusicWebCuratorReleaseRoom)
        assertTrue(releases.isNotEmpty())
        val albums = linkedSetOf<String>()
        for (room in releases.take(3)) {
            val result = gateway.roomContents(room,AppleMusicWebKind.ALBUM)
            val rows = ((result as? ProviderCallResult.Success)?.value?.outcome as? AppleMusicWebOutcome.Complete)?.value
            println("AMS_CURATOR|tag=metal|stage=room|albums=" + (rows?.items?.size ?: 0))
            assertNotNull(rows)
            albums += rows!!.items.map { it.scopedId }
        }
        assertTrue(albums.size >= 6)
    }
}
