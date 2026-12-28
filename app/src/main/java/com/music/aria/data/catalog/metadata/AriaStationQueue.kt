package com.music.aria.data.catalog.metadata

import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.json.*

/** Station candidates are metadata, not playable media. The caller must use
 * the current authorized playback resolver for each exact recording at use. */
internal data class AriaStationCandidate(val recordingId:String,val credit:String,val row:JsonObject)
internal data class AriaStationWindow(val candidates:List<AriaStationCandidate>,val hasMore:Boolean)

private fun stationText(o:JsonObject,k:String)=(o[k] as? JsonPrimitive)?.takeIf{it.isString}?.content
private fun stationVotes(o:JsonObject,k:String)= (o[k] as? JsonPrimitive)?.takeUnless{it.isString}?.intOrNull?:0
private fun stationCredit(s:String)=Normalizer.normalize(s.trim(),Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace(Regex("\\s+")," ")
private fun stationUuid(s:String?)=s?.takeIf{runCatching{UUID.fromString(it).toString()==it}.getOrDefault(false)}
internal fun ariaStationCandidate(row:JsonObject):AriaStationCandidate?{
    val id=row["identity"] as? JsonObject?:return null
    if(stationText(id,"namespace")!="musicbrainz_recording")return null
    val mbid=stationUuid(stationText(id,"id"))?:return null
    if(stationText(row,"title").isNullOrBlank()||(row["is_video"] as? JsonPrimitive)?.booleanOrNull==true)return null
    val credit=stationText(row,"credit")?.takeIf{it.isNotBlank()}?:return null
    val evidence=stationText(row,"evidence")?:return null
    val direct=when(evidence){
        "direct_recording_membership","musicbrainz_signed_community_tag"->stationVotes(row,"direct_votes")>0||stationVotes(row,"prior_confirmed")>0||stationVotes(row,"source_votes")>0
        "reviewed_metallum_artist_genre","wikidata_artist_genre_claim","musicbrainz_signed_artist_json_tag"->stationVotes(row,"source_votes")>0
        else->false
    }
    val inferred=evidence.startsWith("inferred_from_")&&stationUuid(stationText(row,"inferred_artist_mbid"))!=null&&
        (stationVotes(row,"artist_votes")>0||stationVotes(row,"artist_support")>0||stationVotes(row,"source_votes")>0)
    return if(direct||inferred)AriaStationCandidate(mbid,credit,row)else null
}

/** Session-lifetime dedup and credit cooldown, across physical pages and
 * visible 20-candidate windows. No strength/ranking invented from titles.
 * A sparse seed may finish early instead of violating the cooldown. */
internal class AriaStationQueue internal constructor(
    val descriptor:AriaSignedStationDescriptor,
    private val authorized:()->Boolean,
    private val candidate:(JsonObject)->AriaStationCandidate? = ::ariaStationCandidate,
    private val artistCooldown:Int=3,
    private val read:(AriaPagedCursor?)->AriaPagedCatalogPage?,
){
    private var cursor:AriaPagedCursor?=null
    private var exhausted=false
    private var total:Int?=null
    private val pending=linkedMapOf<String,AriaStationCandidate>()
    private val seen=hashSetOf<String>()
    private val recent=ArrayDeque<String>()
    private var issued=emptyList<AriaStationCandidate>()
    fun current()=authorized()
    @Synchronized fun contains(candidate:AriaStationCandidate)=current()&&candidate in issued
    @Synchronized fun next():AriaStationWindow?{
        if(!current())return null
        val out=mutableListOf<AriaStationCandidate>()
        var pages=0
        while(out.size<20){
            if(!current())return null
            val choice=pending.values.firstOrNull{stationCredit(it.credit) !in recent}
            if(choice!=null){
                pending.remove(choice.recordingId);seen.add(choice.recordingId);out+=choice
                recent.addLast(stationCredit(choice.credit));if(recent.size>artistCooldown)recent.removeFirst()
                continue
            }
            if(exhausted||pages>=3)break
            val p=read(cursor)
            if(!current())return null
            if(p==null)break // retry transient failure without resetting seen/cursor
            if(total!=null&&total!=p.total)return null
            total=p.total;pages++
            for(row in p.rows){val item=candidate(row)?:continue
                if(item.recordingId !in seen&&pending.size<200)pending.putIfAbsent(item.recordingId,item)}
            cursor=p.next;exhausted=cursor==null
        }
        if(!current())return null
        val more=!exhausted||pending.values.any{stationCredit(it.credit) !in recent}
        issued=out.toList()
        return AriaStationWindow(issued,more)
    }
}
