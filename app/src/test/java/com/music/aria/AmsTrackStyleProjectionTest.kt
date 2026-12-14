package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.ui.*
import org.junit.Assert.*
import org.junit.Test

class AmsTrackStyleProjectionTest {
    @Test fun verifiedAlbumPoolDoesNotStopAtVisibleShelfCap() {
        val rows=(1..30).map { n -> AppleMusicWebItem(n.toString(),AppleMusicWebKind.ALBUM,"br","Album $n") }
        val conflict=rows.last().copy(title="Conflicting")
        val foreign=rows.first().copy(id="31",storefront="us")
        assertEquals((1..29).map(Int::toString),
            com.music.aria.ui.amsStyleVerifiedLinkedAlbumIds(rows+conflict+foreign,"br"))
    }

    @Test fun playlistArtistCandidateBudgetAllowsMoreThanSixWithoutGuessing() {
        val albums=(1..27).map { index -> AppleMusicWebItem(index.toString(),AppleMusicWebKind.ALBUM,"br",
            "Album $index",artistId=(100+index).toString()) }
        assertEquals((101..124).map(Int::toString),amsStylePlaylistArtistCandidates(albums,"br"))
    }

    @Test fun playlistArtistDiscoveryNeverGuessesIdentityOrForeignMarket() {
        val album=AppleMusicWebItem("20",AppleMusicWebKind.ALBUM,"br","Album",artistId="123")
        val conflicting=album.copy(artistId="456")
        assertTrue(amsStylePlaylistArtistCandidates(listOf(album,conflicting),"br").isEmpty())
        assertEquals(listOf("123"),amsStylePlaylistArtistCandidates(listOf(album,album,
            album.copy(id="21",artistId=null),album.copy(id="22",storefront="us",artistId="789")),"br"))
        val artist=AppleMusicWebItem("123",AppleMusicWebKind.ARTIST,"br","Artist")
        val shelf=requireNotNull(amsStylePlaylistArtistCards(listOf(artist,artist,
            artist.copy(id="456",storefront="us")),"br"))
        assertEquals("Artistas das playlists",shelf.title)
        assertEquals(listOf(artist.scopedId),shelf.items.map { it.browseId })
    }

    @Test fun datedStyleReleasesAreRecentVerifiedAndNewestFirst() {
        val today=java.time.LocalDate.parse("2026-11-29")
        val item=AppleMusicWebItem("20",AppleMusicWebKind.ALBUM,"br","Album",artistName="Artist",releaseDate="2026-09-01")
        val newer=item.copy(id="21",releaseDate="2026-11-01")
        val old=item.copy(id="22",releaseDate="2025-01-01")
        val future=item.copy(id="23",releaseDate="2026-12-01")
        val missing=item.copy(id="24",releaseDate=null)
        val conflict=item.copy(id="25",releaseDate="2026-10-01")
        val rows=listOf(item,newer,old,future,missing,conflict,conflict.copy(releaseDate="2026-10-02"),
            item.copy(id="26",storefront="us"),item.copy(id="27"))
        val shelf=requireNotNull(amsStyleRecentReleaseShelf(listOf("20","21","22","23","24","25","26"),"br",rows,today))
        assertEquals("Lançamentos",shelf.title)
        assertEquals(listOf(newer.scopedId,item.scopedId),shelf.items.map { it.browseId })
    }

    @Test fun styleTracksKeepExactAndEditorialEvidenceSeparate() {
        val song = AppleMusicWebItem("1",AppleMusicWebKind.SONG,"br","Song",artistName="Artist",
            albumId="20",genreNames=listOf("Death Metal"),storeUrl="https://music.apple.com/br/album/album/20?i=1")
        val broad = song.copy(id="2",genreNames=listOf("Metal"),
            storeUrl="https://music.apple.com/br/album/album/20?i=2")
        val foreign = song.copy(id="3",storefront="us",storeUrl="https://music.apple.com/us/album/album/20?i=3")
        val rows = listOf(song,song,broad,foreign)
        val exact = requireNotNull(amsStyleSongShelf(rows,"br","death metal"))
        assertEquals("Músicas do estilo",exact.title)
        assertEquals(listOf(song.scopedId),exact.items.map { it.browseId })
        val editorial = requireNotNull(amsStyleSongShelf(rows,"br",null))
        assertEquals("Músicas das playlists",editorial.title)
        assertEquals(listOf(song.scopedId,broad.scopedId),editorial.items.map { it.browseId })
        assertNull(amsStyleSongShelf(listOf(song,song.copy(title="Other")),"br","death metal"))
    }

    @Test fun trackDiscoveryAlsoRequiresVerifiedSongCoverage() {
        val albums=(1..12).map { i ->
            AppleMusicWebItem(i.toString(),AppleMusicWebKind.ALBUM,"br","Album $i")
        }
        val songs=albums.mapIndexed { index, album ->
            val id=(100+index).toString()
            AppleMusicWebItem(id,AppleMusicWebKind.SONG,"br","Song $id",
                artistName="Artist $index",albumId=album.id,
                genreNames=listOf("Jazz Fusion"),
                storeUrl="https://music.apple.com/br/album/album/${album.id}?i=$id")
        }
        assertFalse(amsStyleNeedsTrackDiscovery(songs,"br","jazz fusion",albums))
        // An exact link can nominate an album even when the song credit is
        // incomplete; such songs cannot satisfy the display coverage target.
        val missingCredit=songs.map { it.copy(artistName=null) }
        assertEquals(12,amsStyleTrackAlbumIds(missingCredit,"br","jazz fusion").size)
        assertTrue(amsStyleNeedsTrackDiscovery(missingCredit,"br","jazz fusion",albums))
    }

    @Test fun exactStyleSongsPreferDistinctCreditsBeforeTheVisibleCap() {
        val songs=(1..30).map { index ->
            AppleMusicWebItem(index.toString(),AppleMusicWebKind.SONG,"br","Song $index",
                artistName=if (index<=24) "Band" else "Artist $index",
                albumId="100",genreNames=listOf("Death Metal"),
                storeUrl="https://music.apple.com/br/album/album/100?i=$index")
        }
        val shelf=requireNotNull(amsStyleSongShelf(songs,"br","death metal"))
        assertEquals(24,shelf.items.size)
        assertEquals(songs.first().scopedId,shelf.items.first().browseId)
        assertEquals(7,shelf.items.map { it.subtitle }.distinct().size)
        assertEquals(24,shelf.items.map { it.browseId }.distinct().size)
        val playlist=requireNotNull(amsStyleSongShelf(songs,"br",null))
        assertEquals(songs.take(24).map { it.scopedId },playlist.items.map { it.browseId })
    }

    @Test fun styleArtistsRequireExactGenreAndStorefront() {
        val artist = AppleMusicWebItem("1",AppleMusicWebKind.ARTIST,"br","Artist",genreNames=listOf("Death Metal"))
        val broad = artist.copy(id="2",genreNames=listOf("Metal"))
        val foreign = artist.copy(id="3",storefront="us")
        assertEquals(listOf(artist.scopedId),requireNotNull(
            amsStyleArtistShelf(listOf(artist,broad,foreign),"br","death metal")).items.map { it.browseId })
        assertNull(amsStyleArtistShelf(listOf(artist,artist.copy(title="Different")),"br","death metal"))
    }

    @Test fun independentMetadataRetainsPriorityOverEditorialDuplicateWithoutInventingIdentity() {
        fun card(id: String,title: String,credit: String = "Artist") =
            com.music.aria.data.model.ShelfItem(title=title,subtitle=credit,
                thumbnailUrl=null,videoId=null,browseId="apple_music_web:br:album:$id")
        val verified = card("20","Album")
        val curated = card("21","Other album")
        val playlist = card("22","Playlist album")
        val conflict = card("23","Album A")
        val rows = listOf(
            com.music.aria.data.model.HomeShelf("Lançamentos",listOf(verified,curated,conflict.copy(title="Album B"))),
            com.music.aria.data.model.HomeShelf("Álbuns das playlists",listOf(verified,playlist)),
        )
        val result = amsMergeStyleMetadataShelf(
            com.music.aria.data.model.HomeShelf("Álbuns do estilo",listOf(verified,conflict)),
            rows,"br")
        assertEquals(listOf("Álbuns do estilo","Lançamentos","Álbuns das playlists"),result.shelves.map { it.title })
        assertEquals(listOf(verified,verified,curated,playlist),result.shelves.flatMap { it.items })
        assertEquals(setOf(conflict.browseId),result.rejectedIds)
        assertEquals(setOf(verified.browseId,curated.browseId,playlist.browseId,conflict.browseId),result.excludedIds)
        assertEquals(rows,amsMergeStyleMetadataShelf(null,rows,"br").shelves)
        val foreign = verified.copy(browseId="apple_music_web:us:album:20")
        assertEquals(rows,amsMergeStyleMetadataShelf(
            com.music.aria.data.model.HomeShelf("Álbuns do estilo",listOf(foreign)),rows,"br").shelves)
        val allRejected = amsMergeStyleMetadataShelf(
            com.music.aria.data.model.HomeShelf("Álbuns do estilo",listOf(conflict)),
            listOf(com.music.aria.data.model.HomeShelf("Lançamentos",listOf(conflict.copy(title="Album B")))),"br")
        assertTrue(allRejected.shelves.isEmpty())
        assertEquals(setOf(conflict.browseId),allRejected.excludedIds)
        assertEquals(allRejected.rejectedIds,allRejected.excludedIds)
    }

    @Test fun rawTrackCandidatesDoNotExhaustDiscoveryBeforeAlbumAdmission() {
        val songs = (1..14).map { index ->
            AppleMusicWebItem(index.toString(),AppleMusicWebKind.SONG,"br","Track",
                artistName="Verified Artist",albumId=(100+index).toString(),genreNames=listOf("Jazz Fusion"),
                storeUrl="https://music.apple.com/br/album/album/${100+index}?i=$index")
        }
        val albums = (101..114).map { AppleMusicWebItem(it.toString(),AppleMusicWebKind.ALBUM,"br","Album") }
        assertEquals(14,amsStyleTrackAlbumIds(songs,"br","jazz fusion").size)
        assertTrue(amsStyleNeedsTrackDiscovery(songs,"br","jazz fusion",emptyList()))
        assertTrue(amsStyleNeedsTrackDiscovery(songs,"br","jazz fusion",albums.take(6)))
        assertTrue(amsStyleNeedsTrackDiscovery(songs,"br","jazz fusion",albums.take(11)))
        assertFalse(amsStyleNeedsTrackDiscovery(songs,"br","jazz fusion",albums.take(12)))
        assertTrue(amsStyleNeedsTrackDiscovery(songs,"br","jazz fusion",
            albums.take(12) + albums.first().copy(title="Conflicting identity")))
        val later = songs + songs.first().copy(albumId="999",
            storeUrl="https://music.apple.com/br/album/album/999?i=1")
        assertTrue(amsStyleNeedsTrackDiscovery(later,"br","jazz fusion",albums.take(12)))
    }

    @Test fun editorialStyleGrammarAndCandidateRankingAreStrictAndBounded() {
        assertTrue(amsExactStylePlaylistTitle("Tendências: hard rock","hard rock"))
        assertTrue(amsExactStylePlaylistTitle("Novidades: Hard Rock","hard rock"))
        assertTrue(amsExactStylePlaylistTitle("Música barroca: essenciais","baroque"))
        assertFalse(amsExactStylePlaylistTitle("Grandes riffs","hard rock"))
        assertFalse(amsExactStylePlaylistTitle("Natal roqueiro","hard rock"))
        assertFalse(amsExactStylePlaylistTitle("Novidades: rock","hard rock"))
        assertFalse(amsExactStylePlaylistTitle("Novidades: hard rock e metal","hard rock"))
        assertFalse(amsExactStylePlaylistTitle("J.S. Bach: essenciais","baroque"))
        fun card(id: String,title: String) = com.music.aria.data.model.ShelfItem(
            title=title,subtitle="Apple Music",thumbnailUrl=null,videoId=null,browseId="apple_music_web:br:playlist:$id")
        val generic = card("pl.generic123","Grandes riffs")
        val exact = card("pl.exact123","Tendências: hard rock")
        val second = card("pl.second123","Novidades: Hard Rock")
        val unrelated = card("pl.other123","Natal roqueiro")
        assertEquals(listOf(exact,second),amsStyleCuratorPlaylistCandidates(
            listOf(generic,exact,unrelated,second),"hard rock"))
        assertEquals(listOf(second,generic),amsStyleCuratorPlaylistCandidates(
            listOf(generic,exact,exact.copy(title="Conflicting title"),second),"hard rock"))
    }

    @Test fun curatorPlaylistDetailRequiresUnchangedIdentityAndStyleEvidence() {
        val identity = AppleMusicWebItem("pl.example123",AppleMusicWebKind.PLAYLIST,"br",
            "Jazz Fusion",artistName="Apple Music Jazz",playlistType="editorial",
            storeUrl="https://music.apple.com/br/playlist/jazz-fusion/pl.example123")
        val card = com.music.aria.data.model.ShelfItem(title=identity.title,subtitle="Apple Music Jazz",
            thumbnailUrl=null,videoId=null,browseId=identity.scopedId)
        fun valid(item: AppleMusicWebItem) =
            amsStyleCuratorPlaylistDetailMatches(item,identity.id,"br","jazz fusion",card)
        assertTrue(valid(identity))
        assertFalse(valid(identity.copy(title="Jazz")))
        assertFalse(valid(identity.copy(artistName="Other curator")))
        assertFalse(valid(identity.copy(playlistType="user-shared")))
        assertFalse(valid(identity.copy(storefront="us")))
        assertFalse(valid(identity.copy(id="pl.other123")))
        assertFalse(valid(identity.copy(storeUrl=null)))
        val broad = identity.copy(title="Modern Jazz",genreNames=listOf("Jazz"))
        val matchingCard = card.copy(title="Modern Jazz")
        assertFalse(amsStyleCuratorPlaylistDetailMatches(broad,identity.id,"br","jazz fusion",matchingCard))
        assertTrue(amsStyleCuratorPlaylistDetailMatches(broad.copy(genreNames=listOf("Jazz Fusion")),
            identity.id,"br","jazz fusion",matchingCard))
    }

    @Test fun conflictingSongLinksCannotAuthorizeEitherAlbumAcrossCompositionSources() {
        val song = AppleMusicWebItem("1",AppleMusicWebKind.SONG,"br","Track",albumId="20",
            storeUrl="https://music.apple.com/br/album/album/20?i=1",genreNames=listOf("Jazz Fusion"))
        val other = song.copy(albumId="21",storeUrl="https://music.apple.com/br/album/album/21?i=1",
            genreNames=listOf("Jazz"))
        val sparse = song.copy(albumId=null,genreNames=emptyList())
        val playlist = AppleMusicWebItem("pl.example123",AppleMusicWebKind.PLAYLIST,"br","Editorial")
        assertTrue(amsStyleTrackAlbumIds(listOf(song,other),"br","jazz fusion").isEmpty())
        val inconsistentUrl = other.copy(albumId="20")
        assertNull(amsStyleSongAlbumId(inconsistentUrl,"br"))
        assertTrue(amsStyleTrackAlbumIds(listOf(song,inconsistentUrl),"br","jazz fusion").isEmpty())
        assertTrue(amsStyleSupplementalAlbumIds(listOf(song,inconsistentUrl),emptyList(),"br",emptySet()).isEmpty())
        assertTrue(amsStylePlaylistAlbumIds(AppleMusicWebPlaylist(playlist,listOf(song,inconsistentUrl)),"br").isEmpty())
        assertTrue(amsStyleTrackAlbumIds(listOf(song,song.copy(title="Different song")),"br","jazz fusion").isEmpty())
        assertTrue(amsStyleTrackAlbumIds(listOf(song.copy(artistName="Artist A"),
            song.copy(artistName="Artist B")),"br","jazz fusion").isEmpty())
        assertTrue(amsStyleSupplementalAlbumIds(listOf(song,other),emptyList(),"br",emptySet()).isEmpty())
        assertTrue(amsStylePlaylistAlbumIds(AppleMusicWebPlaylist(playlist,listOf(song,other)),"br").isEmpty())
        assertEquals(listOf("20"),amsStyleTrackAlbumIds(listOf(song,sparse),"br","jazz fusion"))
        assertTrue(amsStyleTrackAlbumIds(listOf(song.copy(isrc="A"),song.copy(isrc="B")),"br","jazz fusion").isEmpty())
    }

    @Test fun supplementalCandidatesDoNotTurnSearchRankOrParentLabelsIntoStyleEvidence() {
        val song = AppleMusicWebItem("1",AppleMusicWebKind.SONG,"br","Track",
            albumId="21",storeUrl="https://music.apple.com/br/album/album/21?i=1",
            genreNames=listOf("Jazz"))
        val broad = AppleMusicWebItem("20",AppleMusicWebKind.ALBUM,"br","Album",genreNames=listOf("Jazz"))
        val foreign = broad.copy(id="22",storefront="us",genreNames=listOf("Jazz Fusion"))
        assertTrue(amsStyleTrackAlbumIds(listOf(song),"br","jazz fusion").isEmpty())
        assertEquals(listOf("20","21"),amsStyleSupplementalAlbumIds(listOf(song),listOf(broad,foreign),"br",emptySet()))
        assertEquals(listOf("21"),amsStyleSupplementalAlbumIds(listOf(song),listOf(broad),"br",setOf("20")))
        assertTrue(amsStyleAlbumLabelIds(listOf(broad,foreign),"br","jazz fusion").isEmpty())
        val hydrated = broad.copy(genreNames=listOf("Jazz Fusion"),artistName="Artist",
            storeUrl="https://music.apple.com/br/album/album/20")
        val rows = listOf(broad,foreign,hydrated)
        val ids = amsStyleAlbumLabelIds(rows,"br","jazz fusion")
        assertEquals(listOf("20"),ids)
        val item = requireNotNull(amsStyleTrackAlbumShelf(ids,"br",rows)).items.single()
        assertEquals("Artist",item.subtitle)
        assertEquals(hydrated.storeUrl,item.appleStoreUrl)
        assertNull(amsStyleTrackAlbumShelf(ids,"br",rows + hydrated.copy(title="Conflicting title")))
    }

    @Test fun supplementalDiscoveryIsFairAndBounded() {
        val albums = (1..60).map { AppleMusicWebItem(it.toString(),AppleMusicWebKind.ALBUM,"br","Album") }
        val songs = (1..60).map { index ->
            AppleMusicWebItem(index.toString(),AppleMusicWebKind.SONG,"br","Track",
                albumId=(100+index).toString(),storeUrl="https://music.apple.com/br/album/album/${100+index}?i=$index")
        }
        val ids = amsStyleSupplementalAlbumIds(songs,albums,"br",emptySet())
        assertEquals(50,ids.size)
        assertEquals(listOf("1","101","2","102"),ids.take(4))
        assertEquals(2,ids.chunked(25).size)
    }

    @Test fun playlistPreviewUsesAdmissionBudgetAndPreservesEditorialProvenance() {
        val identity = AppleMusicWebItem("pl.example123",AppleMusicWebKind.PLAYLIST,"br","Editorial")
        val tracks = (1..110).map { index ->
            AppleMusicWebItem(index.toString(),AppleMusicWebKind.SONG,"br","Track $index",
                albumId=(100+index).toString(),
                storeUrl="https://music.apple.com/br/album/album/${100+index}?i=$index")
        }
        val playlist = AppleMusicWebPlaylist(identity,tracks)
        val ids = amsStylePlaylistAlbumIds(playlist,"br")
        assertEquals((101..200).map { it.toString() },ids)
        assertEquals(4,ids.chunked(25).size)
        assertEquals("102",amsStylePlaylistAlbumIds(playlist,"br",setOf("apple_music_web:br:album:101")).first())
        assertTrue(amsStylePlaylistAlbumIds(playlist,"us").isEmpty())
        val albums = (126..160).map { id ->
            AppleMusicWebItem(id.toString(),AppleMusicWebKind.ALBUM,"br","Album $id",artistName="Artist",
                storeUrl="https://music.apple.com/br/album/album/$id")
        }
        val conflicting = albums.first().copy(artistName="Different artist")
        val sparse = albums[1].copy(genreNames=listOf("Jazz"))
        val shelf = requireNotNull(amsStylePlaylistAlbumShelf(playlist,"br",albums + conflicting + sparse))
        assertEquals("Álbuns das playlists",shelf.title)
        assertEquals(24,shelf.items.size)
        assertEquals("apple_music_web:br:album:127",shelf.items.first().browseId)
        assertEquals("apple_music_web:br:album:150",shelf.items.last().browseId)
    }

    @Test fun trackDiscoveryPreservesCandidatesBeyondOneMetadataBatch() {
        val tracks = (1..35).map { index ->
            AppleMusicWebItem(index.toString(),AppleMusicWebKind.SONG,"br","Track $index",
                albumId=(100+index).toString(),
                storeUrl="https://music.apple.com/br/album/album/${100+index}?i=$index",
                genreNames=listOf("Jazz Fusion"))
        }
        val ids = amsStyleTrackAlbumIds(tracks,"br","jazz fusion")
        assertEquals((101..135).map { it.toString() },ids)
        assertEquals(listOf(25,10),ids.chunked(25).map { it.size })
    }

    @Test fun missingEarlyCandidatesCannotConsumeTheVisibleAlbumBudget() {
        val candidates = (1..35).map { it.toString() }
        val resolved = (12..35).map { index ->
            AppleMusicWebItem(index.toString(),AppleMusicWebKind.ALBUM,"br","Album $index",
                artistName="Artist",storeUrl="https://music.apple.com/br/album/album/$index")
        }
        val shelf = requireNotNull(amsStyleTrackAlbumShelf(candidates,"br",resolved))
        assertEquals(24,shelf.items.size)
        assertEquals("apple_music_web:br:album:35",shelf.items.last().browseId)
    }

    @Test fun conflictingAlbumIdentityIsRejectedButOptionalMetadataDifferencesAreAllowed() {
        val album = AppleMusicWebItem("20",AppleMusicWebKind.ALBUM,"br","Album",artistName="Artist",
            artistId="55",upc="123456789012",storeUrl="https://music.apple.com/br/album/album/20")
        val sparse = album.copy(artistId=null,upc=null,genreNames=listOf("Jazz"))
        assertEquals(1,requireNotNull(amsStyleTrackAlbumShelf(listOf("20"),"br",listOf(album,sparse))).items.size)
        assertNull(amsStyleTrackAlbumShelf(listOf("20"),"br",listOf(album,album.copy(title="Other release"))))
        assertNull(amsStyleTrackAlbumShelf(listOf("20"),"br",listOf(album,album.copy(artistId="56"))))
        assertNull(amsStyleTrackAlbumShelf(listOf("20"),"br",listOf(album,album.copy(upc="987654321098"))))
    }

    @Test fun droneEditorialCandidateNeverAdmitsDroneMetalOrForeignMarket() {
        val candidate = AppleMusicWebItem("pl.0ce234a90e744532b0561dbbb7b21d4f",
            AppleMusicWebKind.PLAYLIST,"br","O melhor do drone",artistName="Apple Music",playlistType="editorial")
        assertTrue(amsVerifiedSearchedStylePlaylist(candidate,"drone","br"))
        assertTrue(amsVerifiedSearchedStylePlaylist(candidate.copy(title="Best of Drone"),"drone","br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(candidate.copy(title="Drone Metal: essenciais"),"drone","br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(candidate.copy(storefront="ch"),"drone","br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(candidate.copy(playlistType="user-shared"),"drone","br"))
        assertTrue(candidate.id in amsStylePublicPlaylistCandidates("drone","br"))
        assertTrue(amsStylePublicPlaylistCandidates("drone","ch").isEmpty())
    }

    @Test fun localizedPostStylesPreserveSpecificity() {
        assertTrue(appleMusicWebGenreNameMatches("Pós-punk","post-punk"))
        assertTrue(appleMusicWebGenreNameMatches("Pós-rock","post-rock"))
        val punk = AppleMusicWebItem("pl.397f9243a6f442eca2399c65402677e1",
            AppleMusicWebKind.PLAYLIST,"br","Pós-punk: essenciais",
            artistName="Apple Music: alternativo",playlistType="editorial")
        val rock = punk.copy(id="pl.95ac5e708e874dbd97ceb435554b25ef",
            title="Pós-rock: essenciais",artistName="Apple Music: indie")
        assertTrue(amsVerifiedSearchedStylePlaylist(punk,"post-punk","br"))
        assertTrue(amsVerifiedSearchedStylePlaylist(punk.copy(title="Pós-punk: joias ocultas"),"post-punk","br"))
        assertTrue(amsVerifiedSearchedStylePlaylist(rock,"post-rock","br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(punk,"post-rock","br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(rock,"post-punk","br"))
        assertFalse(amsExactStylePlaylistTitle("Rock: joias ocultas","post-rock"))
        assertFalse(amsExactStylePlaylistTitle("Drone Metal: essenciais","drone"))
    }

    @Test fun observedEditorialTitlesAllowNarrowQualifiersWithoutParentSubstitution() {
        fun playlist(title: String,credit: String) = AppleMusicWebItem("pl.example123",
            AppleMusicWebKind.PLAYLIST,"br",title,artistName=credit,playlistType="editorial")
        assertTrue(amsVerifiedSearchedStylePlaylist(playlist("Rock progressivo: essenciais","Apple Music: rock clássico"),"progressive rock","br"))
        assertTrue(amsVerifiedSearchedStylePlaylist(playlist("O melhor do dark ambient","Apple Music"),"dark ambient","br"))
        assertTrue(amsVerifiedSearchedStylePlaylist(playlist("Trap Stars Brasil","Apple Music: hip-hop/rap"),"trap","br"))
        assertTrue(amsVerifiedSearchedStylePlaylist(playlist("Drill de Nova York: essenciais","Apple Music: hip-hop/rap"),"drill","br"))
        assertTrue(amsVerifiedSearchedStylePlaylist(playlist("Post-Rock Essentials","Apple Music Indie"),"post-rock","br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(playlist("O melhor do rock","Apple Music: rock"),"progressive rock","br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(playlist("Trap Stars Brasil","Apple Music: hip-hop/rap"),"drill","br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(playlist("O melhor do dark ambient","Apple Music"),"drone","br"))
        assertTrue(amsStylePublicPlaylistCandidates("trap","us").isEmpty())
        assertTrue(amsStylePublicPlaylistCandidates("boom bap","br").isEmpty())
    }

    @Test fun searchedPlaylistRequiresEditorialTypeExactStyleAndAppleCredit() {
        val playlist = AppleMusicWebItem("pl.example123",AppleMusicWebKind.PLAYLIST,"br",
            "Post-Punk Essentials",artistName="Apple Music Alternative",playlistType="editorial")
        assertTrue(amsVerifiedSearchedStylePlaylist(playlist,"post-punk","br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(playlist.copy(playlistType="user-shared"),"post-punk","br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(playlist.copy(artistName="Apple Music fan"),"post-punk","br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(playlist.copy(title="Rock Essentials"),"post-punk","br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(playlist.copy(storefront="us"),"post-punk","br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(playlist,"hardcore punk","br"))
    }

    @Test fun exactAlbumMotionPrefersMatchingAspectAndRejectsForeignUrls() {
        val square = "https://mvod.itunes.apple.com/example/square.m3u8"
        val tall = "https://mvod.itunes.apple.com/example/tall.m3u8"
        val data = kotlinx.serialization.json.buildJsonObject {
            put("motionDetailSquare",kotlinx.serialization.json.buildJsonObject {
                put("video",kotlinx.serialization.json.JsonPrimitive(square))
            })
            put("motionDetailTall",kotlinx.serialization.json.buildJsonObject {
                put("video",kotlinx.serialization.json.JsonPrimitive(tall))
            })
            put("motionDetailRaw",kotlinx.serialization.json.buildJsonObject {
                put("url",kotlinx.serialization.json.JsonPrimitive("https://example.org/wrong.m3u8"))
            })
        }
        assertEquals(square to tall,appleMusicWebAlbumMotion(data,false))
        assertEquals(tall to square,appleMusicWebAlbumMotion(data,true))
        assertNull(appleMusicWebAlbumMotion(null,false))
    }

    @Test fun artistMotionAllowsOnlyKnownPublicAppleVisualHosts() {
        val url = "https://mvod.itunes.apple.com/itunes-assets/example/playlist.m3u8"
        assertEquals(url,com.music.aria.data.canvas.appleEditorialMotionUrl(url))
        val imageCdn = "https://is1-ssl.mzstatic.com/video/example.mp4"
        assertEquals(imageCdn,com.music.aria.data.canvas.appleEditorialMotionUrl(imageCdn))
        for (bad in listOf("https://example.org/movie.m3u8","https://mvod.itunes.apple.com.evil.org/movie.m3u8",
            "http://mvod.itunes.apple.com/movie.m3u8","https://mvod.itunes.apple.com/movie.m4a",
            "https://mvod.itunes.apple.com:8080/movie.m3u8","https://mvod.itunes.apple.com/movie.m3u8#fragment"))
            assertNull(com.music.aria.data.canvas.appleEditorialMotionUrl(bad))
    }

    @Test fun observedPortugueseLabelsAreRecognizedWithoutBroadParentAliases() {
        assertTrue(appleMusicWebGenreNameMatches("Fusão", "jazz fusion"))
        assertTrue(appleMusicWebGenreNameMatches("Bop", "bebop"))
        assertTrue(appleMusicWebGenreNameMatches("Jungle/Drum'n'bass", "drum and bass"))
        assertTrue(appleMusicWebGenreNameMatches("Era barroca", "baroque"))
        assertFalse(appleMusicWebGenreNameMatches("Metal", "death metal"))
        assertFalse(appleMusicWebGenreNameMatches("Death Metal/Black Metal", "death metal"))
        assertFalse(appleMusicWebGenreNameMatches("Alternativo", "alternative rock"))
    }

    @Test fun tallEditorialArtworkKeepsAspectAndRejectsSquareOrForeignArt() {
        val template = "https://is1-ssl.mzstatic.com/image/thumb/Music/a/{w}x{h}bb.jpg"
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/Music/a/800x1600bb.jpg",appleMusicWebTallHeroUrl(template,1000,2000))
        assertNull(appleMusicWebTallHeroUrl(template,1000,1000))
        assertNull(appleMusicWebTallHeroUrl(template.replace("is1-ssl.mzstatic.com","example.org"),1000,2000))
    }
    @Test fun exactTrackEvidenceDoesNotRequireCuratorOrPromoteParent() {
        val track = AppleMusicWebItem("1",AppleMusicWebKind.SONG,"br","Track",
            albumId="20",storeUrl="https://music.apple.com/br/album/title/20?i=1",
            genreNames=listOf("Jazz Fusion","Jazz"))
        val parent = track.copy(id="2",albumId="21",storeUrl="https://music.apple.com/br/album/title/21?i=2",
            genreNames=listOf("Jazz"))
        val foreign = track.copy(storefront="us")
        val wrongLink = track.copy(albumId="99")
        assertEquals(listOf("20"),amsStyleTrackAlbumIds(listOf(track,parent,foreign,track),"br","jazz fusion"))
        assertTrue(amsStyleTrackAlbumIds(listOf(track,wrongLink),"br","jazz fusion").isEmpty())
        assertTrue(amsStyleTrackAlbumIds(listOf(track),"br","metal").isEmpty())
        val album = AppleMusicWebItem("20",AppleMusicWebKind.ALBUM,"br","Album",artistName="Artist",
            storeUrl="https://music.apple.com/br/album/title/20")
        val shelf = requireNotNull(amsStyleTrackAlbumShelf(listOf("20"),"br",listOf(album,parent,album.copy(storefront="us"))))
        assertEquals("Álbuns do estilo",shelf.title)
        assertEquals(listOf(album.scopedId),shelf.items.map { it.browseId })
        assertNull(amsStyleTrackAlbumShelf(listOf("21"),"br",listOf(album)))
    }

    @Test fun styleCoverageCountsOnlyUniqueNativeIdentitiesInTheirSemanticRoles() {
        val album=com.music.aria.data.model.ShelfItem("Album","Artist",null,null,"apple_music_web:br:album:1")
        val artist=album.copy(title="Artist",browseId="apple_music_web:br:artist:2")
        val song=album.copy(title="Song",browseId="apple_music_web:br:song:3")
        val foreign=album.copy(browseId="apple_music_web:us:album:4")
        val wrong=album.copy(browseId="itunes:br:album:5")
        val role=com.music.aria.data.model.CatalogShelfRole.GENRE_RELEASES
        val shelves=listOf(
            com.music.aria.data.model.HomeShelf("Localized releases",listOf(album,artist,song,foreign,wrong),catalogRole=role),
            com.music.aria.data.model.HomeShelf("Lançamentos",listOf(album),catalogRole=role),
            com.music.aria.data.model.HomeShelf("Lançamentos",listOf(album.copy(browseId="apple_music_web:br:album:6")),
                catalogRole=com.music.aria.data.model.CatalogShelfRole.GENRE_STYLE_ALBUMS),
            com.music.aria.data.model.HomeShelf("Empty",listOf(foreign,wrong)),
        )
        val coverage=amsStyleCoverage(shelves,"br")
        assertEquals(setOf(album.browseId,"apple_music_web:br:album:6"),coverage.albums)
        assertEquals(setOf(album.browseId),coverage.releases)
        assertEquals(setOf(artist.browseId),coverage.artists)
        assertEquals(setOf(song.browseId),coverage.songs)
        assertEquals(3,coverage.sections)
        assertTrue(coverage.needsEnrichment)
    }

    @Test fun artistFollowupUsesCombinedCoverageWithoutClaimingPriorExactMembership() {
        val covered = AmsStyleCoverage(
            (1..12).map { "album:$it" }.toSet(),
            (1..12).map { "song:$it" }.toSet(),
            (1..8).map { "artist:$it" }.toSet(),
            (1..4).map { "album:$it" }.toSet(),
            5,
        )
        assertFalse(amsNeedsDirectArtistEnrichment(covered, 2, 0, true))
        assertTrue(amsNeedsDirectArtistEnrichment(covered.copy(releases=emptySet()), 2, 0, true))
        assertTrue(amsNeedsDirectArtistEnrichment(covered.copy(sections=4), 2, 0, true))
        assertFalse(amsNeedsDirectArtistEnrichment(covered.copy(releases=emptySet()), 0, 0, false))
        assertTrue(amsNeedsDirectArtistEnrichment(covered.copy(sections=4), 8, 4, true))
        assertFalse(amsNeedsDirectArtistEnrichment(covered, 8, 4, true))
    }

    @Test fun directBudgetCountsMergedReleaseHeadingsAndWithdrawsRedundantRails() {
        val album=com.music.aria.data.model.ShelfItem("Album","Artist",null,null,"apple_music_web:br:album:1")
        fun albums(range: IntRange)=range.map { album.copy(browseId="apple_music_web:br:album:$it") }
        fun songs(range: IntRange)=range.map { album.copy(browseId="apple_music_web:br:song:$it") }
        fun artists(range: IntRange)=range.map { album.copy(browseId="apple_music_web:br:artist:$it") }
        fun rail(title: String, items: List<com.music.aria.data.model.ShelfItem>,
            role: com.music.aria.data.model.CatalogShelfRole?=null)=
            com.music.aria.data.model.HomeShelf(title,items,catalogRole=role)
        val releases=com.music.aria.data.model.CatalogShelfRole.GENRE_RELEASES
        val raw=listOf(
            rail("Lançamentos",albums(1..4),releases),
            rail("Lançamentos",albums(5..6),releases),
            rail("Álbuns do estilo",albums(1..24)),
            rail("Músicas do estilo",songs(1..12)),
            rail("Artistas do estilo",artists(1..8)),
            rail("Músicas das playlists",songs(1..12)),
            rail("Essenciais dos artistas",albums(1..8)),
        )
        val normalized=amsNormalizeStyleRails(raw,emptySet())
        assertEquals(4,normalized.size)
        assertEquals(6,normalized.first().items.size)
        val coverage=amsStyleCoverage(normalized,"br")
        assertEquals(4,coverage.sections)
        assertEquals(6,coverage.releases.size)
        assertTrue(amsNeedsDirectArtistEnrichment(coverage,8,6,true))
        val withIndependent=raw+rail("Essenciais dos artistas",albums(25..28))
        val repaired=amsNormalizeStyleRails(withIndependent,emptySet())
        assertEquals(5,amsStyleCoverage(repaired,"br").sections)
        assertFalse(amsNeedsDirectArtistEnrichment(amsStyleCoverage(repaired,"br"),8,6,true))
        val withdrawn=amsNormalizeStyleRails(withIndependent,albums(25..28).mapNotNull { it.browseId }.toSet())
        assertEquals(4,amsStyleCoverage(withdrawn,"br").sections)
        assertEquals(repaired,amsNormalizeStyleRails(repaired,emptySet()))
    }

    @Test fun repeatedNativeModulesCannotFulfillDistinctSectionFloor() {
        val album=com.music.aria.data.model.ShelfItem("Album","Artist",null,null,"apple_music_web:br:album:1")
        val role=com.music.aria.data.model.CatalogShelfRole.GENRE_RELEASES
        val shelves=(1..5).map { n ->
            com.music.aria.data.model.HomeShelf("Room $n",listOf(album),catalogRole=role)
        }
        val coverage=amsStyleCoverage(shelves,"br")
        assertEquals(1,coverage.sections)
        assertEquals(1,coverage.releases.size)
        assertTrue(coverage.needsEnrichment)
    }

    @Test fun recentHydrationPrefersDatedExactLinkedTracksWithoutTreatingTheirDatesAsAlbumEvidence() {
        val today=java.time.LocalDate.parse("2026-12-01")
        fun track(n: Int)=AppleMusicWebItem(n.toString(),AppleMusicWebKind.SONG,"br","Track $n",
            artistName="Artist",albumId=(100+n).toString(),genreNames=listOf("Drone"),
            storeUrl="https://music.apple.com/br/album/album/${100+n}?i=$n")
        val rows=(1..32).map(::track)+listOf(track(30).copy(releaseDate="2026-11-25"),
            track(31).copy(releaseDate="2026-11-30"),track(32).copy(releaseDate="2026-11-26"))
        val ids=amsStyleRecentHydrationIds(rows,"br","drone",today,setOf("131"),
            setOf("apple_music_web:br:album:132"))
        assertEquals(25,ids.size)
        assertEquals("130",ids.first())
        assertFalse("131" in ids)
        assertFalse("132" in ids)
        assertNull(amsStyleRecentReleaseShelf(ids,"br",listOf(
            AppleMusicWebItem("130",AppleMusicWebKind.ALBUM,"br","Album")),today))
    }

    @Test fun exactSongArtistNominationsRequireVerifiedNativeLinksAndUnambiguousArtistIdentity() {
        val first=AppleMusicWebItem("1",AppleMusicWebKind.SONG,"br","Song",artistName="Artist",
            artistId="101",albumId="20",genreNames=listOf("Drone"),
            storeUrl="https://music.apple.com/br/album/album/20?i=1")
        val second=first.copy(id="2",artistId="102",storeUrl="https://music.apple.com/br/album/album/20?i=2")
        val broad=first.copy(id="3",artistId="103",genreNames=listOf("Ambient"),
            storeUrl="https://music.apple.com/br/album/album/20?i=3")
        val conflict=first.copy(artistId="104")
        assertEquals(listOf("101","102"),amsStyleExactSongArtistIds(listOf(first,second,broad),"br","drone"))
        assertEquals(listOf("102"),amsStyleExactSongArtistIds(listOf(first,second,conflict,broad),"br","drone"))
        assertTrue(amsStyleExactSongArtistIds(listOf(first.copy(artistName=null),first.copy(storefront="us")),"br","drone").isEmpty())
    }

    @Test fun undatedArtistReleaseHydrationOnlyNominatesUnambiguousNativeIds() {
        val undated=AppleMusicWebItem("20",AppleMusicWebKind.ALBUM,"br","Album",artistName="Artist")
        val rows=listOf(undated,undated.copy(id="21",releaseDate="2026-11-01"),
            undated.copy(id="22",storefront="us"),undated.copy(id="23"),
            undated.copy(id="23",title="Conflict"),undated.copy(id="24"),
            undated.copy(id="25"),undated.copy(id="25",releaseDate="2025-01-01"))
        assertEquals(listOf("20"),amsUndatedArtistReleaseHydrationIds(rows,"br",
            setOf("apple_music_web:br:album:24")))
        val today=java.time.LocalDate.parse("2026-12-07")
        assertNull(amsStyleRecentReleaseShelf(listOf("20"),"br",rows,today))
        val hydrated=undated.copy(releaseDate="2026-12-01")
        assertEquals(listOf(undated.scopedId),amsStyleRecentReleaseShelf(listOf("20"),"br",
            rows+hydrated,today)?.items?.map { it.browseId })
        assertNull(amsStyleRecentReleaseShelf(listOf("20"),"br",
            rows+hydrated.copy(title="Other"),today))
    }

    @Test fun recentArtistCursorBudgetVisitsDistinctArtistsBeforeSecondViews() {
        val singles=AppleMusicWebArtistShelf.SINGLES_AND_EPS
        val albums=AppleMusicWebArtistShelf.STUDIO_ALBUMS
        val requests=listOf(Triple("1",singles,"a"),Triple("1",albums,"b"),
            Triple("2",singles,"c"),Triple("2",albums,"d"),Triple("3",singles,"e"))
        assertEquals(listOf("a","c","e","b","d"),amsArtistReleaseContinuationOrder(requests+requests.first())
            .map { it.third })
    }


    @Test fun typedReleaseEvidenceSurvivesExactAlbumMembershipButConflictsDoNot() {
        val album=com.music.aria.data.model.ShelfItem("Album","Artist",null,null,"apple_music_web:br:album:20")
        val conflict=album.copy(browseId="apple_music_web:br:album:21")
        val metadata=com.music.aria.data.model.HomeShelf("Style",listOf(album,conflict),
            catalogRole=com.music.aria.data.model.CatalogShelfRole.GENRE_STYLE_ALBUMS)
        val releases=com.music.aria.data.model.HomeShelf("Localized release rail",
            listOf(album,conflict.copy(title="Contradiction")),
            catalogRole=com.music.aria.data.model.CatalogShelfRole.GENRE_RELEASES)
        val merged=amsMergeStyleMetadataShelf(metadata,listOf(releases),"br")
        assertEquals(listOf(album),merged.shelves.single {
            it.catalogRole==com.music.aria.data.model.CatalogShelfRole.GENRE_RELEASES
        }.items)
        assertEquals(1,amsStyleCoverage(merged.shelves,"br").albums.size)
        assertEquals(1,amsStyleCoverage(merged.shelves,"br").releases.size)
        assertEquals(setOf(conflict.browseId),merged.rejectedIds)
    }


    @Test fun broadRecentSearchRowsNominateOnlyNativeIdsAndCannotAuthorizeStyle() {
        val today=java.time.LocalDate.parse("2026-12-08")
        val album=AppleMusicWebItem("20",AppleMusicWebKind.ALBUM,"br","Album",artistName="Artist",
            genreNames=listOf("Metal"),releaseDate="2026-11-15")
        val song=AppleMusicWebItem("30",AppleMusicWebKind.SONG,"br","Track",artistName="Artist",
            albumId="21",genreNames=listOf("Metal"),releaseDate="2026-11-20",
            storeUrl="https://music.apple.com/br/album/album/21?i=30")
        val rows=listOf(album,album.copy(id="22",storefront="us"),album.copy(id="23",releaseDate="2024-01-01"),
            album.copy(id="24"),album.copy(id="25"))
        assertEquals(listOf("20","21"),amsRecentBroadAlbumNominations(rows,listOf(song),"br",today,
            setOf("apple_music_web:br:album:24"),setOf("25")))
        assertTrue(amsStyleAlbumLabelIds(rows,"br","death metal").isEmpty())
        val hydrated=album.copy(genreNames=listOf("Death Metal"))
        assertEquals(listOf("20"),amsStyleAlbumLabelIds(rows+hydrated,"br","death metal"))
        assertEquals(listOf(album.scopedId),amsStyleRecentReleaseShelf(listOf("20"),"br",rows+hydrated,today)?.items?.map { it.browseId })
    }


    @Test fun recentArtistNominationsPrioritizeVerifiedDatesAndNeverGuessCredits() {
        val today=java.time.LocalDate.parse("2026-12-08")
        val old=AppleMusicWebItem("20",AppleMusicWebKind.ALBUM,"br","Old",artistId="100",releaseDate="2001-01-01")
        val newer=old.copy(id="21",title="New",artistId="101",releaseDate="2026-11-01")
        val conflict=old.copy(id="22",artistId="102")
        val song=AppleMusicWebItem("30",AppleMusicWebKind.SONG,"br","Track",artistName="Artist",
            artistId="103",albumId="23",releaseDate="2026-12-01",
            storeUrl="https://music.apple.com/br/album/album/23?i=30")
        assertEquals(listOf("103","101","100"),amsRecentArtistNominations(
            listOf(old,newer,conflict,conflict.copy(artistId="104"),old.copy(id="24",storefront="us",artistId="105")),
            listOf(song,song.copy(id="31",artistId="106",albumId="999",
                storeUrl="https://music.apple.com/br/album/album/23?i=31")), "br",today))
        val pool=(1..36).map { n -> old.copy(id=(200+n).toString(),artistId=(300+n).toString()) }
        assertEquals(24,amsStylePlaylistArtistCandidates(pool,"br").size)
        assertEquals(36,amsStylePlaylistArtistCandidates(pool,"br",36).size)
    }


    @Test fun complementaryAlternativeRockPlaylistsRequireExactEditorialIdentity() {
        val christmas=AppleMusicWebItem("pl.0f28c7e423884554bb1e2e74e2145d30",
            AppleMusicWebKind.PLAYLIST,"br","Rock alternativo natalino",
            artistName="Apple Music Música de Natal",playlistType="editorial")
        assertTrue(amsVerifiedFreshnessPlaylist(christmas,"alternative rock","br"))
        assertFalse(amsVerifiedFreshnessPlaylist(christmas.copy(title="Natal"),"alternative rock","br"))
        assertFalse(amsVerifiedFreshnessPlaylist(christmas.copy(id="pl.different123"),"alternative rock","br"))
        assertFalse(amsVerifiedFreshnessPlaylist(christmas.copy(playlistType="user-shared"),"alternative rock","br"))
        assertFalse(amsVerifiedFreshnessPlaylist(christmas.copy(artistName="Other"),"alternative rock","br"))
        assertFalse(amsVerifiedFreshnessPlaylist(christmas.copy(storefront="us"),"alternative rock","br"))
        assertFalse(amsVerifiedFreshnessPlaylist(christmas,"rock","br"))
        val women=christmas.copy(id="pl.8b2ed13a411a46b38cb306362d2b4b7b",
            title="As minas do rock alternativo",artistName="Apple Music")
        assertTrue(amsVerifiedSearchedStylePlaylist(women,"alternative rock","br"))
        assertFalse(amsVerifiedSearchedStylePlaylist(women.copy(title="Música alternativa"),"alternative rock","br"))
        assertEquals(3,amsStyleFreshnessPlaylistCandidates("alternative rock","br").size)
        assertTrue(amsStyleFreshnessPlaylistCandidates("alternative rock","us").isEmpty())
        assertTrue(amsStyleFreshnessPlaylistCandidates("death metal","br").isEmpty())
    }

}
