package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.AriaReferenceCatalog
import com.music.aria.ui.AriaReferenceClaim
import com.music.aria.ui.AriaIdentityProof
import com.music.aria.ui.ariaSearchFold
import kotlinx.serialization.json.*

/** An asserted link is a candidate, not public-search proof. */
internal data class ReferenceArtistLink(val catalog:AriaReferenceCatalog,val nativeId:String)
internal data class ReferenceArtistDetail(val catalog:AriaReferenceCatalog,val nativeId:String,val title:String)
internal fun referenceArtistLinks(mbid:String,raw:String):List<ReferenceArtistLink>{
    if(raw.length>2_000_000)return emptyList()
    val root=runCatching{Json.parseToJsonElement(raw) as? JsonObject}.getOrNull()?:return emptyList()
    val rows=root["relations"] as? JsonArray?:return emptyList()
    if(rows.size>250)return emptyList()
    fun JsonObject.string(k:String)=(get(k) as? JsonPrimitive)?.contentOrNull
    // The Apple portrait parser also checks URL shape, exact MBID and source
    // relation type. Tighten its input here to settled forward audio links.
    val settled=rows.mapNotNull{it as? JsonObject}.filter{
        it.string("direction")=="forward"&&it.string("ended")!="true"&&
        (it["attributes"] as? JsonArray).orEmpty().none{a->(a as? JsonPrimitive)?.contentOrNull.equals("video",true)}&&
        (it["attribute-ids"] as? JsonObject).orEmpty().values.none{a->(a as? JsonPrimitive)?.contentOrNull=="112054d5-e706-4dd8-99ea-09aabee36cd6"}
    }
    val filtered=JsonObject(root+("relations" to JsonArray(settled))).toString()
    val a=parseMusicBrainzArtistApplePortrait(mbid,filtered)?.link?.browseId?.substringAfterLast(':')
    val links=parseNativeArtLinks(NativeArtEntity.ARTIST,mbid,filtered).orEmpty().mapNotNull{
        val catalog=when(it.provider){
            BuiltInProviderKeys.SPOTIFY->AriaReferenceCatalog.SPOTIFY
            BuiltInProviderKeys.YOUTUBE_MUSIC->AriaReferenceCatalog.YOUTUBE_MUSIC
            else->null
        }
        catalog?.let{c->ReferenceArtistLink(c,it.nativeId)}
    }
    return links+listOfNotNull(a?.let{ReferenceArtistLink(AriaReferenceCatalog.AMS,it)})
}

/** Call only with affirmative typed current provider metadata responses.
 * Label agreement checks for contradictory data, never creates an identity.
 * More than one canonical claimant to a native ID is excluded. A lone
 * ordinary artist link is deliberately not the official-edition exception. */
internal fun referenceArtistClaims(
    mbid:String,title:String,links:Map<String,List<ReferenceArtistLink>>,
    details:List<ReferenceArtistDetail>,
):List<AriaReferenceClaim>{
    val folded=directReferenceArtistTitle(title)
    if(folded.isEmpty())return emptyList()
    val own=links[mbid].orEmpty()
    return own.filter{link->
        own.count{it.catalog==link.catalog}==1&&
        links.count{(_,refs)->link in refs}==1&&
        details.filter{it.catalog==link.catalog&&it.nativeId==link.nativeId}
            .let{matches->matches.isNotEmpty()&&matches.all{directReferenceArtistTitle(it.title)==folded}}
    }.map{AriaReferenceClaim(it.catalog,it.nativeId,mbid,AriaIdentityProof.EXACT_NATIVE_LINK)}
}

/** A MusicBrainz identity is a bridge into Aria's own signed catalog, never
 * a new reference vote. Every accepted link must point to an independently
 * corroborated artist in the current native proof graph. */
internal fun verifiedReferenceArtistMbid(group:VerifiedReferenceGroup,title:String,
    candidates:Map<String,String>,links:Map<String,List<ReferenceArtistLink>>):String?{
    if(group.type!=com.music.aria.ui.AriaSearchType.ARTIST||group.singleOfficial||group.keys.size<2||
        group.keys.any{it.type!=com.music.aria.ui.AriaSearchType.ARTIST}||
        group.keys.map{it.catalog}.distinct().size!=group.keys.size||
        group.titles.values.any{directReferenceArtistTitle(it)!=directReferenceArtistTitle(title)}||
        candidates.isEmpty()||candidates.keys!=links.keys||candidates.size>8)return null
    val details=group.keys.mapNotNull{k->group.titles[k]?.let{ReferenceArtistDetail(k.catalog,k.id,it)}}
    return candidates.filter{(id,name)->
        runCatching{java.util.UUID.fromString(id).toString()==id}.getOrDefault(false)&&
            directReferenceArtistTitle(name)==directReferenceArtistTitle(title)&&
            com.music.aria.ui.ariaCatalogConfidence(id,referenceArtistClaims(id,name,links,details))==
                com.music.aria.ui.AriaCatalogConfidence.CONSENSUS
    }.keys.singleOrNull()
}
