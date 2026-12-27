package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import com.music.aria.ui.screens.appleMusicWebVerifiedStoreUrl
import com.music.aria.ui.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import java.text.Normalizer
import java.util.Locale
import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import org.junit.Test

/** Read-only inventory of the current BR Home grouping. No user/account,
 * playback, audio files or video-room requests. Do not infer future rooms. */
class AriaHomeEditorialInventoryLiveTest {
    private fun fold(s:String)=Normalizer.normalize(s,Normalizer.Form.NFKD)
        .replace(Regex("\\p{M}+"),"").lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+")," ").trim()
    private fun JsonObject.obj(k:String)=get(k) as? JsonObject
    private fun JsonObject.rows(k:String)=(get(k) as? JsonArray).orEmpty().mapNotNull{it as? JsonObject}
    private fun JsonObject.str(k:String)=(get(k) as? JsonPrimitive)?.contentOrNull
    private fun <T> data(r:ProviderCallResult<AppleMusicWebEditorialResult<T>>):T?=when(val out=(r as? ProviderCallResult.Success)?.value?.outcome){
        is AppleMusicWebOutcome.Complete->out.value
        is AppleMusicWebOutcome.Partial->out.value
        else->null
    }
    @Test fun observeCurrentAudioHomeRoomsAndContinuations():Unit=runBlocking {
        assumeTrue(System.getenv("ARIA_HOME_INVENTORY_LIVE")=="1")
        val key=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps=setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH,ProviderCapability.CHART_MOST_PLAYED)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(key,true,0))}))
        val source=AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{gate})
        var grouping:JsonObject?=null
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport{cap,path,args->
            val raw=source.get(cap,path,args)
            if(path=="/v1/editorial/br/groupings")grouping=Json.parseToJsonElement(raw) as? JsonObject
            raw
        }),gate)
        val first=data(gateway.browseRooms("br"))?:error("Home grouping unavailable")
        val root=requireNotNull(grouping).rows("data").single()
        val tabs=root.obj("relationships")?.obj("tabs")?.rows("data").orEmpty()
        val all=mutableListOf<AppleMusicWebRoomRef>()
        for((i,tab) in tabs.withIndex()){
            val children=tab.obj("relationships")?.obj("children")?.rows("data").orEmpty()
            val tabRooms=mutableListOf<AppleMusicWebRoomRef>()
            for(child in children){
                val attr=child.obj("attributes")?:continue
                val title=attr.str("name")?:attr.str("title")?:continue
                for(link in child.obj("relationships")?.obj("room")?.rows("data").orEmpty()){
                    val id=link.str("id")?.takeIf{it.matches(Regex("[0-9]{1,12}"))}?:continue
                    if(link.str("type")?.let{it!="rooms"}==true)continue
                    tabRooms+=AppleMusicWebRoomRef("br",null,id,title)
                }
            }
            all+=tabRooms
            println("ARIA_HOME_INVENTORY tab=$i tab_id=${tab.str("id").orEmpty()} room_count=${tabRooms.size} unique=${tabRooms.distinctBy{it.id}.size}")
            tabRooms.distinct().forEach{r->println("ARIA_HOME_INVENTORY tab=$i room_id=${r.id} label=${r.title.replace('\n',' ')}")}
        }
        assertTrue(tabs.isNotEmpty())
        assertTrue(first.all{room->all.any{it.id==room.id&&it.title==room.title}})
        val known=AppleMusicWebHomeShelf.entries.filter{it !in setOf(AppleMusicWebHomeShelf.DJ_MIXES,AppleMusicWebHomeShelf.RADIO_LIVE,AppleMusicWebHomeShelf.RADIO_CATALOG)}.mapNotNull{kind->resolveAppleMusicWebHomeRoom(first,"br",kind)?.let{Triple(kind.name,it,setOf(kind.kind))}}
        val year=java.time.LocalDate.now().year
        val candidates=linkedMapOf(
            "focus" to (setOf("Stay Focused","Mantenha a concentração","Keep Focused") to setOf(AppleMusicWebKind.PLAYLIST)),
            "dj_mixes" to (setOf("Latest DJ Mixes","DJ mixes mais recentes","New DJ Mixes") to setOf(AppleMusicWebKind.ALBUM)),
            "radio_stations" to (setOf("Listen to Live Radio Now","Ouça rádio ao vivo agora","Listen to Live Radio") to setOf(AppleMusicWebKind.STATION)),
            "radio_episodes" to (setOf("New Radio Episodes","Novos episódios de rádio") to setOf(AppleMusicWebKind.STATION)),
            "editorial_choice" to (setOf("Só se ouve…","Só se ouve","Only on Apple Music","Somente no Apple Music") to setOf(AppleMusicWebKind.ALBUM,AppleMusicWebKind.PLAYLIST)),
            "summer" to (setOf("Sons do verão","Summer Sounds") to setOf(AppleMusicWebKind.ALBUM,AppleMusicWebKind.SONG,AppleMusicWebKind.PLAYLIST)),
            "year_review" to (setOf("As músicas mais ouvidas de $year","Most Played Songs of $year","Most Listened to Songs of $year") to setOf(AppleMusicWebKind.ALBUM,AppleMusicWebKind.SONG,AppleMusicWebKind.PLAYLIST))
        )
        val choices=candidates.flatMap{(tag,spec)->
            val labels=spec.first.map(::fold).toSet()
            all.filter{fold(it.title) in labels}.distinctBy{it.id}.map{Triple(tag,it,spec.second)}
        }
        val used=hashSetOf<String>()
        val baseline=hashSetOf<String>()
        for((role,room,kinds) in known+choices){
            if(!used.add(room.id))continue
            val start=System.nanoTime()
            val page=withTimeout(90000){data(gateway.mixedRoomContents(room,kinds,20))}?:continue
            assertTrue(page.items.all{it.kind in kinds&&it.storefront=="br"&&!it.playable})
            val valid=page.items.filter{appleMusicWebVerifiedStoreUrl(it)!=null}.distinctBy{it.scopedId}
            val unique=valid.map{it.scopedId}.count{it !in baseline}
            if(role in known.map{it.first})baseline+=valid.map{it.scopedId}
            println("ARIA_HOME_INVENTORY role=$role room=${room.id} source=${page.sourceRows} typed=${page.items.size} types=${page.items.groupingBy{it.kind.name}.eachCount()} action=${valid.size} artwork=${valid.count{appleMusicWebArtworkUrl(it.artworkUrl)!=null}} new_vs_base=$unique cursor=${page.nextCursor!=null} unresolved=${page.unresolvedReferences} ms=${(System.nanoTime()-start)/1_000_000}")
            page.nextCursor?.let{cursor->
                if(role in choices.map{it.first}){
                    val next=withTimeout(90000){data(gateway.mixedRoomContents(room,kinds,20,cursor))}
                    if(next!=null){
                        assertTrue(next.nextCursor!=cursor)
                        val new=next.items.filter{appleMusicWebVerifiedStoreUrl(it)!=null}.map{it.scopedId}.distinct().count{it !in valid.map{row->row.scopedId}.toSet()}
                        println("ARIA_HOME_INVENTORY role=$role room=${room.id} continuation_new=$new continuation_next=${next.nextCursor!=null}")
                    }
                }
            }
        }
        assertTrue("baseline source must have verified audio metadata",baseline.isNotEmpty())
        val chartNative=AppleMusicWebNativeCatalogSession({gate}){owner->AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{owner})),owner)}
        val result=withTimeout(180000){chartNative.countryChart("br",true)}
        val chart=((result as? ProviderCallResult.Success)?.value as? AmsCountryChartResult.Albums)?.chart
        val preview=projectAmsBrazilHomeAlbumChart(chart)
        val ranks=chart?.albums.orEmpty().map{it.position}
        println("ARIA_HOME_INVENTORY br_album_chart source_rows=${chart?.sourceRowCount} admitted=${ranks.size} preview=${preview?.items?.size?:0} order=${ranks.zipWithNext().all{(a,b)->a<b}}")
        assertNotNull("BR album chart not verified",preview)
        assertTrue(ranks.zipWithNext().all{(a,b)->a<b})
        println("ARIA_HOME_INVENTORY total_tabs=${tabs.size} first_rooms=${first.size} all_rooms=${all.distinctBy{it.id}.size} baseline_action_unique=${baseline.size} candidate_rooms=${choices.distinctBy{it.second.id}.size}")
    }
}
