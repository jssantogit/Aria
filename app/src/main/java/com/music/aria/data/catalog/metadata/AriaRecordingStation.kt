package com.music.aria.data.catalog.metadata

import com.music.aria.BuildConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.UUID
import java.util.Locale

private fun validRecording(id:String) = id.length==36 && id!="00000000-0000-0000-0000-000000000000" &&
    runCatching{UUID.fromString(id).toString()==id}.getOrDefault(false)

internal enum class RecordingDataset(val path:String) {
    LISTENS("similar-recordings"), MLHD("mlhd-similar-recordings")
}

private data class RecordingEdge(val id:String,val title:String,val credit:String,val score:Double)

// Each dataset contributes at most one rank per seed/recording pair.
private fun edges(seed:String,body:String):List<RecordingEdge> {
    if(body.length>512_000 || !validRecording(seed))return emptyList()
    val rows=runCatching{Json.parseToJsonElement(body) as? JsonArray}.getOrNull()?:return emptyList()
    if(rows.size>500)return emptyList()
    return rows.mapNotNull { element ->
        val row=element as? JsonObject?:return@mapNotNull null
        fun field(name:String)=(row[name] as? JsonPrimitive)?.takeIf{it.isString}?.content
            ?.takeIf{it.isNotBlank() && it.length<=512 && it.none(Char::isISOControl)}
        if(field("reference_mbid")!=seed)return@mapNotNull null
        val id=field("recording_mbid")?:return@mapNotNull null
        if(!validRecording(id)||id==seed)return@mapNotNull null
        val score=(row["score"] as? JsonPrimitive)?.takeUnless{it.isString}?.doubleOrNull
            ?.takeIf{it.isFinite() && it>0}?:return@mapNotNull null
        RecordingEdge(id,field("recording_name")?:return@mapNotNull null,
            field("artist_credit_name")?:return@mapNotNull null,score)
    }.sortedWith(compareByDescending<RecordingEdge>{it.score}.thenBy{it.id}).distinctBy{it.id}
}

internal fun recordingConsensus(seed:String,responses:Map<RecordingDataset,String>):List<AriaStationCandidate>{
    val votes=responses.flatMap{(source,body)->edges(seed,body).mapIndexed{i,e->Triple(source,i+1,e)}}
    return votes.groupBy{it.third.id}.values.sortedWith(
        compareByDescending<List<Triple<RecordingDataset,Int,RecordingEdge>>>{it.size}
            .thenByDescending{group->group.sumOf{1.0/it.second}}.thenBy{it.first().third.id}
    ).take(80).map{group->
        val edge=group.minBy{it.first.ordinal}.third
        AriaStationCandidate(edge.id,edge.credit,buildJsonObject{
            putJsonObject("identity"){put("namespace","musicbrainz_recording");put("id",edge.id)}
            put("title",edge.title);put("credit",edge.credit)
            put("reference_mbid",seed)
            putJsonObject("recording_ranks"){group.forEach{put(it.first.path,it.second)}}
        })
    }
}

internal class AriaRecordingStation private constructor(
    rows:List<AriaStationCandidate>,credit:String,private val allowed:()->Boolean
){
    private val remaining=rows.toMutableList()
    private fun normalized(s:String)=s.trim().lowercase(Locale.ROOT).replace(Regex("\\s+")," ")
    private val recent=mutableListOf(normalized(credit))
    private var issued=emptyList<AriaStationCandidate>()
    @Volatile private var revoked=false
    fun current():Boolean{
        if(!allowed())revoked=true
        return !revoked
    }
    @Synchronized fun contains(row:AriaStationCandidate)=current() && row in issued
    @Synchronized fun next():AriaStationWindow?{
        if(!current() || remaining.isEmpty())return null
        val batch=mutableListOf<AriaStationCandidate>()
        while(batch.size<20 && remaining.isNotEmpty()){
            val index=remaining.indexOfFirst{normalized(it.credit) !in recent}
            val row=remaining.removeAt(index.coerceAtLeast(0))
            batch+=row
            recent+=normalized(row.credit)
            if(recent.size>3)recent.removeAt(0)
        }
        issued=batch.toList()
        return if(current())AriaStationWindow(issued,remaining.isNotEmpty())else null
    }
    companion object {
        suspend fun open(seed:String,credit:String,allowed:()->Boolean,
            fetch:suspend (RecordingDataset,String,()->Boolean)->String?=RecordingLabs::load
        ):AriaRecordingStation? {
            if(!validRecording(seed)||!allowed())return null
            val responses=coroutineScope{
                RecordingDataset.values().map{dataset->async{
                    val body=try{withTimeoutOrNull(8_000L){if(allowed())fetch(dataset,seed,allowed) else null}}
                        catch(c:CancellationException){throw c}catch(_:Exception){null}
                    body?.let{dataset to it}
                }}.awaitAll().filterNotNull().toMap()
            }
            val rows=recordingConsensus(seed,responses)
            return if(rows.isEmpty()||!allowed())null else AriaRecordingStation(rows,credit,allowed)
        }
    }
}

private object RecordingLabs {
    private val client by lazy { HttpClient(OkHttp){
        followRedirects=false
        install(HttpTimeout){requestTimeoutMillis=3500L;connectTimeoutMillis=2500L}
    }}
    private const val DEFAULT="session_based_days_9000_session_300_contribution_5_threshold_15_limit_50_skip_30"
    private val algorithms=java.util.concurrent.ConcurrentHashMap<RecordingDataset,String>()

    private suspend fun read(dataset:RecordingDataset,seed:String?,algorithm:String?,allowed:()->Boolean):String? {
        if(!allowed())return null
        val result=ListenBrainzRequestBudget.limiter.run {
            if(!allowed())return@run 0 to ""
            val path=dataset.path+if(seed==null)"" else "/json"
            val response=client.get("https://labs.api.listenbrainz.org/"+path){
                header(HttpHeaders.UserAgent,"Aria/"+BuildConfig.VERSION_NAME)
                if(seed!=null && algorithm!=null){
                    parameter("recording_mbids",seed)
                    parameter("algorithm",algorithm)
                }
            }
            response.status.value to if(response.status.value==200 && allowed())response.bodyAsText() else ""
        }
        return result?.second?.takeIf{it.isNotBlank() && it.length<=512_000 && allowed()}
    }

    // Labs publishes a separate algorithm selector per dataset. Only admit
    // identifiers, never URLs or executable content from the viewer.
    suspend fun load(dataset:RecordingDataset,seed:String,allowed:()->Boolean):String? {
        val known=algorithms[dataset]?:DEFAULT.takeIf{dataset==RecordingDataset.LISTENS}
        if(known!=null)read(dataset,seed,known,allowed)?.let{return it}
        val viewer=read(dataset,null,null,allowed)?:return null
        val name=Regex("""(?i)<option\b[^>]*\bvalue\s*=\s*["']([a-z0-9_.-]{3,180})["']""")
            .findAll(viewer).map{it.groupValues[1]}.firstOrNull{it!=known && it.any(Char::isDigit)}?:return null
        return read(dataset,seed,name,allowed)?.also{algorithms[dataset]=name}
    }
}
