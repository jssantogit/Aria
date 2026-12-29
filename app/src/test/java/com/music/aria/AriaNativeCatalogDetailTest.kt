package com.music.aria

import com.music.aria.data.catalog.provider.spotify.*
import com.music.aria.data.catalog.provider.youtubemusic.*
import com.music.aria.data.model.*
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AriaNativeCatalogDetailTest {
    private fun policy(provider:ProviderKey,enabled:Boolean)=ProviderCapabilityPolicy(
        listOf(ProviderDescriptor(provider,setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY),ProviderReadiness.READY)),
        mapOf(ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(ProviderChoice(provider,enabled,0))))
    @Test fun spotifyCollectionRetainsRepeatedRecordingsAcrossIndependentSourcePositions()=runBlocking {
        val key=Key(Kind.PLAYLIST,"p".repeat(22))
        val track=Key(Kind.TRACK,"t".repeat(22))
        val route=AriaNativeDetailRoute.parse(key.uri)!!
        val gate=ProviderPolicyGate(policy(BuiltInProviderKeys.SPOTIFY,true))
        val source=SpotifyAriaDetailSource{q->
            val entries=if(q.offset==0)listOf(Entry(track,"Same recording",position=1),Entry(track,"Same recording",position=2))
                else listOf(Entry(track,"Same recording",position=3))
            Outcome.Ready(Page(subject=Entry(key,"Collection"),groups=mapOf(Section.MEMBERS to entries),
                next=if(q.offset==0)q.copy(offset=2)else null,raw=entries.size,total=3,request=q))
        }
        val reader=AriaNativeDetailReader({gate},listOf(source))
        val card=ShelfItem("Collection","",null,null,key.uri)
        assertEquals(ProviderCallResult.Denied,reader.open(card){false})
        val a=(reader.open(card){it==card} as ProviderCallResult.Success).value
        assertEquals(route,a.route);assertEquals(BrowseType.PLAYLIST,a.page.type)
        assertEquals(listOf("1","2"),a.tracks.map{it.sourcePosition})
        assertEquals(emptyList<Song>(),(a.page.songs as UiState.Success).data)
        val b=(reader.loadMore(a,"tracks") as ProviderCallResult.Success).value
        assertEquals(listOf("1","2","3"),b.tracks.map{it.sourcePosition})
        assertEquals(1,b.tracks.map{it.key}.distinct().size)
        assertTrue(b.tracks.none{it.hasAudioPreview})
        assertTrue(b.continuations.isEmpty())
        gate.replace(policy(BuiltInProviderKeys.SPOTIFY,false))
        assertEquals(ProviderCallResult.Denied,reader.loadMore(a,"tracks"))
        assertNull(AriaNativeDetailRoute.parse("spotify:episode:"+"e".repeat(22)))
    }

    @Test fun verifiedRootArtworkFillsOnlyMissingNativeDetail()=runBlocking{
        val key=Key(Kind.ARTIST,"a".repeat(22))
        val gate=ProviderPolicyGate(policy(BuiltInProviderKeys.SPOTIFY,true))
        var nativeArt:String?=null
        val route=AriaNativeDetailRoute.parse(key.uri)!!
        val source=object:AriaNativeDetailSource{
            override val provider=BuiltInProviderKeys.SPOTIFY
            override suspend fun first(route:AriaNativeDetailRoute)=ProviderCallResult.Success(
                AriaNativeDetailSnapshot(route,DetailPage(browseId=route.key,title="Artist",subtitle="",
                    thumbnailUrl=nativeArt,songs=UiState.Success(emptyList()),type=BrowseType.ARTIST),emptyList()))
            override suspend fun next(cursor:AriaNativeDetailCursor):ProviderCallResult<AriaNativeDetailChunk> = ProviderCallResult.Denied
        }
        val reader=AriaNativeDetailReader({gate},listOf(source))
        val card=ShelfItem("Artist","","https://i.scdn.co/image/confirmed",null,route.key)
        assertNull((reader.open(card){true} as ProviderCallResult.Success).value.page.thumbnailUrl)
        val verified=(reader.open(card,allowVerifiedCardArtwork=true){true} as ProviderCallResult.Success).value
        assertEquals(card.thumbnailUrl,verified.page.thumbnailUrl)
        assertSame(verified,reader.visible())
        nativeArt="https://i.scdn.co/image/native"
        assertEquals(nativeArt,(reader.open(card,allowVerifiedCardArtwork=true){true} as ProviderCallResult.Success).value.page.thumbnailUrl)
        assertEquals(ProviderCallResult.Denied,reader.open(card,allowVerifiedCardArtwork=true){false})
    }

    private fun ytmRow(id:String,type:String)=
        """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},
           "overlay":{"musicItemThumbnailOverlayRenderer":{"content":{"musicPlayButtonRenderer":{"playNavigationEndpoint":
           {"watchEndpoint":{"videoId":"$id","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"$type"}}}}}}}},
           "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Track"}]}}},
           {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"}]}}}]}}"""
    @Test fun ytmCollectionParserPreservesPhysicalOccurrencesAndExcludesVideo() {
        val audio=ytmRow("song1","MUSIC_VIDEO_TYPE_ATV")
        val video=ytmRow("video1","MUSIC_VIDEO_TYPE_OMV")
        val json="""{"continuationContents":{"musicPlaylistShelfContinuation":{"contents":[$audio,$video,$audio,{"continuationItemRenderer":{}}]}}}"""
        val page=YouTubeMusicParser.parseCollectionContinuationPage(json,YouTubeMusicMarket.BRAZIL,2)
        assertEquals(3,page.rawPositionCount)
        assertEquals(1,page.filteredVideoCount)
        assertEquals(listOf("song1","song1"),page.items.map{it.id})
        assertEquals(listOf(1,3),page.items.map{it.sourcePosition})
    }

    @Test fun cursorsCannotCrossRoutesOrReplayOldPhysicalPositions() {
        val route=AriaNativeDetailRoute.parse("youtube_music:br:playlist:PL1234")!!
        val foreign=AriaNativeDetailRoute.parse("youtube_music:br:playlist:PL5678")!!
        val cursor=AriaNativeDetailCursor(route,"tracks",2,"next",2)
        val page=DetailPage(browseId=route.key,title="Playlist",subtitle="",thumbnailUrl=null,
            songs=UiState.Success(emptyList()),type=BrowseType.PLAYLIST)
        val before=AriaNativeDetailSnapshot(route,page,emptyList(),mapOf("tracks" to cursor),2)
        assertNull(appendAriaNativeDetail(before,cursor,AriaNativeDetailChunk(foreign,rawPositions=3)))
        val old=com.music.aria.ui.screens.NativeMetadataTrack("youtube_music:br:song:a1","Track",null,null,null,sourcePosition="2")
        assertNull(appendAriaNativeDetail(before,cursor,AriaNativeDetailChunk(route,listOf(old),rawPositions=3)))
    }

    @Test fun playerEntityLinksRequireExactKindSourceAndMarket(){
        val artist="apple_music_web:br:artist:123"
        val album="apple_music_web:br:album:456"
        val track="apple_music_web:br:song:789"
        assertEquals(artist,linkedCatalogEntity(artist,BrowseType.ARTIST,track))
        assertEquals(album,linkedCatalogEntity(album,BrowseType.ALBUM,track))
        assertNull(linkedCatalogEntity(artist,BrowseType.ALBUM,track))
        assertNull(linkedCatalogEntity(album,BrowseType.ALBUM,"apple_music_web:us:song:789"))
        assertNull(linkedCatalogEntity(album,BrowseType.ALBUM,"itunes:br:track:789"))
        assertNull(linkedCatalogEntity("Artist name",BrowseType.ARTIST,null))
        val spotify="spotify:artist:"+"a".repeat(22)
        assertEquals(spotify,linkedCatalogEntity(spotify,BrowseType.ARTIST,"spotify:track:"+"b".repeat(22)))
        val ytm="youtube_music:br:album:MPREb_proof"
        assertEquals(ytm,linkedCatalogEntity(ytm,BrowseType.ALBUM,null))
        assertNull(linkedCatalogEntity(ytm,BrowseType.ARTIST,null))
    }
}
