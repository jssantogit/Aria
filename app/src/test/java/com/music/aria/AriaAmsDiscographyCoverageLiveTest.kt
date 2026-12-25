package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import com.music.aria.ui.screens.appleMusicWebVerifiedStoreUrl
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.text.Normalizer
import java.util.Locale

/** Metadata coverage only, using exact confirmed artist IDs, no media downloads
 * or genre propagation from artist affiliation. The budget is per run, not an
 * admission cap. A retained page receipt allows a later batch to resume. */
class AriaAmsDiscographyCoverageLiveTest {
    private fun JsonObject.str(k:String)=(this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.arr(k:String)=(this[k] as? JsonArray).orEmpty()
    private fun key(s:String)=Normalizer.normalize(s.trim(),Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace(Regex("\\s+")," ")
    private fun ordered(seeds:List<JsonObject>, hints:Map<String,JsonObject>):List<JsonObject>{
        val groups=linkedMapOf<String,MutableList<JsonObject>>()
        for(seed in seeds.sortedBy { it.str("apple_id").toLong() }) {
            val tags=hints[seed.str("mbid")]?.arr("routes")?.map { it.jsonPrimitive.content }.orEmpty()
            for(tag in tags.distinct())groups.getOrPut(tag){mutableListOf()}.add(seed)
        }
        val priority=listOf("technical death metal","death metal","progressive death metal","progressive metal","djent","thrash metal","melodic death metal","vocal jazz","v-pop")
        val routes=(priority+groups.keys.sorted()).distinct().filter{it in groups}
        val queues=routes.associateWith { ArrayDeque(groups.getValue(it)) }
        val selected=linkedMapOf<String,JsonObject>()
        while(queues.values.any{it.isNotEmpty()}){
            for(tag in routes){
                val q=queues.getValue(tag)
                while(q.isNotEmpty()){
                    val seed=q.removeFirst()
                    if(selected.putIfAbsent(seed.str("apple_id"),seed)==null)break
                }
            }
        }
        for(seed in seeds)selected.putIfAbsent(seed.str("apple_id"),seed)
        return selected.values.toList()
    }
    @Test fun diverseOrderingDoesNotDropArtists(){
        val a=Json.parseToJsonElement("""{"apple_id":"101","mbid":"a"}""").jsonObject
        val b=Json.parseToJsonElement("""{"apple_id":"102","mbid":"b"}""").jsonObject
        val h=mapOf("a" to Json.parseToJsonElement("""{"routes":["death metal","metal"]}""").jsonObject)
        assertEquals(listOf(a,b),ordered(listOf(b,a),h))
    }
    private fun item(r:AppleMusicWebItem)=buildJsonObject {
        put("apple_id",r.id);put("kind",r.kind.identityType);put("storefront",r.storefront)
        put("title",r.title);put("credit",r.artistName.orEmpty())
        r.artistId?.let{put("artist_id",it)};r.albumId?.let{put("album_id",it)}
        r.isrc?.let{put("isrc",it)};r.upc?.let{put("upc",it)}
        r.durationMillis?.let{put("duration_ms",it)};r.trackCount?.let{put("track_count",it)}
        r.releaseDate?.let{put("release_date",it)};r.isSingle?.let{put("is_single",it)}
        r.isCompilation?.let{put("is_compilation",it)};r.trackNumber?.let{put("track_number",it)}
        r.discNumber?.let{put("disc_number",it)}
        put("artwork_declared",!r.artworkUrl.isNullOrBlank())
        // Provider-native genre names are observations, not canonical tags.
        put("native_genres",JsonArray(r.genreNames.map{JsonPrimitive(it)}))
    }
    @Test fun measureVerifiedArtistDiscographies()=runBlocking {
        assumeTrue(System.getenv("ARIA_AMS_DISCOGRAPHY_LIVE")=="1")
        val hints=Json.parseToJsonElement(File(requireNotNull(System.getenv("ARIA_AMS_DISCOGRAPHY_HINTS"))).readText()).jsonObject
        val verified=Json.parseToJsonElement(File(requireNotNull(System.getenv("ARIA_AMS_DISCOGRAPHY_VERIFIED"))).readText()).jsonObject
        require(hints.str("snapshot")==verified.str("snapshot") && hints.str("queue_sha256")==verified.str("queue_sha256") &&
            hints.str("source_index_sha256")==verified.str("source_index_sha256") &&
            verified.str("scope")=="br_metadata_identity_only_no_playback")
        val sourceHints=hints.arr("artists").map{it.jsonObject}.associateBy{it.str("mbid")}
        val seeds=verified.arr("artists").map{it.jsonObject}
        require(seeds.distinctBy{it.str("apple_id")}.size==seeds.size && seeds.all{
            val h=sourceHints[it.str("mbid")]
            h!=null && h.str("apple_id")==it.str("apple_id") && key(h.str("name"))==key(it.str("name")) && it.str("storefront")=="br"
        })
        val plan=ordered(seeds,sourceHints)
        val provider=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val cap=ProviderCapability.EDITORIAL_DISCOGRAPHY
        val policy=ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(provider,setOf(cap),ProviderReadiness.READY)),
            mapOf(cap to listOf(ProviderChoice(provider,true,0))),
        ))
        val transport=AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{policy})
        val budget=(System.getenv("ARIA_AMS_DISCOGRAPHY_BUDGET")?.toIntOrNull()?:1000).coerceIn(1,1000)
        val discoveryBudget=(budget*65/100).coerceAtLeast(1)
        var calls=0
        var stopped=false; var consecutive=0
        val gate=AppleMusicWebTransport { capability,path,params ->
            if(stopped || calls>=budget)throw IOException("Coverage budget exhausted")
            delay(1500);calls++
            transport.get(capability,path,params)
        }
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(gate),policy)
        val output=File(requireNotNull(System.getenv("ARIA_AMS_DISCOGRAPHY_OUTPUT")))
        val previous=System.getenv("ARIA_AMS_DISCOGRAPHY_PREVIOUS")?.let { File(it) }?.takeIf{it.isFile}?.let{
            Json.parseToJsonElement(it.readText()).jsonObject
        }
        if(previous!=null) require(previous.str("scope")=="ams_br_discography_metadata_coverage_only" &&
            previous.str("queue_sha256")==verified.str("queue_sha256") &&
            previous.str("source_index_sha256")==verified.str("source_index_sha256") &&
            (previous["summary"] as JsonObject)["stopped"]?.jsonPrimitive?.booleanOrNull!=true)
        val albums=linkedMapOf<String,JsonObject>()
        previous?.arr("albums")?.forEach{val a=it.jsonObject;albums[a.str("apple_id")]=a}
        val pages=previous?.arr("artist_pages")?.map{it.jsonObject}?.toMutableList()?:mutableListOf()
        val trackReads=previous?.arr("album_track_reads")?.map{it.jsonObject}?.toMutableList()?:mutableListOf()
        val readState=linkedMapOf<Pair<String,String>,JsonObject>()
        for(p in pages)readState[p.str("artist_id") to p.str("shelf")]=p
        val completedTracks=trackReads.filter{it["complete"]?.jsonPrimitive?.booleanOrNull==true}.map{it.str("album_id")}.toMutableSet()
        val tracks=linkedMapOf<Pair<String,String>,JsonObject>()
        previous?.arr("tracks")?.forEach{val a=it.jsonObject;tracks[a.str("observed_album_id") to a.str("apple_id")]=a}
        val failures=linkedMapOf<String,Int>()
        fun failure(result:ProviderCallResult<*>){
            val status=((result as? ProviderCallResult.Failed)?.cause as? AppleMusicWebHttpException)?.status
            val reason=status?.let{"http_$it"}?:when(result){ProviderCallResult.Denied->"denied";ProviderCallResult.Stale->"stale";else->"infra_or_protocol"}
            failures[reason]=(failures[reason]?:0)+1
            if(status==404){consecutive=0;return}
            consecutive++
            if(status in setOf(401,403,429)||result==ProviderCallResult.Denied||result==ProviderCallResult.Stale||consecutive>=3)stopped=true
        }
        val roles=listOf(AppleMusicWebArtistShelf.ALL_ALBUMS,AppleMusicWebArtistShelf.SINGLES_AND_EPS)
        fun isComplete(p:JsonObject?)=p?.get("complete")?.jsonPrimitive?.booleanOrNull==true
        fun save(){
            val counts=albums.values.mapNotNull{it["track_count"]?.jsonPrimitive?.longOrNull}
            val summary=buildJsonObject{
                put("calls_this_run",calls);put("budget_this_run",budget);put("stopped",stopped)
                put("artist_plan",plan.size);put("artists_attempted",pages.map{it.str("artist_id")}.distinct().size);put("artists_observed",pages.filter{it["page_accepted"]?.jsonPrimitive?.booleanOrNull==true||it.arr("album_ids").isNotEmpty()}.map{it.str("artist_id")}.distinct().size)
                put("artists_complete",plan.count{seed->roles.all{isComplete(readState[seed.str("apple_id") to it.name])}})
                put("album_ids",albums.size);put("album_ids_with_track_count",counts.size);put("reported_track_slots",counts.sum())
                put("albums_with_complete_track_reads",completedTracks.size)
                put("track_album_pairs",tracks.size);put("distinct_apple_tracks",tracks.values.map{it.str("apple_id")}.distinct().size)
                put("distinct_nonempty_isrcs",tracks.values.map{it.str("isrc")}.filter{it.isNotBlank()}.distinct().size)
                put("failures",JsonObject(failures.mapValues{JsonPrimitive(it.value)}))
            }
            val doc=buildJsonObject{
                put("schema",1);put("scope","ams_br_discography_metadata_coverage_only")
                put("snapshot",verified.str("snapshot"));put("source_index_sha256",verified.str("source_index_sha256"));put("queue_sha256",verified.str("queue_sha256"))
                put("summary",summary);put("artist_pages",JsonArray(pages));put("albums",JsonArray(albums.values.toList()));put("album_track_reads",JsonArray(trackReads));put("tracks",JsonArray(tracks.values.toList()))
            }.toString()
            val tmp=File(output.parentFile,output.name+".tmp");tmp.writeText(doc);require(tmp.renameTo(output))
        }
        for(seed in plan){
            if(stopped||calls>=discoveryBudget)break
            val id=seed.str("apple_id")
            for(role in roles){
                val stateKey=id to role.name
                val old=readState[stateKey]
                if(isComplete(old)||old?.get("terminal_unavailable")?.jsonPrimitive?.booleanOrNull==true)continue
                var cursor=old?.str("next_cursor")?.takeIf{it.isNotBlank()}
                val seen=pages.filter{it.str("artist_id")==id&&it.str("shelf")==role.name&&it["page_accepted"]?.jsonPrimitive?.booleanOrNull==true}
                    .map{it.str("cursor")}.toMutableSet()
                while(!stopped&&calls<discoveryBudget){
                    val result=gateway.artistCollection(id,"br",role,limit=100,continuation=cursor)
                    val outcome=(result as? ProviderCallResult.Success)?.value?.outcome
                    val page=when(outcome){is AppleMusicWebOutcome.Complete->outcome.value;is AppleMusicWebOutcome.Partial->outcome.value;else->null}
                    if(page==null){
                        failure(result)
                        val unavailable=((result as? ProviderCallResult.Failed)?.cause as? AppleMusicWebHttpException)?.status==404
                        val receipt=buildJsonObject{put("artist_id",id);put("mbid",seed.str("mbid"));put("shelf",role.name);put("cursor",cursor.orEmpty());put("next_cursor",cursor.orEmpty());put("page_accepted",false);put("complete",false);put("terminal_unavailable",unavailable);put("album_ids",JsonArray(emptyList()))}
                        pages+=receipt;readState[stateKey]=receipt;break
                    }
                    consecutive=0
                    val next=page.nextCursor
                    val loop=next!=null&&(next==cursor||next in seen)
                    val valid=page.items.filter{it.kind==AppleMusicWebKind.ALBUM && it.storefront=="br" && appleMusicWebVerifiedStoreUrl(it)!=null}.distinctBy{it.id}
                    for(a in valid)albums[a.id]=item(a)
                    val fullyParsed=outcome is AppleMusicWebOutcome.Complete && page.unresolvedReferences==0 && valid.size==page.items.distinctBy{it.id}.size && !loop
                    val receipt=buildJsonObject{
                        put("artist_id",id);put("mbid",seed.str("mbid"));put("shelf",role.name)
                        put("cursor",cursor.orEmpty());put("next_cursor",if(fullyParsed)next.orEmpty() else cursor.orEmpty())
                        put("page_accepted",fullyParsed);put("complete",fullyParsed&&!page.hasMore&&next==null)
                        put("album_ids",JsonArray(valid.map{JsonPrimitive(it.id)}))
                        put("observed_artist_routes",sourceHints[seed.str("mbid")]?.arr("routes")?:JsonArray(emptyList()))
                    }
                    pages+=receipt;readState[stateKey]=receipt
                    if(calls%20==0)save()
                    if(!fullyParsed||next==null)break
                    seen+=cursor.orEmpty();cursor=next
                }
            }
        }
        // Round robin: at least one available album per observed artist before
        // deeper traversal. Track lists are metadata, not playback authority.
        val perArtist=pages.groupBy{it.str("artist_id")}.mapValues{(_,rs)->ArrayDeque(rs.flatMap{it.arr("album_ids").map{j->j.jsonPrimitive.content}}.distinct())}
        val queue=linkedSetOf<String>()
        while(perArtist.values.any{it.isNotEmpty()})
            for(q in perArtist.values)if(q.isNotEmpty())queue.add(q.removeFirst())
        queue.addAll(albums.keys)
        for(aid in queue){
            if(stopped||calls>=budget)break
            if(aid in completedTracks)continue
            val result=gateway.album(aid,"br")
            val outcome=(result as? ProviderCallResult.Success)?.value?.outcome
            val detail=when(outcome){
                is AppleMusicWebOutcome.Complete->outcome.value
                is AppleMusicWebOutcome.Partial->outcome.value
                else->null
            }
            if(detail==null){failure(result);continue}
            consecutive=0
            val rows=detail.tracks.filter{it.kind==AppleMusicWebKind.SONG&&it.storefront=="br"&&appleMusicWebVerifiedStoreUrl(it)!=null}
            for(t in rows)tracks[aid to t.id]=JsonObject(item(t)+("observed_album_id" to JsonPrimitive(aid)))
            val complete=outcome is AppleMusicWebOutcome.Complete && !detail.possiblyTruncated && rows.size==detail.tracks.count{it.kind==AppleMusicWebKind.SONG}
            if(complete)completedTracks+=aid
            trackReads+=buildJsonObject{put("album_id",aid);put("complete",complete);put("songs_observed",rows.size)}
            if(calls%20==0)save()
        }
        save()
        println("ARIA_AMS_DISCOGRAPHY "+Json.parseToJsonElement(output.readText()).jsonObject["summary"])
        assertTrue("No authorized discography page succeeded; inspect metadata report",pages.any{it["page_accepted"]?.jsonPrimitive?.booleanOrNull==true || it.arr("album_ids").isNotEmpty()})
    }
}
