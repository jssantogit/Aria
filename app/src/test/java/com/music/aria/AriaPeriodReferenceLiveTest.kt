package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.catalog.provider.spotify.*
import com.music.aria.data.catalog.provider.youtubemusic.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import java.io.File
import java.security.MessageDigest

/** Bounded reference audit, metadata only. No audio URLs, original playlist
 * ordering, user history, credentials, or publication. Public reference
 * identities were verified on the providers' own editorial pages. */
class AriaPeriodReferenceLiveTest {
    private fun gate(key:ProviderKey):ProviderPolicyGate {
        val caps=setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH)
        return ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(key,true,0))}))
    }
    private fun hash(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun sample(rows:List<JsonObject>)=rows.distinctBy{it["native_id"]}.sortedBy{hash(it["native_id"].toString())}.take(20)
    private fun obs(source:String,period:Int,collection:String,market:String,verified:Boolean,id:String,title:String,credit:String?,duration:Long?,isrc:String?=null)=buildJsonObject{
        put("provider",source);put("period_start",period);put("period_end",period+9)
        put("kind","retrospective_editorial");put("source_id",collection);put("market",market);put("verified_source",verified)
        put("native_id",id);put("title",title);credit?.let{put("credit",it)};duration?.let{put("duration_ms",it)}
        isrc?.let{put("isrc",it)}
    }
    @Test fun publicPeriodSources():Unit=runBlocking{
        assumeTrue(System.getenv("ARIA_PERIOD_REFERENCE_LIVE")=="1")
        val evidence=mutableListOf<JsonObject>();val inventory=mutableListOf<JsonObject>()
        fun report(source:String,period:Int?,id:String,status:String,n:Int=0,usable:Int=0){
            inventory+=buildJsonObject{put("provider",source);period?.let{put("period",it)}
                put("source_id",id);put("status",status);put("observed",n);put("identity_metadata",usable)}
            println("ARIA_PERIOD_REFERENCE $source ${period?:0} $status observed=$n identity_metadata=$usable")
        }
        val amsGate=gate(BuiltInProviderKeys.APPLE_MUSIC_WEB)
        val ams=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission=RateLimitedProviderTransport{amsGate})),amsGate)
        for((period,id) in listOf(1990 to "pl.0d70b7c9be8e4e0b95ebbf5578aaf7a2",2010 to "pl.6b1b5dfda067443481265436811002f1")){
            val result=withTimeoutOrNull(90_000){ams.playlist(id,"us")}
            val outcome=(result as? ProviderCallResult.Success)?.value?.outcome
            val page=when(outcome){
                is AppleMusicWebOutcome.Complete->outcome.value
                is AppleMusicWebOutcome.Partial->outcome.value
                else->null
            }
            if(page==null){report("ams",period,id,"unavailable");break}
            val verified=page.identity.id==id&&page.identity.storefront=="us"&&page.identity.title.contains(if(period==1990)"90s" else "2010s",ignoreCase=true)
            if(!verified){report("ams",period,id,"identity_mismatch");continue}
            val rows=page.tracks.filter{it.kind==AppleMusicWebKind.SONG&&it.storefront=="us"}
                .map{obs("ams",period,id,"us",true,it.id,it.title,it.artistName,it.durationMillis,it.isrc)}
            val selected=sample(rows);evidence+=selected
            report("ams",period,id,"verified_retrospective",rows.size,selected.count{it["credit"]!=null&&(it["duration_ms"]!=null||it["isrc"]!=null)})
        }
        // Only the existing public metadata client; no account/token acquisition.
        val spotify=Discovery(PublicMetadata())
        for((period,id) in listOf(1990 to "37i9dQZF1DXbTxeAdrVG2l",2010 to "37i9dQZF1DX5Ejj0EkURtP")){
            val key=Key(Kind.PLAYLIST,id)
            val result=withTimeoutOrNull(60_000){spotify.load(Query.forKey(key))}
            if(result !is Outcome.Ready){report("spotify",period,id,"unavailable");break}
            val page=result.page
            if(page.subject?.key!=key||page.subject?.title?.contains(if(period==1990)"90s" else "2010s",ignoreCase=true)!=true){
                report("spotify",period,id,"identity_mismatch");continue
            }
            val rows=page.groups[Section.MEMBERS].orEmpty().filter{it.key.kind==Kind.TRACK}
                .map{obs("spotify",period,id,"unspecified_public",true,it.key.id,it.title,it.credit,it.durationMs)}
            val selected=sample(rows);evidence+=selected
            report("spotify",period,id,"verified_retrospective_partial",rows.size,selected.count{it["credit"]!=null&&it["duration_ms"]!=null})
        }
        val ytmGate=gate(BuiltInProviderKeys.YOUTUBE_MUSIC)
        val ytm=YouTubeMusicCatalogGateway(YouTubeMusicTransport(guardedTransport=RateLimitedProviderTransport{ytmGate}),ytmGate)
        val market=YouTubeMusicMarket("US","en-US")
        val moods=withTimeoutOrNull(60_000){ytm.moodCategories(market)}
        val moodOutcome=(moods as? ProviderCallResult.Success)?.value?.outcome
        val categories=when(moodOutcome){
            is YouTubeMusicOutcome.Complete->moodOutcome.value
            is YouTubeMusicOutcome.Partial->moodOutcome.value
            else->emptyList()
        }
        val periodCategories=categories.filter{Regex("(?i)(decades?|throwback|retro|nostalgia|90s|2010s|1990s)").containsMatchIn(it.title)}
        report("ytm",null,"moods_and_genres",if(categories.isEmpty())"unavailable" else "category_inventory",categories.size,periodCategories.size)
        for(cat in periodCategories.take(2)){
            val result=withTimeoutOrNull(60_000){ytm.moodPlaylists(cat.params,market)}
            val outcome=(result as? ProviderCallResult.Success)?.value?.outcome
            val shelves=when(outcome){
                is YouTubeMusicOutcome.Complete->outcome.value
                is YouTubeMusicOutcome.Partial->outcome.value
                else->emptyList()
            }
            val candidates=shelves.flatMap{it.items}.filter{it.kind==YouTubeMusicKind.PLAYLIST&&
                Regex("(?i)(90s|1990s|2010s)").containsMatchIn(it.title)}.distinctBy{it.id}
            // The existing model does not prove the publisher; do not
            // turn a title match into an official editorial vote.
            report("ytm",null,"period_mood",if(shelves.isEmpty())"unavailable" else "nominations_unverified_publisher",candidates.size,0)
        }
        val out=File(requireNotNull(System.getenv("RUNNER_TEMP")),"aria-period-reference.json")
        out.writeText(buildJsonObject{
            put("scope","bounded_retrospective_metadata_reference_not_playback")
            put("observations",JsonArray(evidence));put("inventory",JsonArray(inventory))
        }.toString())
        assertTrue(inventory.isNotEmpty())
        assertTrue(evidence.all{it["native_id"]!=null&&!it.containsKey("preview_url")&&!it.containsKey("position")})
    }
}
