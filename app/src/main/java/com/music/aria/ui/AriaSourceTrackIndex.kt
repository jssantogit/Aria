package com.music.aria.ui

import com.music.aria.data.catalog.metadata.safeAppleArtwork
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.ui.screens.appleMusicWebVerifiedStoreUrl
import kotlinx.serialization.json.*
import java.util.UUID
import kotlin.math.abs

/** Snapshot-proven exact genre + verified BR identity. These are editorial metadata cards, not playback grants. */
internal data class AriaSourceTrackSeed(
    val route:String, val id:String, val mbid:String, val title:String, val credit:String,
    val durationMs:Long, val isrc:String, val storefront:String, val proof:String, val votes:Int,
)
private val sourceTrackId=Regex("[1-9][0-9]{0,11}")
private val sourceTrackIsrc=Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")
internal fun sourceCanonicalMbid(s:String):Boolean=runCatching {
    val u=UUID.fromString(s);u.toString()==s && (u.mostSignificantBits!=0L || u.leastSignificantBits!=0L)
}.getOrDefault(false)
private fun JsonObject.text(k:String)=(get(k) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun validSourceText(s:String,max:Int)=s.isNotBlank() && s.length<=max && s.none(Char::isISOControl)
internal fun parseAriaSourceTrackSeeds(raw:String):List<AriaSourceTrackSeed>{
    if(raw.length>4_000_000)return emptyList()
    return runCatching {
        val root=Json.parseToJsonElement(raw).jsonObject
        if(root["schema"]?.jsonPrimitive?.intOrNull!=1 || root.text("purpose")!="verified_br_source_recording_metadata_not_playback")return emptyList()
        val rows=root["recordings"]?.jsonArray?:return emptyList()
        if(rows.size>8192)return emptyList()
        val parsed=rows.mapNotNull { node->
            val r=node as? JsonObject?:return@mapNotNull null
            val route=r.text("route");val id=r.text("id");val mbid=r.text("mbid")
            val title=r.text("title");val credit=r.text("credit");val isrc=r.text("isrc")
            val store=r.text("storefront");val proof=r.text("proof")
            val dur=r["duration_ms"]?.jsonPrimitive?.longOrNull?:0L
            val votes=r["votes"]?.jsonPrimitive?.intOrNull?:0
            if(r.text("tier")!="joint_mb_genre_verified_br_metadata" || !sourceTrackId.matches(id) ||
                !sourceCanonicalMbid(mbid) || store!="br" || !validSourceText(route,100) ||
                !validSourceText(title,300) || !validSourceText(credit,500) || dur !in 1L..86_400_000L ||
                votes<=0 || proof !in setOf("direct_link_and_metadata","isrc_and_metadata") ||
                (isrc.isNotEmpty() && !sourceTrackIsrc.matches(isrc)) || (proof=="isrc_and_metadata" && isrc.isEmpty()))return@mapNotNull null
            AriaSourceTrackSeed(route,id,mbid,title,credit,dur,isrc,store,proof,votes)
        }
        val conflicts=parsed.groupBy { it.storefront to it.id }.filterValues { v->v.map{it.mbid}.distinct().size!=1 }.keys
        parsed.filter { (it.storefront to it.id) !in conflicts }
            .groupBy{Triple(it.route,it.storefront,it.id)}.values.mapNotNull{it.distinct().singleOrNull()}
    }.getOrDefault(emptyList())
}
/** Reviewed genre-specific contradiction; not a global ban or minimum-vote rule.
 * Joy Division's original Transmission is post-punk (Factory Records archive). */
internal fun sourceTrackGenreContradicted(seed:AriaSourceTrackSeed):Boolean =
    seed.route=="acid house" && seed.mbid=="4356bba2-853c-4ac0-b43f-c6e8f6bc9735"

internal fun ariaSourceTrackCandidates(seeds:List<AriaSourceTrackSeed>,tag:String,store:String,excluded:Set<String> = emptySet(),excludedIsrc:Set<String> = emptySet()):List<AriaSourceTrackSeed> =
    seeds.filter{it.route==tag && it.storefront==store && !sourceTrackGenreContradicted(it) && it.id !in excluded && (it.isrc.isEmpty() || it.isrc !in excludedIsrc)}
        .sortedWith(compareByDescending<AriaSourceTrackSeed>{it.votes}.thenBy{it.id})
        .distinctBy{it.mbid}.distinctBy{it.id}.take(12)

internal fun ariaSourceTrackShelf(seeds:List<AriaSourceTrackSeed>,rows:List<AppleMusicWebItem>,market:String):HomeShelf? {
    val accepted=rows.filter { it.kind==AppleMusicWebKind.SONG && it.storefront==market }
        .groupBy{it.id}.mapNotNull{(id,group)->group.distinct().singleOrNull()?.let{id to it}}.toMap()
    val cards=seeds.filter{it.storefront==market}.distinctBy{it.id}.take(12).mapNotNull { s->
        val row=accepted[s.id]?:return@mapNotNull null
        if(sourceNameKey(row.title)!=sourceNameKey(s.title) ||
            sourceNameKey(row.artistName.orEmpty())!=sourceNameKey(s.credit) ||
            (s.isrc.isNotEmpty() && row.isrc!=s.isrc) ||
            row.durationMillis==null || abs(row.durationMillis-s.durationMs)>3000)return@mapNotNull null
        val url=appleMusicWebVerifiedStoreUrl(row)?:return@mapNotNull null
        ShelfItem(title=row.title,subtitle=row.artistName.orEmpty(),
            thumbnailUrl=safeAppleArtwork(appleMusicWebArtworkUrl(row.artworkUrl)),videoId=null,
            browseId=row.scopedId,appleStoreUrl=url,recordingDurationMs=row.durationMillis,
            recordingIsrc=row.isrc?.takeIf(sourceTrackIsrc::matches))
    }
    return cards.takeIf{it.isNotEmpty()}?.let{HomeShelf("Músicas do estilo",it,catalogRole=CatalogShelfRole.GENRE_STYLE_SONGS)}
}
internal fun withAriaSourceTracks(page:AmsEditorialPage,shelf:HomeShelf):AmsEditorialPage {
    val all=page.shelves.flatMap{it.items}
    val known=all.mapNotNull{it.browseId}.toSet()+page.rejectedIds
    val isrcs=all.mapNotNull{it.recordingIsrc}.filter{it.isNotEmpty()}.toSet()
    val extra=shelf.items.filter{it.browseId!=null && it.browseId !in known && (it.recordingIsrc==null || it.recordingIsrc !in isrcs)}
    if(extra.isEmpty())return page
    val existing=page.shelves.indexOfFirst{it.catalogRole==CatalogShelfRole.GENRE_STYLE_SONGS}
    val merged=if(existing<0)page.shelves+shelf.copy(items=extra)
        else page.shelves.mapIndexed{i,old->if(i==existing)old.copy(items=(old.items+extra).distinctBy{it.browseId})else old}
    return page.copy(shelves=merged)
}
