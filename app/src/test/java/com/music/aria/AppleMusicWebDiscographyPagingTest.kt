package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebCatalog
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebArtistShelf
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebProtocolException
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebTransport
import com.music.aria.data.providers.ProviderCapability
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AppleMusicWebDiscographyPagingTest {
    @Test fun artistDiscographyUsesAppleNextOffsetNotArithmetic() = runBlocking {
        val requests = mutableListOf<Pair<String, Map<String, String>>>()
        val source = AppleMusicWebTransport { _, path, args ->
            requests += path to args
            if ("offset" in args) {
                """{"data":[{"id":"33","type":"albums","attributes":{"name":"Final album"}}]}"""
            } else {
                """{"data":[{"id":"31","type":"albums","attributes":{"name":"First album"}}],
                   "next":"/v1/catalog/br/artists/42/albums?offset=7&limit=1"}"""
            }
        }
        val page = AppleMusicWebCatalog(source).artistCollection(
            "42", "br", AppleMusicWebArtistShelf.ALL_ALBUMS, page = 2, limit = 1,
        )
        assertEquals(listOf("33"), page.items.map { it.id })
        assertEquals("7", requests.last().second["offset"])
        assertEquals("/v1/catalog/br/artists/42/albums", requests.first().first)
        assertEquals("apple_music_web:br:album:33", page.items.single().scopedId)
    }

    @Test fun continuationDoesNotReplayFirstArtistPageAndRejectsForeignCursor(): Unit = runBlocking {
        val requests = mutableListOf<Map<String,String>>()
        val path = "/v1/catalog/br/artists/42/view/full-albums"
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { _,actual,args ->
            assertEquals(path,actual)
            requests += args
            """{"data":[{"id":"33","type":"albums","attributes":{"name":"Final album"}}]}"""
        })
        val page = catalog.artistCollection("42","br",AppleMusicWebArtistShelf.STUDIO_ALBUMS,
            continuation="$path?offset=7&limit=24")
        assertEquals("7",requests.single()["offset"])
        assertFalse(page.hasMore)
        assertNull(page.nextCursor)
        try {
            catalog.artistCollection("42","br",AppleMusicWebArtistShelf.STUDIO_ALBUMS,
                continuation="/v1/catalog/br/artists/43/view/full-albums?offset=7")
            fail("Foreign cursor accepted")
        } catch (_: AppleMusicWebProtocolException) { }
        assertEquals(1,requests.size)
    }

    @Test fun artistDetailFetchesNativeFullAlbumsWhenEmbeddedPreviewHasNoCursor() = runBlocking {
        val requests=mutableListOf<Pair<String,Map<String,String>>>()
        val root="/v1/catalog/br/artists/42"
        val catalog=AppleMusicWebCatalog(AppleMusicWebTransport { _,path,args->
            requests+=path to args
            when(path){
                root->"""{"data":[{"id":"42","type":"artists","attributes":{"name":"Group"},"views":{"full-albums":{"data":[{"id":"31","type":"albums","attributes":{"name":"Preview"}}]}}}]}"""
                "$root/view/full-albums"->"""{"data":[{"id":"31","type":"albums","attributes":{"name":"First"}},{"id":"32","type":"albums","attributes":{"name":"Second"}}],"next":"$root/view/full-albums?offset=7&limit=20"}"""
                else->error("unexpected path")
            }
        })
        val artist=catalog.artist("42","br")
        assertEquals(listOf("31","32"),artist.albums.map{it.id})
        assertEquals("$root/view/full-albums?offset=7&limit=20",artist.nextCursors[AppleMusicWebArtistShelf.STUDIO_ALBUMS])
        assertEquals("20",requests.last().second["limit"])
    }

    @Test fun recoveredArtistLinkagePreservesExactContinuation() = runBlocking {
        val root="/v1/catalog/br/artists/42"
        val catalog=AppleMusicWebCatalog(AppleMusicWebTransport { _,path,_->
            if(path==root) """{"data":[{"id":"42","type":"artists","attributes":{"name":"Group"},"views":{"full-albums":{"data":[{"id":"31","type":"albums"}],"next":"$root/view/full-albums?offset=7"}}}]}"""
            else """{"data":[{"id":"31","type":"albums","attributes":{"name":"Recovered"}}],"next":"$root/view/full-albums?offset=7"}"""
        })
        val artist=catalog.artist("42","br",editorialOnly=true)
        assertEquals(listOf("31"),artist.albums.map{it.id})
        assertEquals("$root/view/full-albums?offset=7",artist.nextCursors[AppleMusicWebArtistShelf.STUDIO_ALBUMS])
    }

    @Test fun artistSimilarArtistsRetainAndAdvanceNativeCursor() = runBlocking {
        val root="/v1/catalog/br/artists/42"
        val catalog=AppleMusicWebCatalog(AppleMusicWebTransport { _,path,args->
            when{
                path==root->"""{"data":[{"id":"42","type":"artists","attributes":{"name":"Group"},"views":{"similar-artists":{"data":[{"id":"31","type":"artists","attributes":{"name":"First"}}],"next":"$root/view/similar-artists?offset=7&limit=20"}}}]}"""
                path=="$root/view/similar-artists"&&args["offset"]=="7"->"""{"data":[{"id":"32","type":"artists","attributes":{"name":"Second"}}]}"""
                else->error("unexpected request")
            }
        })
        val artist=catalog.artist("42","br")
        val cursor=artist.nextCursors[AppleMusicWebArtistShelf.SIMILAR_ARTISTS]
        assertNotNull(cursor)
        val next=catalog.artistCollection("42","br",AppleMusicWebArtistShelf.SIMILAR_ARTISTS,continuation=cursor)
        assertEquals(listOf("32"),next.items.map{it.id})
        assertFalse(next.hasMore)
    }

    @Test fun albumTracksFollowOnlyItsOwnRelationshipCursor() = runBlocking {
        val requests = mutableListOf<String>()
        val transport = AppleMusicWebTransport { capability, path, args ->
            assertEquals(ProviderCapability.EDITORIAL_DISCOGRAPHY, capability)
            requests += path
            if (path.endsWith("/relationships/tracks")) {
                assertEquals("9", args["offset"])
                """{"data":[{"id":"5","type":"songs","attributes":{"name":"Second track"}}]}"""
            } else {
                """{"data":[{"id":"10","type":"albums","attributes":{"name":"Album"},
                "relationships":{"tracks":{"data":[
                     {"id":"4","type":"songs","attributes":{"name":"First track"}}
                ],"next":"/v1/catalog/br/albums/10/relationships/tracks?offset=9"}}}]}"""
            }
        }
        val album = AppleMusicWebCatalog(transport).album("10", "br")
        assertEquals(listOf("4", "5"), album.tracks.map { it.id })
        assertEquals(2, requests.size)
    }

    @Test fun albumRejectsCrossAlbumTrackCursor() = runBlocking {
        val transport = AppleMusicWebTransport { _, _, _ ->
            """{"data":[{"id":"10","type":"albums","attributes":{"name":"Album"},
              "relationships":{"tracks":{"data":[],
              "next":"/v1/catalog/br/albums/11/relationships/tracks?offset=9"}}}]}"""
        }
        try {
            AppleMusicWebCatalog(transport).album("10", "br")
            fail("Cannot follow a relationship for a different album")
        } catch (_: AppleMusicWebProtocolException) { }
    }

    @Test fun unsupportedArtistShelfCannotUseHiddenFallback() = runBlocking {
        val transport = AppleMusicWebTransport { _, _, _ -> fail("No transport expected"); "{}" }
        try {
            AppleMusicWebCatalog(transport).artistCollection(
                "42", "br", AppleMusicWebArtistShelf.ALL_ALBUMS, page = 0, limit = 50,
            )
            fail("Invalid page")
        } catch (_: IllegalArgumentException) { }
    }
}
