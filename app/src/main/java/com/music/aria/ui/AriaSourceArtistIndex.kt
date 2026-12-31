package com.music.aria.ui

import com.music.aria.data.catalog.metadata.safeAppleArtwork
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.ui.screens.appleMusicWebVerifiedStoreUrl
import kotlinx.serialization.json.*
import java.text.Normalizer
import java.util.Locale

/** Bundled, precomputed typed artist-context hints. Never recording membership or playback. */
internal data class AriaSourceArtistSeed(
    val route:String,val id:String,val name:String,val qid:String,val storefront:String,val mbid:String="",
)
private val sourceArtistId=Regex("[1-9][0-9]{0,11}")
private val sourceQid=Regex("Q[1-9][0-9]*")
internal fun sourceNameKey(s:String)=Normalizer.normalize(s.trim(),Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT).replace(Regex("\\s+")," ")
private fun JsonObject.text(k:String)=(get(k) as? JsonPrimitive)?.contentOrNull.orEmpty()

internal fun parseAriaSourceArtistSeeds(raw:String):List<AriaSourceArtistSeed> {
    if(raw.length>1_500_000)return emptyList()
    return runCatching {
        val root=Json.parseToJsonElement(raw).jsonObject
        if(root["schema"]?.jsonPrimitive?.intOrNull!=1 ||
            root.text("purpose")!="bounded_editorial_hints_not_genre_admission")return emptyList()
        val rows=root["artists"]?.jsonArray?:return emptyList()
        if(rows.size>4096)return emptyList()
        val valid=rows.mapNotNull{node->
            val r=node as? JsonObject?:return@mapNotNull null
            val route=r.text("route");val id=r.text("id");val name=r.text("name");val qid=r.text("qid");val store=r.text("storefront");val mbid=r.text("mbid")
            if(r.text("tier")!="artist_context_review" || !sourceArtistId.matches(id) ||
                !((sourceQid.matches(qid) && mbid.isEmpty()) || (qid.isEmpty() && sourceCanonicalMbid(mbid) && r.text("proof")=="direct_artist_link_and_metadata")) || !store.matches(Regex("[a-z]{2}")) ||
                route.isBlank() || route.length>100 || route.any(Char::isISOControl) ||
                name.isBlank() || name.length>200 || name.any(Char::isISOControl))return@mapNotNull null
            AriaSourceArtistSeed(route,id,name,qid,store,mbid)
        }
        valid.groupBy{Triple(it.route,it.storefront,it.id)}.values.mapNotNull{it.distinct().singleOrNull()}
    }.getOrDefault(emptyList())
}

internal fun ariaSourceArtistCandidates(seeds:List<AriaSourceArtistSeed>,tag:String,store:String,excluded:Set<String> = emptySet()):List<AriaSourceArtistSeed> =
    seeds.filter{it.route==tag && it.storefront==store && it.id !in excluded}
        .sortedWith(compareBy<AriaSourceArtistSeed>{sourceNameKey(it.name)}.thenBy{it.id})
        .distinctBy{it.id}.take(12)

internal fun ariaSourceArtistShelf(seeds:List<AriaSourceArtistSeed>,rows:List<AppleMusicWebItem>,market:String):HomeShelf? {
    val accepted=rows.filter{it.kind==AppleMusicWebKind.ARTIST && it.storefront==market}
        .groupBy{it.id}.mapNotNull{(id,group)->group.distinct().singleOrNull()?.let{id to it}}.toMap()
    val cards=seeds.filter{it.storefront==market}.distinctBy{it.id}.take(12).mapNotNull{s->
        val row=accepted[s.id]?:return@mapNotNull null
        if(sourceNameKey(row.title)!=sourceNameKey(s.name))return@mapNotNull null
        val route=AppleMusicWebNativeRoute.parse(row.scopedId)?:return@mapNotNull null
        ShelfItem(row.title,"",safeAppleArtwork(appleMusicWebArtworkUrl(row.artworkUrl)),null,
            route.browseId,appleStoreUrl=appleMusicWebVerifiedStoreUrl(row))
    }
    return cards.takeIf{it.isNotEmpty()}?.let{HomeShelf("Artistas relacionados",it,
        catalogRole=CatalogShelfRole.GENRE_FEATURED_ARTISTS)}
}

/** Preserve previous editorial results, generation exclusions and paging. */
internal fun withAriaSourceArtists(page:AmsEditorialPage,shelf:HomeShelf):AmsEditorialPage {
    val known=page.shelves.flatMap{it.items}.mapNotNull{it.browseId}.toSet()+page.rejectedIds
    val extra=shelf.items.filter{it.browseId!=null && it.browseId !in known}
    if(extra.isEmpty())return page
    val existing=page.shelves.indexOfFirst{it.catalogRole==CatalogShelfRole.GENRE_FEATURED_ARTISTS}
    val merged=if(existing<0)page.shelves+shelf.copy(items=extra)
        else page.shelves.mapIndexed{i,old->if(i==existing)old.copy(items=(old.items+extra).distinctBy{it.browseId}.take(24))else old}
    return page.copy(shelves=merged)
}
