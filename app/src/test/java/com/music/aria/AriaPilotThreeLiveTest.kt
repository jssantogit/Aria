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
class AriaPilotThreeLiveTest {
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
        val codes=old.map{it[2]}.toSet()
        check(codes.size==25)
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
        for(scope in old.groupBy{it[0] to it[1]}){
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
        val results=mutableListOf<JsonObject>()
        var count=0
        for(code in codes){
            val options=found[code].orEmpty()
            val market=if(options.any{it.storefront=="br"})"br" else "us"
            val row=options.filter{it.storefront==market}.singleOrNull()?:continue
            val result=gateway.album(row.id,market)
            check(!stopped && result !is ProviderCallResult.Denied && result !is ProviderCallResult.Stale)
            val album=((result as? ProviderCallResult.Success)?.value?.outcome as? AppleMusicWebOutcome.Complete)?.value?:continue
            if(appleMusicWebGtin(album.identity.upc)!=code||row.title!=album.identity.title||
                row.artistName!=album.identity.artistName||album.possiblyTruncated||
                album.tracks.isEmpty()||album.tracks.size!=row.trackCount||
                album.tracks.any{it.kind!=AppleMusicWebKind.SONG || it.discNumber==null || it.trackNumber==null}||
                album.tracks.map{it.discNumber to it.trackNumber}.distinct().size!=album.tracks.size)continue
            val tracks=album.tracks.map { t->buildJsonObject{
                put("disc",requireNotNull(t.discNumber));put("pos",requireNotNull(t.trackNumber))
                put("title",t.title);put("credit",t.artistName.orEmpty())
                put("duration",t.durationMillis?:0L);put("isrc",t.isrc.orEmpty())
            }}
            count+=tracks.size
            results.add(buildJsonObject{
                put("code",code);put("genre",old.first{it[2]==code}[0]);put("market",market)
                put("title",row.title);put("credit",row.artistName.orEmpty());put("tracks",JsonArray(tracks))
            })
        }
        println("ARIA_THREE frozen="+codes.size+" located="+found.size+" complete="+results.size+" tracks=$count calls=$calls")
        check(results.isNotEmpty() && !stopped)
        java.io.File(requireNotNull(System.getenv("ARIA_OUTPUT"))).writeText(JsonArray(results).toString())
    }
}
