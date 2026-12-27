package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import com.music.aria.data.model.*
import com.music.aria.ui.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Read only admitted catalog metadata, then exercise the production room
 * projection and compositor. No audio, videos or user account requests. */
class AriaEditorialProjectionLiveTest {
    private fun <T> data(result:ProviderCallResult<AppleMusicWebEditorialResult<T>>):T? =
        when(val outcome=(result as? ProviderCallResult.Success)?.value?.outcome){
            is AppleMusicWebOutcome.Complete->outcome.value
            is AppleMusicWebOutcome.Partial->outcome.value
            else->null
        }
    @Test fun admittedAudioRoomsReachNeutralTypedShelves():Unit=runBlocking {
        assumeTrue(System.getenv("ARIA_EDITORIAL_PROJECTION_LIVE")=="1")
        val key=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps=setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(key,true,0))}))
        val source=AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport { gate })
        val roomCalls=mutableMapOf<String,Int>()
        val transport=AppleMusicWebTransport { cap,path,args ->
            if(path.contains("/rooms/")&&path.endsWith("/contents"))roomCalls[path]=(roomCalls[path]?:0)+1
            source.get(cap,path,args)
        }
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(transport),gate)
        val native=AppleMusicWebNativeCatalogSession({gate}){owner->AppleMusicWebEditorialGateway(AppleMusicWebCatalog(transport),owner)}
        var mixedCount=0;var mixedCards=0
        val output=mutableMapOf<String,Set<String>>()
        for(tag in listOf("k-pop","rock","metal")){
            val landing=withTimeout(180000){data(gateway.curatedGenreLanding(tag,"br",true))}
                ?:error("No curator landing: "+tag)
            val shelves=mutableListOf<HomeShelf>()
            for(room in landing.curator.rooms){
                if(amsCuratorSpatialRoom(room)){
                    val path="/v1/editorial/br/rooms/${room.id}/contents"
                    val before=roomCalls[path]?:0
                    val allowed=setOf(AppleMusicWebKind.ALBUM,AppleMusicWebKind.PLAYLIST)
                    val page=withTimeout(90000){data(gateway.mixedRoomContents(room,allowed,limit=20))}?:continue
                    assertEquals(1,(roomCalls[path]?:0)-before)
                    assertTrue(page.items.all{it.kind in allowed&&it.storefront=="br"&&!it.playable})
                    val shelf=projectAmsCuratorSpatialRoom(landing.curator.identity,tag,page)
                    mixedCount++;mixedCards+=shelf?.items?.size?:0
                    shelf?.let(shelves::add)
                    println("ARIA_EDITORIAL_PROJECTION|genre=$tag|mixed_spatial|albums=${page.items.count{it.kind==AppleMusicWebKind.ALBUM}}|playlists=${page.items.count{it.kind==AppleMusicWebKind.PLAYLIST}}|admitted=${shelf?.items?.size?:0}|source_requests=1|next=${page.nextCursor!=null}")
                    page.nextCursor?.let{cursor->
                        val request=AmsEditorialRequest.MixedRoom(AppleMusicWebRoomContinuation(room,cursor),landing.curator.identity,tag)
                        val next=withTimeout(90000){native.nextEditorial(request)}
                        assertTrue("spatial continuation: "+tag,next is ProviderCallResult.Success)
                        val result=(next as ProviderCallResult.Success).value
                        val output=when(result){is AppleMusicWebOutcome.Complete->result.value;is AppleMusicWebOutcome.Partial->result.value;else->error("spatial continuation unavailable")}
                        assertTrue(output.shelves.all{it.catalogRole==CatalogShelfRole.GENRE_SPATIAL_COLLECTIONS&&it.items.all{card->card.videoId==null}})
                        println("ARIA_EDITORIAL_PROJECTION|genre=$tag|mixed_continuation=${output.shelves.sumOf{it.items.size}}|pending=${output.pending.size}")
                    }
                    continue
                }
                val spec=amsCuratorExtraShelf(room)?:continue
                val page=withTimeout(90000){data(gateway.roomContents(room,spec.kind,limit=20))}
                    ?:continue
                assertTrue(page.items.all{it.kind==spec.kind&&it.storefront=="br"&&!it.playable})
                val projected=projectAmsCuratorExtraRoom(landing.curator.identity,tag,page)
                val n=projected?.items?.size?:0
                println("ARIA_EDITORIAL_PROJECTION|genre=$tag|room=${room.title}|kind=${spec.kind}|source=${page.items.size}|admitted=$n|next=${page.nextCursor!=null}")
                projected?.let(shelves::add)
                if(spec.kind==AppleMusicWebKind.STATION && projected!=null){
                    assertTrue(projected.items.all{it.videoId==null&&it.browseId?.startsWith("apple_music_web:br:station:")==true&&
                        com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(it.appleStoreUrl,it.browseId)!=null})
                    val continued=amsGenreWithPlaylistContinuation(emptyList(),AmsEditorialPaging(additionalByHeading=mapOf(spec.heading to projected.items)))
                    assertEquals(projected.items,continued.single().items)
                }
            }
            val display=ariaPagedGenreShelves(shelves,emptyList())
            assertTrue(display.all{it.items.size<=20})
            assertFalse(display.any{it.title in setOf("Vídeos","Clipes","Outros lançamentos")})
            output[tag]=display.map{it.title}.toSet()
            println("ARIA_EDITORIAL_PROJECTION|genre=$tag|display=${display.joinToString(","){it.title+":"+it.items.size}}")
        }
        assertTrue("No real mixed spatial room observed",mixedCount>0&&mixedCards>0)
        assertTrue("K-pop essentials and playlists lost",output.getValue("k-pop").containsAll(setOf("Essenciais","Playlists","Faixas")))
        for(tag in listOf("rock","metal"))
            assertTrue("$tag stations/upcoming/live lost",output.getValue(tag).containsAll(setOf("Estações","Em breve","Ao vivo")))
    }
}
