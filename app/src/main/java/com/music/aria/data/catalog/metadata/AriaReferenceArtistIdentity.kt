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
private const val APPLE_ARTIST_REL="64785d6c-2eeb-4f86-9418-b6c2d6c53c13"
private const val ARTIST_STREAM_REL="63cc5d1f-f096-4c94-a43f-ecb32ea94161"
private val appleArtistPath=Regex("/(?:[a-z]{2}/)?artist/(?:([^/]+)/)?(?:id)?([1-9][0-9]{0,17})/?")
private val unsafeAppleSlug=Regex("%(?:2f|5c|00|25|2e)",RegexOption.IGNORE_CASE)
private val appleTrackingKeys=setOf("uo","at","ct","app","itsct","itscg")

private fun appleArtistId(resource:String):String? {
    val uri=runCatching { java.net.URI(resource) }.getOrNull() ?: return null
    if(uri.scheme !in setOf("http","https") ||
        uri.rawAuthority?.lowercase() !in setOf("music.apple.com","itunes.apple.com") ||
        uri.rawFragment!=null) return null
    val path=appleArtistPath.matchEntire(uri.rawPath ?: return null) ?: return null
    val slug=path.groupValues[1]
    if(slug=="." || slug==".." || unsafeAppleSlug.containsMatchIn(slug)) return null
    val keys=uri.rawQuery?.split('&')?.map { it.substringBefore('=') }.orEmpty()
    if(keys.distinct().size!=keys.size || !appleTrackingKeys.containsAll(keys)) return null
    return path.groupValues[2]
}

internal fun referenceArtistLinks(mbid:String,raw:String):List<ReferenceArtistLink>{
    if(raw.length>2_000_000)return emptyList()
    val root=runCatching{Json.parseToJsonElement(raw) as? JsonObject}.getOrNull()?:return emptyList()
    val rows=root["relations"] as? JsonArray?:return emptyList()
    if(rows.size>250)return emptyList()
    fun JsonObject.string(k:String)=(get(k) as? JsonPrimitive)?.contentOrNull
    if(root.string("id")!=mbid || !Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}").matches(mbid))return emptyList()
    val settled=rows.mapNotNull{it as? JsonObject}.filter{
        it.string("direction")=="forward"&&it.string("ended")!="true"&&
        (it["attributes"] as? JsonArray).orEmpty().none{a->(a as? JsonPrimitive)?.contentOrNull.equals("video",true)}&&
        (it["attribute-ids"] as? JsonObject).orEmpty().values.none{a->(a as? JsonPrimitive)?.contentOrNull=="112054d5-e706-4dd8-99ea-09aabee36cd6"}
    }
    val filtered=JsonObject(root+("relations" to JsonArray(settled))).toString()
    // Both MB relation types can identify the same artist. Never pick a winner on conflict.
    val a=settled.mapNotNull { rel ->
        if(rel.string("type-id") !in setOf(APPLE_ARTIST_REL,ARTIST_STREAM_REL)) return@mapNotNull null
        if(rel.string("target-type")?.let { it!="url" }==true) return@mapNotNull null
        val url=rel["url"] as? JsonObject ?: return@mapNotNull null
        url.string("resource")?.let(::appleArtistId)
    }.distinct().singleOrNull()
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
