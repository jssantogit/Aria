package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.*
import com.music.aria.ui.AriaReferenceCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Counts are comparable only within a source. A chart position is already
 * relative to its own chart. Missing data has no vote, including in ties. */
internal enum class AriaPopularitySource(val weight:Int) {
    SPOTIFY(35), AMS(30), YTM(25), LISTENBRAINZ(10)
}
internal data class AriaPopularity(
    val spotify:Long?=null, val ams:Double?=null, val ytm:Double?=null,
    val listenBrainz:Long?=null
)

internal fun ariaChartScore(position:Int,size:Int):Double? =
    if(size<2 || position !in 1..size)null else (size-position).toDouble()/(size-1)

internal fun ariaPopularityScores(pool:Map<String,AriaPopularity>):Map<String,Double>{
    val sums=mutableMapOf<String,Double>()
    val weights=mutableMapOf<String,Int>()
    fun add(id:String,source:AriaPopularitySource,value:Double?){
        if(value==null || value !in 0.0..1.0)return
        sums[id]=(sums[id]?:0.0)+value*source.weight
        weights[id]=(weights[id]?:0)+source.weight
    }
    fun counts(source:AriaPopularitySource,read:(AriaPopularity)->Long?){
        val sorted=pool.mapNotNull{(id,p)->read(p)?.takeIf{it>=0}?.let{id to it}}.sortedBy{it.second}
        if(sorted.size<2 || sorted.first().second==sorted.last().second)return
        var start=0
        while(start<sorted.size){
            var end=start+1
            while(end<sorted.size && sorted[end].second==sorted[start].second)end++
            val percentile=(start+end-1)*0.5/(sorted.size-1)
            for(i in start until end)add(sorted[i].first,source,percentile)
            start=end
        }
    }
    counts(AriaPopularitySource.SPOTIFY){it.spotify}
    counts(AriaPopularitySource.LISTENBRAINZ){it.listenBrainz}
    pool.forEach{(id,p)->
        add(id,AriaPopularitySource.AMS,p.ams)
        add(id,AriaPopularitySource.YTM,p.ytm)
    }
    return sums.mapValues{(id,v)->v/weights.getValue(id)}
}

/** Short-lived public observations from existing reads. The chart market
 * is independent of the artist's country. Only Brazil charts are used here. */
internal object AriaPopularityMemo {
    private const val LIFE=6L*60*60*1000
    private data class Observation<T>(val value:T,val lease:ProviderReadLease,val at:Long){
        fun current()=System.currentTimeMillis()-at in 0L..LIFE && lease.isCurrent()
    }
    private fun <T> store()=object:LinkedHashMap<String,Observation<T>>(){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,Observation<T>>?)=size>4096
    }
    private val spotify=store<Long>()
    private val apple=store<Double>()
    private val youtube=store<Double>()
    private val youtubeByCode=store<String>()
    private fun lease(source:AriaPopularitySource):ProviderReadLease?{
        val pair=when(source){
            AriaPopularitySource.AMS->ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.APPLE_MUSIC_WEB
            AriaPopularitySource.YTM->ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.YOUTUBE_MUSIC
            AriaPopularitySource.SPOTIFY->ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.SPOTIFY
            AriaPopularitySource.LISTENBRAINZ->ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.LISTENBRAINZ
        }
        return ProviderReadLease.acquire(ProviderRuntime.gateOrNull(),listOf(pair))
    }
    @Synchronized fun plays(rows:List<Pair<String?,Long?>>){
        val grant=lease(AriaPopularitySource.SPOTIFY)?:return
        for((raw,n) in rows){
            val code=raw?.let{normalizedRecordingIsrc(it)}?:continue
            if(n!=null && n>=0)spotify[code]=Observation(n,grant,System.currentTimeMillis())
        }
    }
    @Synchronized fun chart(source:AriaPopularitySource,market:String,ids:List<String?>){
        if(!market.equals("BR",true) || ids.size<2)return
        val target=when(source){
            AriaPopularitySource.AMS->apple
            AriaPopularitySource.YTM->youtube
            else->return
        }
        val grant=lease(source)?:return
        val seen=hashSetOf<String>()
        val next=mutableMapOf<String,Observation<Double>>()
        ids.forEachIndexed{i,raw->
            val id=if(source==AriaPopularitySource.AMS)raw?.let{normalizedRecordingIsrc(it)} else raw
            if(!id.isNullOrBlank() && seen.add(id))
                next[id]=Observation(checkNotNull(ariaChartScore(i+1,ids.size)),grant,System.currentTimeMillis())
        }
        if(next.isNotEmpty()){target.clear();target.putAll(next)}
    }
    @Synchronized fun links(groups:List<VerifiedReferenceGroup>){
        val grant=ProviderReadLease.acquire(ProviderRuntime.gateOrNull(),listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.YOUTUBE_MUSIC,
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB,
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.SPOTIFY))?:return
        for(group in groups){
            val code=group.recordingCode?:continue
            val id=group.keys.singleOrNull{it.catalog==AriaReferenceCatalog.YOUTUBE_MUSIC}?.id?:continue
            val prior=youtubeByCode[code]?.takeIf{it.current()}?.value
            youtubeByCode[code]=Observation(if(prior!=null && prior!=id)"" else id,grant,System.currentTimeMillis())
        }
    }
    @Synchronized fun native(code:String):AriaPopularity{
        val yt=youtubeByCode[code]?.takeIf{it.current()}?.value
        return AriaPopularity(spotify[code]?.takeIf{it.current()}?.value,
            apple[code]?.takeIf{it.current()}?.value,
            yt?.let{youtube[it]}?.takeIf{it.current()}?.value)
    }
    private val client by lazy{ListenBrainzPopularityClient()}
    suspend fun listens(ids:List<String>):Map<String,Long>{
        if(ids.isEmpty() || ids.size>100)return emptyMap()
        val grant=lease(AriaPopularitySource.LISTENBRAINZ)?:return emptyMap()
        val response=try{withTimeoutOrNull(4500){client.recordingPopularity(ids)}}
            catch(e:CancellationException){throw e}
            catch(_:Exception){null}
        if(response !is ListenBrainzPopularityFetchResult.Success || !grant.isCurrent())return emptyMap()
        return response.observations.filterIsInstance<ListenBrainzPopularityEvidence.Known>()
            .filter{it.recordingMbid in ids && it.listens>=0}.associate{it.recordingMbid to it.listens}
    }
}
