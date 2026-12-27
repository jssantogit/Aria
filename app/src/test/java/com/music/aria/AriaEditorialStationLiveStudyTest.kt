package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Only typed public station metadata in the genre's actual editorial room.
 * A station is never a track, playlist, or playable local asset. */
class AriaEditorialStationLiveStudyTest {
    private fun <T> data(result:ProviderCallResult<AppleMusicWebEditorialResult<T>>):T? =
        when(val outcome=(result as? ProviderCallResult.Success)?.value?.outcome){
            is AppleMusicWebOutcome.Complete->outcome.value
            is AppleMusicWebOutcome.Partial->outcome.value
            else->null
        }
    @Test fun readNativeStationRooms():Unit=runBlocking {
        assumeTrue(System.getenv("ARIA_STATION_LIVE_STUDY")=="1")
        val key=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps=setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(key,true,0))}))
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission=RateLimitedProviderTransport { gate })),gate)
        var stations=0
        for(tag in listOf("rock","metal","k-pop")){
            val landing=withTimeout(180_000){data(gateway.curatedGenreLanding(tag,"br",true))}
            val rooms=landing?.curator?.rooms.orEmpty().filter{it.title.trim().lowercase() in setOf("estações","stations","stations de radio","radio stations")}
            println("ARIA_STATION_ROOMS|genre=$tag|rooms=${rooms.size}")
            for(room in rooms.take(2)){
                var cursor:String?=null
                val seen=mutableSetOf<String>()
                for(pageIndex in 1..2){
                    val page=withTimeout(90000){data(gateway.roomContents(room,AppleMusicWebKind.STATION,20,cursor))}
                    assertNotNull("station room unavailable",page)
                    val p=page!!
                    assertTrue(p.items.all{it.kind==AppleMusicWebKind.STATION&&it.storefront=="br"&&!it.playable&&it.musicBrainzId==null})
                    assertTrue(p.items.all{seen.add(it.scopedId)})
                    stations+=p.items.size
                    println("ARIA_STATION_PAGE|genre=$tag|page=$pageIndex|rows=${p.items.size}|source=${p.sourceRows}|excluded=${p.excludedRows}|unresolved=${p.unresolvedReferences}|artwork=${p.items.count{!it.artworkUrl.isNullOrBlank()}}|url=${p.items.count{!it.storeUrl.isNullOrBlank()}}|next=${p.nextCursor!=null}|titles=${p.items.joinToString(" / "){it.title}}")
                    cursor=p.nextCursor
                    if(cursor==null)break
                }
            }
        }
        assertTrue("No genuine station metadata",stations>0)
    }
}
