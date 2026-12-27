package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.ui.*
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import com.music.aria.data.model.ShelfItem
import java.util.Base64
import java.time.LocalDate
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.Assert.*

/** Revisit only the product codes observed in pilot 2. Never export links or assets. */
class AriaPilotThreeExclusionTest {
    private fun <T> data(result:ProviderCallResult<AppleMusicWebEditorialResult<T>>):T? =
        when(val outcome=(result as? ProviderCallResult.Success)?.value?.outcome){
            is AppleMusicWebOutcome.Complete->outcome.value
            is AppleMusicWebOutcome.Partial->outcome.value
            else->null
        }


    @Test fun revisitCodes():Unit=kotlinx.coroutines.runBlocking {
        assumeTrue(System.getenv("ARIA_PILOT_THREE")=="1")
        val old=java.io.File(requireNotNull(System.getenv("ARIA_FROZEN"))).readLines().map{ it.split('\t') }
        check(old.size==27 && old.all{it.size==3 && appleMusicWebGtin(it[2])==it[2]})
        val used=Json.parseToJsonElement(java.io.File(requireNotNull(System.getenv("ARIA_COMPLETE"))).readText()).jsonArray
        val prior=used.map{it.jsonObject.getValue("code").jsonPrimitive.content}.toSet()
        val codes=old.map{it[2]}.toSet()-prior
        check(codes.size==1 && prior.size==24)
        val stats=used.groupBy{it.jsonObject.getValue("genre").jsonPrimitive.content}
        for((tag,albums) in stats) {
            val songs=albums.flatMap{it.jsonObject.getValue("tracks").jsonArray}
            println("ARIA_COMPLETE genre="+tag+" products="+albums.size+" tracks="+songs.size+" singleTrack="+albums.count{it.jsonObject.getValue("tracks").jsonArray.size==1}+
                " missingIsrc="+songs.count{it.jsonObject.getValue("isrc").jsonPrimitive.content.isBlank()})
        }
        val ams=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps=setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(ams,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(ams,true,0))}))
        val raw=AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{gate})
        var calls=0
        var stopped=false
        val limited=AppleMusicWebTransport{ cap,path,args->
            check(!stopped && calls<60)
            calls++
            kotlinx.coroutines.delay(700)
            try { raw.get(cap,path,args) } catch(e:AppleMusicWebHttpException) {
                if(e.status in setOf(401,403,429))stopped=true
                throw e
            }
        }
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(limited),gate)
        val found=linkedMapOf<String,MutableList<AppleMusicWebItem>>()
        for(scope in old.filter{it[2] in codes}.groupBy{it[0] to it[1]}){
            val (tag,market)=scope.key
            val accepted=scope.value.map{it[2]}.toSet()
            val room=if(market=="br")data(gateway.curatedGenreLanding(tag,market,true)) else null
            val search=data(gateway.search(AppleMusicWebKind.ALBUM,tag,market,limit=25))
            val rows=room?.albums.orEmpty().map{it.item}+search?.items.orEmpty()
            for(row in rows.distinctBy{it.id}){
                val code=appleMusicWebGtin(row.upc)?:continue
                if(code in accepted && row.storefront==market && row.kind==AppleMusicWebKind.ALBUM)
                    found.getOrPut(code){mutableListOf()}.add(row)
            }
            check(!stopped)
        }
        val options=found[codes.single()].orEmpty()
        val market=if(options.any{it.storefront=="br"})"br" else "us"
        val rows=options.filter{it.storefront==market}
        check(rows.isNotEmpty())
        if(rows.size>1){
            println("ARIA_EXCLUSION reason=multiple_native_ids count="+rows.size)
        } else {
            val row=rows.single()
            val result=gateway.album(row.id,market)
            check(!stopped)
            val album=requireNotNull(data(result))
            val reason=when{
                appleMusicWebGtin(album.identity.upc)!=codes.single()->"gtin_changed"
                row.title!=album.identity.title || row.artistName!=album.identity.artistName->"metadata_conflict"
                album.tracks.any{it.kind!=AppleMusicWebKind.SONG}->"mixed_media"
                album.possiblyTruncated->"incomplete"
                album.tracks.isEmpty() || album.tracks.size!=row.trackCount->"count"
                album.tracks.any{it.discNumber==null || it.trackNumber==null}->"no_position"
                album.tracks.map{it.discNumber to it.trackNumber}.distinct().size!=album.tracks.size->"repeated_positions"
                else->"complete_on_retry"
            }
            println("ARIA_EXCLUSION market=$market reason=$reason observed="+album.tracks.size+" expected="+row.trackCount+
                " otherMedia="+album.tracks.count{it.kind!=AppleMusicWebKind.SONG}+" calls="+calls)
        }
    }
}
