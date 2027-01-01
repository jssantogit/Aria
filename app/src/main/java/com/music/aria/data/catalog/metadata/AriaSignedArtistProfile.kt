package com.music.aria.data.catalog.metadata

import java.util.UUID
import kotlinx.serialization.json.*

private fun JsonObject.profileText(k:String)=(get(k) as? JsonPrimitive)?.takeIf{it.isString}?.content
private fun JsonObject.profileInt(k:String)=(get(k) as? JsonPrimitive)?.takeUnless{it.isString}?.intOrNull
private fun JsonObject.profileBool(k:String)=(get(k) as? JsonPrimitive)?.takeUnless{it.isString}?.booleanOrNull
private fun JsonObject.profileObject(k:String)=get(k) as? JsonObject
private fun profileUuid(v:String)=runCatching{UUID.fromString(v).toString()==v}.getOrDefault(false)
internal val ariaArtistCollectionTitles=mapOf(
    "artist_essentials" to "Essenciais",
    "artist_deep_cuts" to "Para ir além",
    "artist_career" to "Carreira",
    "artist_guest" to "Participações",
    "artist_live" to "Ao vivo",
    "artist_acoustic" to "Acústicos",
    "artist_remixes" to "Remixes",
    "artist_influences" to "Influências",
    "artist_related" to "Artistas relacionados",
)
internal data class AriaArtistRecipeDefinition(
    val id:String,val recipe:String,val scope:String,val eligibleRecordings:Int,val bucket:Int?=null,
)
internal data class AriaSignedArtistProfile(
    val artistId:String,val title:String,val generation:String,val scope:String,
    val recordings:Int,val soloRecordings:Int,val collaborationRecordings:Int,
    val relatedArtists:Int,val relatedSoloCandidates:Int,
    val stationId:String,val stationSelfSufficient:Boolean,val stationVerifiedPool:Boolean,
    val panorama:AriaArtistRecipeDefinition?,val collaborations:AriaArtistRecipeDefinition?,
    val discovery:AriaArtistRecipeDefinition?,val years:List<AriaArtistRecipeDefinition>,val decades:List<AriaArtistRecipeDefinition>,
    val collections:List<AriaArtistRecipeDefinition> = emptyList(),
)
internal fun ariaSignedArtistProfile(raw:JsonObject,artistId:String,generation:String):AriaSignedArtistProfile?{
    if(!profileUuid(artistId))return null
    val identity=raw.profileObject("identity")?:return null
    val scope="entity/musicbrainz_artist/$artistId/artist_recordings"
    val title=raw.profileText("title")?.takeIf{it.isNotBlank()&&it.length<=512&&it.none(Char::isISOControl)}?:return null
    if(identity.profileText("namespace")!="musicbrainz_artist"||identity.profileText("id")!=artistId||
        raw.profileText("generation")!=generation||raw.profileText("policy")!="aria-artist-authorial-profile-v1"||
        raw.profileText("source_route")!=scope||raw.profileText("evidence")!="exact_direct_nonvideo_artist_credit"||
        raw.profileText("year_policy")!="earliest_known_ordinary_group_year"||
        raw.profileText("popularity_policy")!="not_inferred_from_count")return null
    val n=raw.profileInt("recordings")?.takeIf{it>0}?:return null
    val solo=raw.profileInt("solo_recordings")?.takeIf{it in 0..n}?:return null
    val collaborations=raw.profileInt("small_credit_collaboration_recordings")?.takeIf{it in 0..(n-solo)}?:return null
    val neighbors=raw.profileInt("related_artist_count")?.takeIf{it>=0}?:return null
    val related=raw.profileInt("related_solo_candidates")?.takeIf{it>=0}?:return null
    if((neighbors==0)!=(related==0)||neighbors>related)return null
    val station=raw.profileObject("station")?:return null
    val stationId=ariaSignedCollectionId("aria_station_recipe","artist",scope)
    val policy=station.profileObject("queue_policy")?:return null
    if(station.profileText("id")!=stationId||station.profileText("recipe")!="artist"||
        station.profileText("scope")!=scope||station.profileText("seed_route")!=scope||
        station.profileInt("eligible_recordings")!=n||station.profileInt("verified_related_solo_pool")!=related||
        station.profileBool("self_sufficient")!=(n>=6)||station.profileBool("verified_pool_sufficient")!=(n.toLong()+related>=6)||
        policy.profileText("seed")!="exact_artist_credit"||policy.profileText("availability")!="resolve_at_use"||
        policy.profileInt("buffer")!=20||policy.profileBool("repeat_same_recording")!=false||
        policy.profileText("related_policy")!="requires_exact_collaboration_or_verified_similarity"||
        policy.profileBool("seed_artist_cooldown_exempt")!=true)return null
    fun definition(o:JsonObject,kind:String,expectedScope:String,upper:Int,bucket:Int?=null):AriaArtistRecipeDefinition?{
        val count=o.profileInt("eligible_recordings")?.takeIf{it in 6..upper}?:return null
        val id=ariaSignedCollectionId("aria_editorial_playlist",kind,expectedScope)
        val memberPolicy=if(kind in ariaArtistCollectionTitles)"verified_artist_recipe_v1" else if(kind=="artist_discovery")"solo_recordings_of_exact_small_credit_collaborators_excluding_seed_artist" else "select_from_verified_artist_credit"
        if(o.profileText("id")!=id||o.profileText("recipe")!=kind||o.profileText("scope")!=expectedScope||
            o.profileText("member_policy")!=memberPolicy||o.profileBool("ready_for_runtime")!=false)return null
        return AriaArtistRecipeDefinition(id,kind,expectedScope,count,bucket)
    }
    fun optional(key:String,kind:String,expected:Int):AriaArtistRecipeDefinition?{
        if(expected<6)return null
        val o=raw.profileObject(key)?:return null
        return definition(o,kind,scope,expected)?.takeIf{it.eligibleRecordings==expected}
    }
    val panorama=optional("panorama","artist_panorama",n)
    val collab=optional("collaborations","artist_collaborations",collaborations)
    val discovery=optional("discovery","artist_discovery",related)
    if((n>=6)!=(panorama!=null)||(collaborations>=6)!=(collab!=null)||(related>=6)!=(discovery!=null))return null
    if(n<6&&raw["panorama"]!=JsonNull||collaborations<6&&raw["collaborations"]!=JsonNull||related<6&&raw["discovery"]!=JsonNull)return null
    fun buckets(key:String,kind:String,field:String,range:IntRange):List<AriaArtistRecipeDefinition>?{
        val a=raw[key] as? JsonArray?:return null
        if(a.size>range.count())return null
        val rows=a.map{item->
            val o=item as? JsonObject?:return null
            val y=o.profileInt(field)?.takeIf{it in range&& (field!="decade"||it%10==0)}?:return null
            definition(o,kind,scope+":$field:$y",n,y)?:return null
        }
        if(rows.zipWithNext().any{(a,b)->a.bucket!!>=b.bucket!!}||rows.sumOf{it.eligibleRecordings.toLong()}>n)return null
        return rows
    }
    val years=buckets("years","artist_year","year",1900..2026)?:return null
    val decades=buckets("decades","artist_decade","decade",1900..2020)?:return null
    for(group in years.groupBy{it.bucket!!/10*10}){
        val decade=decades.singleOrNull{it.bucket==group.key}?:return null
        if(group.value.sumOf{it.eligibleRecordings.toLong()}>decade.eligibleRecordings)return null
    }
    val extra=if("collections" in raw)raw["collections"] as? JsonArray?:return null else JsonArray(emptyList())
    if(extra.size>ariaArtistCollectionTitles.size)return null
    val collections=extra.map{item->
        val o=item as? JsonObject?:return null
        val kind=o.profileText("recipe")?.takeIf{it in ariaArtistCollectionTitles}?:return null
        val upper=when(kind){
            "artist_influences","artist_related"->40
            "artist_essentials","artist_deep_cuts"->minOf(solo,20)
            else->minOf(n,40)
        }
        definition(o,kind,scope,upper)?:return null
    }
    val kinds=collections.map{it.recipe}.toSet()
    if(kinds.size!=collections.size || ("artist_deep_cuts" in kinds && "artist_essentials" !in kinds))return null
    return AriaSignedArtistProfile(artistId,title,generation,scope,n,solo,collaborations,neighbors,related,
        stationId,n>=6,n.toLong()+related>=6,panorama,collab,discovery,years,decades,collections)
}

/** Raw rows are admitted only from the exact signed artist_recordings route.
 * Credits are proof of association, not a claim of genre, similarity or playability. */
internal fun ariaDirectArtistStationCandidate(raw:JsonObject):AriaStationCandidate?{
    val identity=raw.profileObject("identity")?:return null
    val id=identity.profileText("id")?.takeIf(::profileUuid)?:return null
    if(identity.profileText("namespace")!="musicbrainz_recording"||
        raw.profileText("evidence")!="direct_recording_credit_nonvideo"||raw.profileText("title").isNullOrBlank()||
        raw.profileBool("is_video")==true)return null
    val credit=raw.profileText("credit")?.takeIf{it.isNotBlank()}?:return null
    return AriaStationCandidate(id,credit,raw)
}
