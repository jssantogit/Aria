package com.music.aria.data.catalog.provider.spotify

import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SpotifyCatalogSearchAdapterTest {
    private fun row(kind:String,id:String,video:Boolean=false)=buildJsonObject {
        putJsonObject("item"){putJsonObject("data"){
            put("uri","spotify:$kind:$id");put("name","Same displayed title")
            if(video)put("mediaType","VIDEO")
        }}
    }
    private fun answer(tracks:List<JsonObject>,albums:List<JsonObject>,trackTotal:Int,albumTotal:Int)=buildJsonObject {
        putJsonObject("data"){putJsonObject("searchV2"){
            putJsonObject("tracksV2"){put("totalCount",trackTotal);put("items",JsonArray(tracks))}
            putJsonObject("albumsV2"){put("totalCount",albumTotal);put("items",JsonArray(albums))}
        }}
    }
    @Test fun nativeKindsRetainIndependentPhysicalOffsetsAndDoNotClaimCountry()=runBlocking {
        val first=answer(listOf(row("track","a".repeat(22)),row("track","b".repeat(22),true)),
            listOf(row("album","c".repeat(22))),3,4)
        val second=answer(listOf(row("track","d".repeat(22))),emptyList(),3,4)
        val called=mutableListOf<Query>()
        val adapter=SpotifyCatalogSearchAdapter { q ->
            called+=q
            Outcome.Ready(decode(q,if(q.offset==0)first else second))
        }
        val track=CatalogSearchRequest(CatalogSearchKind.TRACK,"Example",limit=2)
        val album=track.copy(kind=CatalogSearchKind.ALBUM)
        val t=(adapter.search(track) as ProviderCallResult.Success).value
        val a=(adapter.search(album) as ProviderCallResult.Success).value
        assertEquals("2",t.continuation!!.token)
        assertEquals("1",a.continuation!!.token)
        assertEquals(1,t.items.size);assertEquals(1,a.items.size)
        assertNull(t.storefront);assertNull(t.items.single().identity.storefront)
        assertFalse(t.items.single().hasAudioPreview)
        assertEquals(BuiltInProviderKeys.SPOTIFY,t.items.single().identity.provider)
        val invalid=album.copy(page=2,continuation=t.continuation)
        assertTrue(adapter.search(invalid) is ProviderCallResult.Failed)
        val next=(adapter.search(track.copy(page=2,continuation=t.continuation)) as ProviderCallResult.Success).value
        assertEquals("d".repeat(22),next.items.single().identity.nativeId)
        assertFalse(next.hasMore);assertEquals(listOf(0,0,2),called.map{it.offset})
    }
    @Test fun actualTypedSourceCreditsAndCodesSurviveWithoutInventedFallback()=runBlocking {
        val artist="a".repeat(22);val album="b".repeat(22);val track="c".repeat(22)
        fun record(conflict:Boolean)=buildJsonObject{
            putJsonObject("item"){putJsonObject("data"){
                put("uri","spotify:track:$track");put("name","Record")
                putJsonObject("artists"){putJsonArray("items"){add(buildJsonObject{
                    put("uri","spotify:artist:$artist");put("id",if(conflict)"d".repeat(22)else artist)
                    putJsonObject("profile"){put("name","Artist")}
                })}}
                putJsonObject("albumOfTrack"){put("uri","spotify:album:$album")}
                put("isrc","US-ABC-24-12345")
                putJsonObject("externalIds"){put("isrc",if(conflict)"USABC2412346"else "USABC2412345")}
            }}
        }
        suspend fun parsed(conflict:Boolean):CatalogSearchItem {
            val adapter=SpotifyCatalogSearchAdapter{q->Outcome.Ready(decode(q,answer(listOf(record(conflict)),emptyList(),1,0)))}
            return (adapter.search(CatalogSearchRequest(CatalogSearchKind.TRACK,"Record")) as ProviderCallResult.Success).value.items.single()
        }
        val valid=parsed(false)
        assertEquals(artist,valid.artistNativeId);assertEquals(album,valid.albumNativeId)
        assertEquals("USABC2412345",valid.recordingIsrc)
        val conflict=parsed(true)
        assertNull(conflict.artistNativeId);assertNull(conflict.recordingIsrc)
        assertEquals(album,conflict.albumNativeId)
    }
    @Test fun unreturnedBucketIsNotAnEmptyConfirmedCatalog()=runBlocking {
        val raw=answer(emptyList(),listOf(row("album","c".repeat(22))),0,1)
        val adapter=SpotifyCatalogSearchAdapter{q->Outcome.Ready(decode(q,raw))}
        val request=CatalogSearchRequest(CatalogSearchKind.ARTIST,"Example")
        assertTrue(adapter.search(request) is ProviderCallResult.Failed)
    }
}
