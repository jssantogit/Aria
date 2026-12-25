package com.music.aria.ui

import com.music.aria.data.catalog.metadata.safeAppleArtwork
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.model.ShelfItem
import kotlinx.serialization.json.*
import kotlin.math.abs

/** Offline identity only. No cached Apple artwork URL or action grant. */
internal data class AriaArtworkHint(
    val kind:AppleMusicWebKind,val mbid:String,val releaseMbid:String,val appleId:String,
    val title:String,val credit:String,val duration:Long?,val isrc:String,val upc:String,
)
private fun JsonObject.text(key:String)=(get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
private val nativeId=Regex("[1-9][0-9]{0,11}")
private val isrcPattern=Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")
private val upcPattern=Regex("[0-9]{8,14}")
private fun hintName(kind:AppleMusicWebKind,s:String):String =
    sourceNameKey(s).let{if(kind==AppleMusicWebKind.ALBUM)it.replace(Regex("""\s+-\s+(single|ep)$"""),"") else it}
private fun hintText(s:String,max:Int)=s.isNotBlank() && s.length<=max && s.none(Char::isISOControl)
internal fun parseAriaArtworkHints(raw:String):Map<String,AriaArtworkHint> {
    if(raw.length>24_000_000)return emptyMap()
    return runCatching {
        val obj=Json.parseToJsonElement(raw).jsonObject
        if(obj["schema"]?.jsonPrimitive?.intOrNull!=1 || obj.text("purpose")!="typed_artwork_only_not_catalog_or_playback" ||
            obj.text("snapshot")!="20261216-002810")return emptyMap()
        val rows=obj["rows"]?.jsonArray?:return emptyMap()
        if(rows.size>75000)return emptyMap()
        val parsed=rows.mapNotNull { json ->
            val r=json as? JsonObject?:return@mapNotNull null
            val kind=when(r.text("kind")){
                "album"->AppleMusicWebKind.ALBUM
                "artist"->AppleMusicWebKind.ARTIST
                "song"->AppleMusicWebKind.SONG
                else->return@mapNotNull null
            }
            val mb=r.text("mbid");val aid=r.text("apple_id");val release=r.text("release_mbid")
            val title=r.text("title");val credit=r.text("credit");val proof=r.text("proof")
            val dur=r["duration_ms"]?.jsonPrimitive?.longOrNull
            val isrc=r.text("isrc");val upc=r.text("upc")
            if(!sourceCanonicalMbid(mb) || !nativeId.matches(aid) || !hintText(title,300))return@mapNotNull null
            when(kind) {
                AppleMusicWebKind.ALBUM->if(!sourceCanonicalMbid(release) || !hintText(credit,500) ||
                    proof!="direct_official_release_link" || (upc.isNotEmpty() && !upcPattern.matches(upc)))return@mapNotNull null
                AppleMusicWebKind.ARTIST->if(proof!="direct_artist_link_and_metadata")return@mapNotNull null
                AppleMusicWebKind.SONG->if(!hintText(credit,500) || dur==null || dur !in 1L..86_400_000L ||
                    proof !in setOf("direct_link_and_metadata","isrc_and_metadata") ||
                    (isrc.isNotEmpty() && !isrcPattern.matches(isrc)) ||
                    (proof=="isrc_and_metadata" && isrc.isEmpty()))return@mapNotNull null
                else->return@mapNotNull null
            }
            AriaArtworkHint(kind,mb,release,aid,title,credit,dur,isrc,upc)
        }
        val conflicts=parsed.groupBy{it.kind to it.appleId}.filterValues{v->v.map{it.mbid}.distinct().size>1}.keys
        parsed.filter{(it.kind to it.appleId) !in conflicts}.flatMap{h->
            when(h.kind){
                AppleMusicWebKind.ALBUM->listOf("catalog:RELEASE_GROUP:${h.mbid}" to h,"catalog:RELEASE:${h.releaseMbid}" to h)
                AppleMusicWebKind.ARTIST->listOf("catalog:ARTIST:${h.mbid}" to h)
                AppleMusicWebKind.SONG->listOf("catalog:RECORDING:${h.mbid}" to h)
                else->emptyList()
            }
        }.groupBy({it.first},{it.second}).mapNotNull{(id,v)->v.distinct().singleOrNull()?.let{id to it}}.toMap()
    }.getOrDefault(emptyMap())
}

internal fun ariaArtworkHintFor(card:ShelfItem,index:Map<String,AriaArtworkHint>):AriaArtworkHint? {
    if(card.videoId!=null || safeAppleArtwork(card.thumbnailUrl)!=null)return null
    val hint=index[card.browseId]?:return null
    if(hintName(hint.kind,card.title)!=hintName(hint.kind,hint.title))return null
    if(hint.kind!=AppleMusicWebKind.ARTIST && sourceNameKey(card.subtitle)!=sourceNameKey(hint.credit))return null
    if(hint.kind==AppleMusicWebKind.SONG) {
        if(card.recordingIsrc!=null && card.recordingIsrc!=hint.isrc)return null
        if(card.recordingDurationMs?.let{d->hint.duration?.let{abs(d-it)>3000} ?: true}==true)return null
    }
    return hint
}

/** Exact live Apple row recheck. No name-only search or different edition. */
internal fun ariaArtworkFromHint(hint:AriaArtworkHint,row:AppleMusicWebItem):String? {
    if(row.kind!=hint.kind || row.storefront!="br" || row.id!=hint.appleId ||
        hintName(hint.kind,row.title)!=hintName(hint.kind,hint.title))return null
    if(hint.kind!=AppleMusicWebKind.ARTIST && sourceNameKey(row.artistName.orEmpty())!=sourceNameKey(hint.credit))return null
    if(hint.kind==AppleMusicWebKind.SONG && (row.durationMillis==null || hint.duration==null ||
            abs(row.durationMillis-hint.duration)>3000 || hint.isrc.isNotEmpty() && row.isrc!=hint.isrc))return null
    val liveUpc=row.upc
    if(hint.kind==AppleMusicWebKind.ALBUM && hint.upc.isNotEmpty() && !liveUpc.isNullOrBlank() &&
        hint.upc.trimStart('0')!=liveUpc.trimStart('0'))return null
    return safeAppleArtwork(appleMusicWebArtworkUrl(row.artworkUrl))
}
