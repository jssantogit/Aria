package com.music.aria.ui

import com.music.aria.data.providers.MusicFeature

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.metadata.AriaPopularity
import com.music.aria.data.catalog.metadata.AriaPopularityMemo
import com.music.aria.data.catalog.metadata.AriaGenrePageSession
import com.music.aria.data.catalog.metadata.AriaAuthorialGenreSession
import com.music.aria.data.catalog.metadata.AriaSignedAuthorialCatalog
import com.music.aria.data.catalog.metadata.AriaSignedPlaylistDescriptor
import com.music.aria.data.catalog.metadata.AriaSignedStationDescriptor
import com.music.aria.data.catalog.metadata.AriaPagedCatalogPage
import com.music.aria.data.catalog.metadata.AriaPagedCursor
import com.music.aria.data.catalog.metadata.MusicBrainzIndexAndroidRuntime
import com.music.aria.data.catalog.metadata.musicBrainzNativeGenreId
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import com.music.aria.ui.screens.DiscogsNativeReleaseSearchRow
import com.music.aria.ui.screens.DiscogsNativeArtistSearchRow
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.concurrent.atomic.AtomicBoolean

internal const val ARIA_PAGED_MODULE_PREFIX="aria-paged:"
internal const val ARIA_VISIBLE_PAGE_SIZE=20
internal const val ARIA_GLOBAL_CATALOG_TAG="aria-index:global"
internal const val ARIA_GLOBAL_CATALOG_TILE="aria-index:catalog"
internal val ariaGlobalCatalogGenre=CanonicalExploreGenre(ARIA_GLOBAL_CATALOG_TAG,"Catálogo completo",rootEligible=false)
internal val ariaGlobalCatalogCard=ShelfItem("Catálogo completo","",null,null,ARIA_GLOBAL_CATALOG_TILE)
private data class PagedGenreKind(val kind:String)
private val pagedKinds=listOf("artists","albums","singles_eps","tracks","related_releases","related_artists","discogs_titles").map(::PagedGenreKind)
private val editorialKinds=listOf("launches","artists","editorial_albums","editorial_singles_eps","tracks","related_releases","related_artists","discogs_titles","compilations","live","remixes","reissues").map(::PagedGenreKind)
private val globalKinds=listOf("artists","release_groups","recordings","official_editions","discogs_artists","discogs_releases","discogs_titles").map(::PagedGenreKind)
internal fun ariaGenreInitialKinds(global:Boolean,editorial:Boolean,nativeFormats:Boolean=false):List<String> =
    (if(global)globalKinds else if(editorial)editorialKinds else pagedKinds).map{it.kind}+
        (if(!global&&editorial&&nativeFormats)listOf("discogs_compilations","discogs_live","discogs_remixes","discogs_reissues")else emptyList())
private data class GenreDisplayGroup(
    val key:String,val title:String,val role:CatalogShelfRole,val roles:Set<CatalogShelfRole>,
    val kinds:Set<String>,val subtitle:String="",
)
private fun group(key:String,title:String,role:CatalogShelfRole,kinds:Set<String>,vararg aliases:CatalogShelfRole,subtitle:String="")=
    GenreDisplayGroup(key,title,role,setOf(role)+aliases,kinds,subtitle)
private val genreGroups=listOf(
    group("launch","Lançamentos",CatalogShelfRole.GENRE_RELEASES,setOf("launches")),
    group("artists","Artistas",CatalogShelfRole.GENRE_FEATURED_ARTISTS,setOf("artists"),
        CatalogShelfRole.GENRE_STYLE_ARTISTS,CatalogShelfRole.GENRE_MEMBER_ARTISTS,CatalogShelfRole.GENRE_EMERGING_ARTISTS,
        CatalogShelfRole.GENRE_PLAYLIST_ARTISTS,CatalogShelfRole.GENRE_STYLE_ALBUM_ARTISTS),
    group("albums","Álbuns",CatalogShelfRole.GENRE_ALBUMS,setOf("albums","editorial_albums"),CatalogShelfRole.GENRE_STYLE_ALBUMS),
    group("singles","Singles e EPs",CatalogShelfRole.GENRE_SINGLES_EPS,setOf("singles_eps","editorial_singles_eps")),
    group("essentials","Essenciais",CatalogShelfRole.GENRE_ESSENTIAL_ALBUMS,emptySet(),CatalogShelfRole.GENRE_ARTIST_ESSENTIALS,CatalogShelfRole.GENRE_EDITORIAL_ALBUMS),
    group("playlists","Playlists",CatalogShelfRole.GENRE_PLAYLISTS,emptySet(),CatalogShelfRole.GENRE_PUBLIC_PLAYLISTS,CatalogShelfRole.GENRE_ARTIST_PLAYLISTS,
        CatalogShelfRole.GENRE_YEAR_HITS,CatalogShelfRole.GENRE_DECADE_HITS,CatalogShelfRole.GENRE_DEEP_PLAYLISTS,
        CatalogShelfRole.GENRE_SETLISTS,CatalogShelfRole.GENRE_WORLD_PLAYLISTS),
    group("stations","Estações",CatalogShelfRole.GENRE_STATIONS,emptySet()),
    group("spatial","Seleções em áudio espacial",CatalogShelfRole.GENRE_SPATIAL_COLLECTIONS,emptySet()),
    group("tracks","Faixas",CatalogShelfRole.GENRE_STYLE_SONGS,setOf("tracks"),CatalogShelfRole.GENRE_POPULAR_SONGS,
        CatalogShelfRole.GENRE_COMMUNITY_SONGS,CatalogShelfRole.GENRE_FEATURED_SONGS,CatalogShelfRole.GENRE_NEW_SONGS),
    group("discover","Para descobrir",CatalogShelfRole.GENRE_DISCOVERY,setOf("related_releases","related_artists","discogs_titles"),
        CatalogShelfRole.GENRE_MORE,CatalogShelfRole.GENRE_CONTINUATION,CatalogShelfRole.GENRE_STYLE_ALBUM_SONGS,
        CatalogShelfRole.GENRE_ARTIST_RELEASES,CatalogShelfRole.GENRE_PLAYLIST_SONGS,CatalogShelfRole.GENRE_PLAYLIST_ALBUMS,
        CatalogShelfRole.GENRE_PLAYLIST_RELEASES),
    group("compilations","Coletâneas",CatalogShelfRole.GENRE_COMPILATIONS,setOf("compilations","discogs_compilations")),
    group("live","Ao vivo",CatalogShelfRole.GENRE_LIVE_ALBUMS,setOf("live","discogs_live")),
    group("remixes","Remixes",CatalogShelfRole.GENRE_REMIXES,setOf("remixes","discogs_remixes")),
    group("reissues","Reedições",CatalogShelfRole.GENRE_REISSUES,setOf("reissues","discogs_reissues")),
    group("upcoming","Em breve",CatalogShelfRole.GENRE_COMING_SOON,emptySet()),
).also { require(it.map { group -> group.key } == AriaSectionComposer.genreOrder) }
private val globalGroups=listOf(
    group("global-artists","Artistas",CatalogShelfRole.GENRE_FEATURED_ARTISTS,setOf("artists","discogs_artists")),
    group("global-groups","Grupos de lançamentos",CatalogShelfRole.GENRE_ALBUMS,setOf("release_groups")),
    group("global-recordings","Gravações",CatalogShelfRole.GENRE_STYLE_SONGS,setOf("recordings")),
    group("global-editions","Edições",CatalogShelfRole.GENRE_OTHER_RELEASES,setOf("official_editions","discogs_releases")),
    group("global-title-keys","Faixas em edições",CatalogShelfRole.GENRE_INDEX_DISCOGS_TITLES,setOf("discogs_titles")),
)
private fun marker(g:GenreDisplayGroup)=ARIA_PAGED_MODULE_PREFIX+"group:"+g.key
private fun isGlobal(modules:List<AriaPagedGenreModule>)=modules.any{it.route.startsWith("catalog/")}
private fun groupFor(module:AriaPagedGenreModule)=
    (if(module.route.startsWith("catalog/"))globalGroups else genreGroups).singleOrNull{module.kind in it.kinds}
private fun JsonObject.text(k:String)=(get(k) as? JsonPrimitive)?.takeIf{it.isString}?.content
private fun JsonObject.long(k:String)=(get(k) as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull
/** Invalid or foreign optional hints do not invalidate the catalogue row.
 * The parent is an already authenticated Aria Index page; scope is exact. */
internal fun ariaArtworkIdentityHint(value:JsonObject,namespace:String,id:String):com.music.aria.data.model.CatalogArtworkIdentityHint?{
    val hint=value["artwork_identity_hint"] as? JsonObject?:return null
    if(hint.text("scope")!="source_identity_hint_v1"||hint.text("namespace")!=namespace||hint.text("id")!=id)return null
    fun validUuid(raw:String?)=raw?.takeIf{runCatching{java.util.UUID.fromString(it).toString()==it}.getOrDefault(false)}
    if(validUuid(id)==null)return null
    if(namespace=="musicbrainz_recording"){
        if(hint.containsKey("editions"))return null
        val raw=hint["isrcs"] as? JsonArray
        val codes=raw?.takeIf{it.size in 1..4}?.mapNotNull{(it as? JsonPrimitive)?.takeIf{p->p.isString}?.content?.takeIf{code->com.music.aria.data.catalog.metadata.normalizedRecordingIsrc(code)==code}}
            ?.takeIf{it.size==raw?.size&&it.distinct().size==it.size}.orEmpty()
        val album=(hint["recording_album"] as? JsonObject)?.let{r->
            if(r.text("recording_id")!=id||r.text("evidence")!="official_track_in_unique_gtin_edition_same_credit")return@let null
            val edition=validUuid(r.text("edition_id"))?:return@let null
            val gtin=r.text("gtin")?.takeIf{com.music.aria.data.catalog.provider.applemusicweb.appleMusicWebGtin(it)==it}?:return@let null
            val title=r.text("title")?.takeIf{it.isNotBlank()&&it.length<=512&&it.none(Char::isISOControl)}?:return@let null
            val credit=r.text("credit")?.takeIf{it.isNotBlank()&&it.length<=512&&it.none(Char::isISOControl)}?:return@let null
            com.music.aria.data.model.CatalogArtworkEditionHint(edition,gtin,title,credit)
        }
        // A source Front-type nomination is not approval or an image URL.
        // It supplies only the exact edition for the existing live CAA check.
        val caa=(hint["recording_caa"] as? JsonObject)?.let{r->
            if(r.text("recording_id")!=id||r.text("evidence")!="official_recording_occurrence_caa_front_type_candidate")return@let null
            val edition=validUuid(r.text("edition_id"))?:return@let null
            val credit=r.text("credit")?.takeIf{it.isNotBlank()&&it.length<=512&&it.none(Char::isISOControl)}?:return@let null
            com.music.aria.data.model.CatalogRecordingCaaHint(edition,credit)
        }
        if(codes.isEmpty()&&album==null&&caa==null)return null
        return com.music.aria.data.model.CatalogArtworkIdentityHint(namespace,id,isrcs=codes,recordingAlbum=album,recordingCaa=caa)
    }
    if(namespace !in setOf("musicbrainz_release","musicbrainz_release_group"))return null
    val raw=hint["editions"] as? JsonArray?:return null
    if(raw.isEmpty()||raw.size>3||hint.containsKey("isrcs")||hint.containsKey("recording_album")||hint.containsKey("recording_caa"))return null
    val editions=raw.map{
        val row=it as? JsonObject?:return null
        val edition=validUuid(row.text("edition_id"))?:return null
        if(namespace=="musicbrainz_release"&&edition!=id)return null
        val gtin=row.text("gtin")?.takeIf{code->com.music.aria.data.catalog.provider.applemusicweb.appleMusicWebGtin(code)==code}?:return null
        val title=row.text("title")?.takeIf{t->t.isNotBlank()&&t.length<=512}?:return null
        val credit=row.text("credit")?.takeIf{t->t.isNotBlank()&&t.length<=512}?:return null
        com.music.aria.data.model.CatalogArtworkEditionHint(edition,gtin,title,credit)
    }
    if(editions.map{it.gtin}.distinct().size!=editions.size)return null
    return com.music.aria.data.model.CatalogArtworkIdentityHint(namespace,id,editions=editions)
}

internal fun ariaPagedCatalogRow(kind:String,value:JsonObject):CanonicalCatalogSearchRow? {
    val identity=value["identity"] as? JsonObject
    val id=identity?.text("id")?:value.text("id")?:return null
    val title=value.text("title")?.ifBlank{"Sem título"}?:return null
    val type=when(kind){
        "tracks","recordings","videos"->CanonicalSearchKind.RECORDING
        "related_releases"->if(value.text("evidence")=="official_tagged_release_context")CanonicalSearchKind.RECORDING else return null
        "related_artists"->if(value.text("evidence")=="solo_artist_discography_context")CanonicalSearchKind.RECORDING else return null
        "artists"->CanonicalSearchKind.ARTIST
        "albums","singles_eps","other_releases","release_groups"->CanonicalSearchKind.RELEASE_GROUP
        "launches","editorial_albums","editorial_singles_eps","compilations","live","remixes"->
            if(identity?.text("namespace")=="musicbrainz_release_group"&&value.text("editorial_form")==kind)CanonicalSearchKind.RELEASE_GROUP else return null
        "reissues"->if(identity?.text("namespace")=="musicbrainz_release"&&value.text("editorial_form")==kind)CanonicalSearchKind.RELEASE else return null
        "official_editions"->CanonicalSearchKind.RELEASE
        else->return null
    }
    if(identity!=null&&identity.text("namespace")!=when(type){
        CanonicalSearchKind.RECORDING->"musicbrainz_recording"
        CanonicalSearchKind.ARTIST->"musicbrainz_artist"
        CanonicalSearchKind.RELEASE_GROUP->"musicbrainz_release_group"
        CanonicalSearchKind.RELEASE->"musicbrainz_release"
    })return null
    val credit=value.text("credit")
    val year=value.long("first_year")?.takeIf{it in 1..9999}?.toString()?.padStart(4,'0')
    val month=value.long("first_month")
    val day=value.long("first_day")
    val fullDate=if(year!=null&&month!=null&&day!=null&&month in 1L..12L&&day in 1L..31L)
        runCatching{java.time.LocalDate.of(year.toInt(),requireNotNull(month).toInt(),requireNotNull(day).toInt()).toString()}.getOrNull() else null
    if(kind=="launches"&&fullDate==null)return null
    return CanonicalCatalogSearchRow(id,type,title,credit,releaseDate=fullDate?:year,
        releaseKind=value.text("primary_type"),durationMs=value.long("duration_ms")?.takeIf{it>0},
        artistScopeMbid=value.text("lead_artist"),coverGroupMbid=value.text("group_mbid"),
        artworkIdentityHint=if(kind=="videos")null else identity?.text("namespace")?.let{ariaArtworkIdentityHint(value,it,id)})
}
internal fun ariaPagedShelfCard(row:CanonicalCatalogSearchRow)=ShelfItem(
    title=row.title,subtitle=row.subtitle.orEmpty(),thumbnailUrl=null,videoId=null,
    browseId="catalog:${row.kind.name}:${row.musicBrainzId}",recordingDurationMs=row.durationMs,catalogReleaseDate=row.releaseDate,catalogArtworkIdentityHint=row.artworkIdentityHint,
    recordingArtworkReleaseMbid=if(row.kind!=CanonicalSearchKind.RECORDING)null else
        row.artworkIdentityHint?.recordingCaa?.takeIf{amsIndexedArtworkName(it.credit)==amsIndexedArtworkName(row.subtitle)}?.editionId
            ?:row.artworkIdentityHint?.recordingAlbum?.takeIf{amsIndexedArtworkName(it.credit)==amsIndexedArtworkName(row.subtitle)}?.editionId,
)
internal const val ARIA_NATIVE_GENRE_PREFIX="aria-index-discogs:"
internal data class AriaNativeGenreItem(val identity:String,val card:ShelfItem,val release:DiscogsNativeReleaseSearchRow?,val artist:DiscogsNativeArtistSearchRow?=null)
internal fun ariaNativeGenreItem(kind:String,value:JsonObject):AriaNativeGenreItem?{
    val id=value["identity"] as? JsonObject?:return null
    val title=value.text("title")?.ifBlank{"Sem título"}?:return null
    val credit=value.text("credit").orEmpty()
    fun positive(raw:String?)=raw?.toLongOrNull()?.takeIf{it in 1..999_999_999_999L}
    val identity:String
    val release:DiscogsNativeReleaseSearchRow?
    var artist:DiscogsNativeArtistSearchRow?=null
    val subtitle:String
    when(kind){
        "discogs_artists"->{
            if(id.text("namespace")!="discogs_artist"||value.text("evidence")!="native_source_entity")return null
            val aid=positive(id.text("id"))?:return null
            identity="artist:$aid";release=null;artist=DiscogsNativeArtistSearchRow(aid,title);subtitle=""
        }
        "discogs_releases","discogs_compilations","discogs_live","discogs_remixes","discogs_reissues"->{
            if(id.text("namespace")!="discogs_release"||value.text("evidence") !in setOf("native_release_context","native_source_entity"))return null
            if(kind!="discogs_releases"&&(value.text("editorial_form")!=kind||value.text("format_evidence")!="discogs_explicit_format_description"))return null
            val rid=positive(id.text("id"))?:return null
            identity="release:$rid";release=DiscogsNativeReleaseSearchRow(rid,title)
            subtitle=value.text("released")?.takeIf{it.isNotBlank()}.orEmpty()
        }
        "discogs_titles"->{
            if(id.text("namespace")!="discogs_artist_title_key"||value.text("evidence") !in setOf("native_title_key_context_not_recording_identity","native_title_key_not_canonical_recording"))return null
            val aid=positive(id.text("artist_id"))?:return null
            val titleKey=id.text("title_key")?.takeIf{it.isNotBlank()}?:return null
            // This is a native title candidate; even possible_mb_recording is only evidence.
            // Its exact representative release may open, not a fabricated recording.
            identity="title:$aid:$titleKey"
            release=value.long("representative_release")?.takeIf{it in 1..999_999_999_999L}?.let{DiscogsNativeReleaseSearchRow(it,title)}
            subtitle=listOfNotNull(credit.takeIf{it.isNotBlank()},if(release!=null)"Edição de referência" else "Título catalogado").joinToString(" · ")
        }
        else->return null
    }
    val hash=MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
    return AriaNativeGenreItem(identity,ShelfItem(title,subtitle,null,null,ARIA_NATIVE_GENRE_PREFIX+hash),release,artist)
}
internal data class AriaPagedGenreModule(
    val route:String,val kind:String,val rows:List<CanonicalCatalogSearchRow>,val next:AriaPagedCursor?,val total:Int,
    val visibleLimit:Int=ARIA_VISIBLE_PAGE_SIZE,val nativeRows:List<AriaNativeGenreItem> = emptyList(),
    val authorialEvidence:Map<String,AriaAuthorialEvidence> = emptyMap(),
    val facets:Map<String,Set<AriaRecordingFacet>> = emptyMap(),
    val popularity:Map<String,AriaPopularity> = emptyMap(),
){
    private var contextCache:Pair<String,List<AriaAuthorialPlaylist>>?=null
    @Synchronized fun contextPlaylists(label:String):List<AriaAuthorialPlaylist>{
        if(facets.isEmpty())return emptyList()
        contextCache?.takeIf{it.first==label}?.let{return it.second}
        return ariaContextPlaylists(label,this).also{contextCache=label to it}
    }
    val bufferedCount get()=rows.size+nativeRows.size
    // Immutable page buffer: build card objects and exact lookup indexes once,
    // not on every composition, paging decision or artwork completion.
    private val canonicalCards by lazy { rows.map(::ariaPagedShelfCard) }
    val cards:List<ShelfItem> by lazy { canonicalCards+nativeRows.map{it.card} }
    val canonicalIds:Set<String> by lazy { rows.mapTo(HashSet()){it.musicBrainzId} }
    val nativeIds:Set<String> by lazy { nativeRows.mapTo(HashSet()){it.identity} }
    private val canonicalByBrowse by lazy { canonicalCards.zip(rows).associateBy{it.first.browseId} }
    private val nativeByBrowse by lazy { nativeRows.associateBy{it.card.browseId} }
    fun canonicalRow(card:ShelfItem):CanonicalCatalogSearchRow? =
        canonicalByBrowse[card.browseId]?.takeIf{it.first==card}?.second
    fun nativeRow(card:ShelfItem):AriaNativeGenreItem? =
        nativeByBrowse[card.browseId]?.takeIf{it.card==card}
    fun contains(row:CanonicalCatalogSearchRow):Boolean =
        canonicalByBrowse["catalog:${row.kind.name}:${row.musicBrainzId}"]?.second==row
}
internal fun appendAriaPagedModule(existing:AriaPagedGenreModule?,route:String,kind:String,page:AriaPagedCatalogPage):AriaPagedGenreModule?{
    if(existing!=null&&(existing.route!=route||existing.kind!=kind||existing.total!=page.total))return null
    if(kind.startsWith("discogs_")){
        val rows=page.rows.map{ariaNativeGenreItem(kind,it)?:return null}
        val merged=existing?.nativeRows.orEmpty()+rows
        if(rows.map{it.identity}.distinct().size!=rows.size||rows.any{it.identity in existing?.nativeIds.orEmpty()}||merged.size>page.total||page.next==null&&merged.size!=page.total)return null
        return AriaPagedGenreModule(route,kind,emptyList(),page.next,page.total,existing?.visibleLimit?:ARIA_VISIBLE_PAGE_SIZE,merged)
    }
    val rows=page.rows.map{ariaPagedCatalogRow(kind,it)?:return null}
    val merged=existing?.rows.orEmpty()+rows
    if(rows.map{it.musicBrainzId}.distinct().size!=rows.size||rows.any{it.musicBrainzId in existing?.canonicalIds.orEmpty()}||merged.size>page.total)return null
    if(page.next==null&&merged.size!=page.total)return null
    val proofs=page.rows.zip(rows).mapNotNull{(raw,row)->ariaAuthorialEvidence(kind,raw)?.let{row.musicBrainzId to it}}.toMap()
    return AriaPagedGenreModule(route,kind,merged,page.next,page.total,existing?.visibleLimit?:ARIA_VISIBLE_PAGE_SIZE,
        popularity=existing?.popularity.orEmpty(),
        authorialEvidence=existing?.authorialEvidence.orEmpty()+proofs,
        facets=existing?.facets.orEmpty()+if(kind!="tracks")emptyMap() else
            page.rows.zip(rows).mapNotNull{(raw,row)->
                if(row.musicBrainzId !in proofs)null else ariaRecordingFacets(raw).takeIf{it.isNotEmpty()}?.let{row.musicBrainzId to it}
            }.toMap())
}
/** Editorial shelf labels do not carry the provider brand. Item titles are
 * never rewritten, and the original source role remains available for actions. */
private fun neutralShelfLabel(value:String):String=value
    .replace(Regex("(?i)\\b(?:MusicBrainz|Discogs|Apple Music|iTunes|Last\\.fm|ListenBrainz)\\b"),"")
    .replace(Regex("\\s{2,}")," ").trim(' ','·','-',':','–','—','|')
private fun cardKey(card:ShelfItem)=card.browseId?:card.videoId?:card.title+"\u0000"+card.subtitle
private fun moduleCards(m:AriaPagedGenreModule)=m.cards
private fun groupModules(g:GenreDisplayGroup,modules:List<AriaPagedGenreModule>)=modules.filter{groupFor(it)?.key==g.key}
internal fun ariaExplicitEssentialPlaylist(item:ShelfItem):Boolean{
    if(!item.browseId.orEmpty().contains(":playlist:"))return false
    val label=item.title.trim().lowercase(java.util.Locale.ROOT)
    return label.endsWith(": essenciais")||label.endsWith(": essentials")||
        label.endsWith(" essentials")||label.startsWith("essenciais de ")||label.startsWith("essenciais do ")
}
private fun sourceShelves(g:GenreDisplayGroup,base:List<HomeShelf>):List<HomeShelf>{
    val ordinary=base.filter{it.catalogRole in g.roles}
    val playlistRoles=genreGroups.single{it.key=="playlists"}.roles
    val preservePlaylistRoles=playlistRoles - setOf(CatalogShelfRole.GENRE_PLAYLISTS,CatalogShelfRole.GENRE_PUBLIC_PLAYLISTS)
    return when(g.key){
        "essentials"->ordinary+base.filter{it.catalogRole in playlistRoles - preservePlaylistRoles}.mapNotNull{s->
            s.copy(items=s.items.filter(::ariaExplicitEssentialPlaylist)).takeIf{it.items.isNotEmpty()}}
        "playlists"->ordinary.mapNotNull{s->
            val items=if(s.catalogRole in preservePlaylistRoles)s.items else s.items.filterNot(::ariaExplicitEssentialPlaylist)
            s.copy(items=items).takeIf{it.items.isNotEmpty()}}
        else->ordinary
    }
}
/** A display duplicate requires a signed globally unique recording code and
 * the current AMS recording's exact title/credit/duration, not fuzzy names.
 * Ambiguous many-to-many matches and previously committed pairs stay separate. */
internal fun ariaDeduplicateProvenRecordings(cards:List<ShelfItem>,prefix:List<String> = emptyList()):List<ShelfItem>{
    fun folded(s:String)=java.text.Normalizer.normalize(s.trim(),java.text.Normalizer.Form.NFKC)
        .lowercase(java.util.Locale.ROOT).replace(Regex("\\s+")," ")
    val native=cards.filter{card->
        card.browseId?.startsWith("apple_music_web:br:song:")==true&&card.recordingDurationMs?.let{it>0}==true&&
            com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(card.appleStoreUrl,card.browseId)!=null
    }.mapNotNull{card->card.recordingIsrc?.let{com.music.aria.data.catalog.metadata.normalizedRecordingIsrc(it)}?.let{it to card}}
        .groupBy({it.first},{it.second})
    val byMb=linkedMapOf<String,MutableSet<String>>()
    val byNative=linkedMapOf<String,MutableSet<String>>()
    for(card in cards){
        val hint=card.catalogArtworkIdentityHint?:continue
        if(hint.namespace!="musicbrainz_recording"||card.browseId!="catalog:RECORDING:"+hint.id||card.title.isBlank()||card.subtitle.isBlank())continue
        val duration=card.recordingDurationMs?.takeIf{it>0}?:continue
        for(code in hint.isrcs.filter{com.music.aria.data.catalog.metadata.normalizedRecordingIsrc(it)==it}){
            for(other in native[code].orEmpty()){
                val otherDuration=other.recordingDurationMs?:continue
                if(folded(card.title)!=folded(other.title)||folded(card.subtitle)!=folded(other.subtitle)||
                    kotlin.math.abs(duration-otherDuration)>2_000)continue
                val mb=cardKey(card);val ams=cardKey(other)
                byMb.getOrPut(mb){mutableSetOf()}.add(ams);byNative.getOrPut(ams){mutableSetOf()}.add(mb)
            }
        }
    }
    val stable=prefix.toHashSet();val remove=hashSetOf<String>()
    for((mb,targets) in byMb){
        val ams=targets.singleOrNull()?:continue
        if(byNative[ams]?.singleOrNull()!=mb)continue
        if(mb in stable&&ams in stable)continue
        // Native card carries the verified provider action; keep an already
        // published indexed card instead of replacing it on a late arrival.
        remove+=if(mb in stable)ams else mb
    }
    return cards.filter{cardKey(it) !in remove}
}
private fun combinedGroupCards(g:GenreDisplayGroup,base:List<HomeShelf>,modules:List<AriaPagedGenreModule>,prefix:List<String> = emptyList()):List<ShelfItem>{
    // The current native landing has one admitted owner; all authenticated
    // Index projections together are one family. Later multi-provider landings
    // will supply their distinct verified owners to the same pure composer.
    fun actionable(items:List<ShelfItem>)=items.filter{!it.browseId.isNullOrBlank()||!it.videoId.isNullOrBlank()}
    val sources=sourceShelves(g,base).flatMap{
        val cards=actionable(it.items)
        val authorial=cards.filter{card->card.browseId.orEmpty().let{route->route.startsWith(ARIA_AUTHORIAL_PLAYLIST_PREFIX)||route.startsWith(ARIA_STATION_PREFIX)}}
        val ytm=cards.filter{it.browseId.orEmpty().startsWith("youtube_music:")}
        listOf(
            AriaSectionContribution("native-landing",AriaContributionChannel.LIVE,cards-authorial.toSet()-ytm.toSet()),
            AriaSectionContribution("ytm-editorial",AriaContributionChannel.LIVE,ytm),
            AriaSectionContribution("aria-editorial",AriaContributionChannel.INDEX,authorial),
        )
    }+groupModules(g,modules).map{
        AriaSectionContribution("signed-index",AriaContributionChannel.INDEX,actionable(moduleCards(it)))
    }
    val out=AriaSectionComposer.compose(g.key,sources,::cardKey)
    // Complete dates are ordered before the initial publication. Later arrivals
    // still respect the committed visible prefix rather than jumping the scroll.
    fun date(card:ShelfItem)=card.catalogReleaseDate?.let{runCatching{java.time.LocalDate.parse(it)}.getOrNull()}
    return when(g.key){
        "launch"->out.sortedWith(compareByDescending<ShelfItem>{date(it)})
        "upcoming"->out.sortedWith(compareBy<ShelfItem>{date(it)==null}.thenBy{date(it)})
        "tracks","discover"->ariaDeduplicateProvenRecordings(out,prefix)
        else->out
    }
}
private fun visibleLimit(g:GenreDisplayGroup,modules:List<AriaPagedGenreModule>,limits:Map<String,Int>)=
    maxOf(limits[g.key]?:ARIA_VISIBLE_PAGE_SIZE,groupModules(g,modules).maxOfOrNull{it.visibleLimit}?:ARIA_VISIBLE_PAGE_SIZE)
/** Preserve only previously published visible identities that are still
 * eligible. Late sources and continuation pages can fill the new suffix but
 * cannot reshuffle already exposed cards. Always use current card objects,
 * so refreshed artwork and revoked source rows are not retained. */
internal fun ariaGenreVisiblePrefix(shelves:List<HomeShelf>):Map<String,List<String>> =
    shelves.mapNotNull{ shelf ->
        val marker=shelf.moreBrowseId?.takeIf{it.startsWith(ARIA_PAGED_MODULE_PREFIX+"group:")}?:return@mapNotNull null
        marker to shelf.items.map(::cardKey)
    }.toMap()
private fun preserveVisiblePrefix(cards:List<ShelfItem>,prefix:List<String>):List<ShelfItem>{
    if(prefix.isEmpty())return cards
    val current=cards.associateBy(::cardKey)
    val retained=prefix.mapNotNull(current::get)
    val seen=retained.mapTo(HashSet(),::cardKey)
    return retained+cards.filter{seen.add(cardKey(it))}
}
internal fun ariaPagedGenreShelves(base:List<HomeShelf>,modules:List<AriaPagedGenreModule>,limits:Map<String,Int> = emptyMap(),
    visiblePrefix:Map<String,List<String>> = emptyMap()):List<HomeShelf>{
    val groups=if(isGlobal(modules))globalGroups else genreGroups
    val result=mutableListOf<HomeShelf>();val seen=HashSet<String>()
    for(g in groups){
        val native=sourceShelves(g,base)
        val raw=combinedGroupCards(g,base,modules,visiblePrefix[marker(g)].orEmpty())
        val destination=marker(g)
        val committed=visiblePrefix[destination].orEmpty().toSet()
        val cards=if(g.key in setOf("discover","spatial"))raw.filter{cardKey(it) !in seen||cardKey(it) in committed}else raw
        if(cards.isEmpty())continue
        val old=native.firstOrNull()
        val limit=visibleLimit(g,modules,limits)
        // Keep one native continuation if no index exists; never retag its
        // actions as a different provider or synthesize a latest ranking.
        // Only visible cards can suppress a new discovery. A buffered row
        // outside the displayed window must not hide an independent shelf.
        val shown=preserveVisiblePrefix(cards,visiblePrefix[destination].orEmpty()).take(limit)
        seen.addAll(shown.map(::cardKey))
        val subtitle=g.subtitle
        result+=HomeShelf(g.title,shown,subtitle,destination,old?.moreParams,g.role)
    }
    // Unknown legacy editorial modules are retained (not silently discarded)
    // after known core sections, and navigation always remains last.
    val known=groups.flatMap{it.roles}.toSet()
    result+=base.filter{it.catalogRole !in known&&it.catalogRole !in setOf(CatalogShelfRole.GENRE_RELATIONS,
        CatalogShelfRole.GENRE_OTHER_RELEASES,CatalogShelfRole.GENRE_INDEX_VIDEOS) &&
        it.title.trim().lowercase(java.util.Locale.ROOT) !in setOf("outros lançamentos","vídeos","clipes")}
        .mapNotNull{old->val cards=old.items.filter{seen.add(cardKey(it))};if(cards.isEmpty())null else old.copy(title=neutralShelfLabel(old.title).ifBlank{"Para descobrir"},subtitle="",items=cards)}
    // Navigation is independent of editorial deduplication. A child can be
    // named like its sibling, but the same route should only be shown once.
    val children=HashSet<String>()
    result+=base.filter{it.catalogRole==CatalogShelfRole.GENRE_RELATIONS}.mapNotNull{section->
        val links=section.items.filter{card->
            val route=card.browseId
            !route.isNullOrBlank() && children.add(route)
        }
        if(links.isEmpty()) null else section.copy(items=links)
    }
    return result
}
/** Restore the exact provider-owned shelf role for action routing even after
 * multiple source modules share a single neutral catalogue heading. */
internal fun ariaGenreOriginalShelf(base:List<HomeShelf>,display:HomeShelf,item:ShelfItem):HomeShelf?{
    val key=display.moreBrowseId?.removePrefix(ARIA_PAGED_MODULE_PREFIX+"group:")
    val g=genreGroups.singleOrNull{it.key==key}?:genreGroups.singleOrNull{it.title==display.title}
    val candidates=if(g!=null)sourceShelves(g,base)else base.filter{it.catalogRole==display.catalogRole}
    return candidates.firstOrNull{item in it.items}
}
/** Module paging is still routed to the original live provider role. */
internal fun ariaGenreNativePagingRole(base:List<HomeShelf>,displayRole:CatalogShelfRole,available:Set<CatalogShelfRole>):CatalogShelfRole?{
    val g=genreGroups.singleOrNull{displayRole in it.roles}
    return if(g==null)base.firstOrNull{it.catalogRole in available&&it.catalogRole==displayRole}?.catalogRole else sourceShelves(g,base).firstOrNull{it.catalogRole in available}?.catalogRole?:available.firstOrNull{it in g.roles}
}
internal fun ariaGenreDisplayedPagingRoles(base:List<HomeShelf>,display:List<HomeShelf>,available:Set<CatalogShelfRole>):Set<CatalogShelfRole> =
    display.mapNotNull{it.catalogRole?.takeIf{role->ariaGenreNativePagingRole(base,role,available)!=null}}.toSet()
internal fun ariaGenreNativeRoleForMarker(base:List<HomeShelf>,destination:String,available:Set<CatalogShelfRole>):CatalogShelfRole?{
    val g=genreGroups.singleOrNull{marker(it)==destination}?:return null
    return ariaGenreNativePagingRole(base,g.role,available)
}
internal fun ariaPagedGenreHasMore(base:List<HomeShelf>,module:AriaPagedGenreModule):Boolean{
    val g=groupFor(module)?:return false
    return module.next!=null||combinedGroupCards(g,base,listOf(module)).size>module.visibleLimit
}
private fun eligibleCount(g:GenreDisplayGroup,base:List<HomeShelf>,modules:List<AriaPagedGenreModule>,
    limits:Map<String,Int>,prefix:Map<String,List<String>>):Int{
    val cards=combinedGroupCards(g,base,modules,prefix[marker(g)].orEmpty())
    if(g.key !in setOf("discover","spatial"))return cards.size
    val earlier=genreGroups.takeWhile{it.key!=g.key}.flatMap{
        preserveVisiblePrefix(combinedGroupCards(it,base,modules,prefix[marker(it)].orEmpty()),prefix[marker(it)].orEmpty()).take(visibleLimit(it,modules,limits))
    }.mapTo(HashSet(),::cardKey)
    val committed=prefix[marker(g)].orEmpty().toSet()
    return cards.count{cardKey(it) !in earlier||cardKey(it) in committed}
}
private fun groupHasMore(g:GenreDisplayGroup,base:List<HomeShelf>,modules:List<AriaPagedGenreModule>,limits:Map<String,Int>,prefix:Map<String,List<String>>):Boolean=
    groupModules(g,modules).any{it.next!=null}||eligibleCount(g,base,modules,limits,prefix)>visibleLimit(g,modules,limits)
internal fun ariaGenreRequiresFetch(eligible:Int,nextLimit:Int,hasCursor:Boolean):Boolean=hasCursor&&eligible<nextLimit
internal fun ariaGenreNativeUniqueCount(base:List<HomeShelf>,role:CatalogShelfRole):Int{
    val group=genreGroups.singleOrNull{role in it.roles}?:return 0
    return combinedGroupCards(group,base,emptyList()).size
}
internal fun ariaAdvanceVisibleLimit(limit:Int):Int=(limit.toLong()+ARIA_VISIBLE_PAGE_SIZE).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
internal fun ariaGenreLanding(base:CatalogGenreDisplay,modules:List<AriaPagedGenreModule>,own:List<HomeShelf>,
    limits:Map<String,Int>,prefix:Map<String,List<String>>):CatalogGenreDisplay{
    val native=(base.state as? UiState.Success)?.data
    if(native==null && modules.isEmpty() && own.isEmpty())return base
    return base.copy(state=UiState.Success(ariaPagedGenreShelves(native.orEmpty()+own,modules,limits,prefix)))
}
internal class AriaPagedGenreUiState(private val tag:String?,private val scope:CoroutineScope,private val overlap:AriaGenreOverlap=AriaGenreOverlap(),
    private val countryReady:()->Boolean={false}){
    var hasPopularity by mutableStateOf(false)
        private set
    // Never block the initial genre render. Only enrich the same signed session.
    private fun measure(owner:AriaGenrePageSession,module:AriaPagedGenreModule,offset:Int){
        if(module.authorialEvidence.isEmpty())return
        val ids=module.rows.drop(offset).map{it.musicBrainzId}.filter{it in module.authorialEvidence}.distinct()
        if(ids.isEmpty())return
        scope.launch{
            if(!current() || session!==owner)return@launch
            val listens=withContext(Dispatchers.IO){AriaPopularityMemo.listens(ids)}
            if(!current() || session!==owner)return@launch
            modules=modules.map{m->
                if(m.route!=module.route)m else {
                    val codes=m.rows.mapNotNull{r->
                        val hint=r.artworkIdentityHint?:return@mapNotNull null
                        if(hint.namespace!="musicbrainz_recording" || hint.id!=r.musicBrainzId)return@mapNotNull null
                        hint.isrcs.distinct().singleOrNull()?.let{r.musicBrainzId to it}
                    }.toMap()
                    val frequencies=codes.values.groupingBy{it}.eachCount()
                    val updated=m.authorialEvidence.keys.mapNotNull{id->
                        val native=codes[id]?.takeIf{frequencies[it]==1}?.let{AriaPopularityMemo.native(it)}?:AriaPopularity()
                        val metrics=native.copy(listenBrainz=listens[id]?:m.popularity[id]?.listenBrainz)
                        if(metrics==AriaPopularity())null else id to metrics
                    }.toMap()
                    if(updated.isNotEmpty())hasPopularity=true
                    if(updated==m.popularity)m else m.copy(popularity=updated)
                }
            }
        }
    }
    private fun withOverlap(m:AriaPagedGenreModule):AriaPagedGenreModule{
        val owner=signedOwner?:return m
        if(tag==null || m.kind!="tracks" || !owner.isCurrent() || signedSegment==null ||
            ariaGenreTrackSegment(m.route)!=signedSegment)return m
        return overlap.include(owner.generation+":"+owner.revision,canonicalMusicBrainzGenreLabel(tag)?:tag,m)
    }
    private val alive=AtomicBoolean(true)
    private var session:AriaGenrePageSession?=null
    private var signedOwner:AriaSignedAuthorialCatalog?=null
    private var signedSegment:String?=null
    private var signedDescriptors by mutableStateOf<List<AriaSignedPlaylistDescriptor>>(emptyList())
    private var stationDescriptor by mutableStateOf<AriaSignedStationDescriptor?>(null)
    private var signedCursor by mutableStateOf<AriaPagedCursor?>(null)
    private var signedTotal=0
    private fun clearSigned(){signedOwner=null;signedSegment=null;signedDescriptors=emptyList();stationDescriptor=null;signedCursor=null;signedTotal=0}
    var globalReady by mutableStateOf(false);private set
    private var globalError by mutableStateOf(false)
    private var preparing by mutableStateOf(false)
    private var modules by mutableStateOf<List<AriaPagedGenreModule>>(emptyList())
    private var limits by mutableStateOf<Map<String,Int>>(emptyMap())
    private val busy=mutableSetOf<String>()
    private var hiddenDiscoveryAttempts=0
    // Committed only after a successful composition, and never used to
    // authorize rows: derive always intersects with currently admitted data.
    private var visiblePrefix:Map<String,List<String>> = emptyMap()
    fun commitVisible(display:CatalogGenreDisplay){
        val data=(display.state as? UiState.Success)?.data?:return
        if(alive.get())visiblePrefix=ariaGenreVisiblePrefix(data)
    }
    fun close(){alive.set(false);session=null;clearSigned();modules=emptyList();limits=emptyMap();visiblePrefix=emptyMap();busy.clear();globalReady=false}
    fun current()=alive.get()&&session?.isCurrent()==true
    suspend fun prepare(){
        if(!alive.get()||preparing)return
        preparing=true;globalError=false
        try{
            val owner=ProviderRuntime.gateOrNull()?:return
            val lease=acquireMusicBrainzIndexGenreDiscoveryLease(owner)?:run{MusicBrainzIndexAndroidRuntime.staticStatus("discovery_not_authorized");return}
            fun permitted()=alive.get()&&lease.isCurrent()&&ProviderRuntime.gateOrNull()===owner
            val cfg=MusicBrainzIndexAndroidRuntime.current()?:run{MusicBrainzIndexAndroidRuntime.staticStatus("trust_anchor_unavailable");return}
            val global=tag==ARIA_GLOBAL_CATALOG_TAG
            var readyStatic=false
            val candidate=withContext(Dispatchers.IO){
                if(global){
                    val index=cfg.prepareStaticMetadata(::permitted)?:return@withContext null
                    object:AriaGenrePageSession{
                        override fun isCurrent()=index.isCurrent()
                        override fun route(nativeId:String?,exactLabel:String?,kind:String)="catalog/$kind"
                        override fun page(route:String,cursor:AriaPagedCursor?):AriaPagedCatalogPage? =
                            if(route.startsWith("catalog/"))index.catalog(route.removePrefix("catalog/"),cursor)else null
                    }
                }else{
                    val static=cfg.prepareStaticGenre(::permitted)
                    readyStatic=static!=null
                    if(static!=null)static else cfg.preparePagedCandidate(::permitted)
                }
            }?:return
            if(!permitted())return
            // A replacement session may represent a different signed index
            // generation. Never carry buffered rows, cursors or order across it.
            if(session!=null&&session!==candidate){
                modules=emptyList();limits=emptyMap();visiblePrefix=emptyMap();hiddenDiscoveryAttempts=0;clearSigned()
            }
            session=candidate
            if(tag==null){
                // Only advertise the complete catalogue after authenticating
                // the independently signed static channel (not the legacy v1 pin).
                globalReady=readyStatic&&permitted()
                return
            }
            val nativeId=if(global)null else musicBrainzNativeGenreId(tag)
            val kinds=ariaGenreInitialKinds(global,candidate.editorialGenreV1,candidate.discogsFormatV1)
            suspend fun readFirst(kind:String):AriaPagedGenreModule?=withContext(Dispatchers.IO){
                if(!permitted()||!candidate.isCurrent())return@withContext null
                val route=candidate.route(nativeId,if(global)null else canonicalMusicBrainzGenreLabel(tag)?:tag,kind)?:return@withContext null
                val page=candidate.page(route)?:return@withContext null
                appendAriaPagedModule(null,route,kind,page)?.takeIf{it.bufferedCount>0}
            }
            fun publish(m:AriaPagedGenreModule?){
                if(m!=null&&current()&&session===candidate){
                    modules=modules.filterNot{it.route==m.route}+withOverlap(m)
                    if(!global)measure(candidate,m,0)
                }
            }
            // First show releases/artists rather than blocking them behind
            // the largest recording family. Then admit at most two typed
            // page reads at once, under the same signed generation and lease.
            for(kind in kinds.take(2)){
                if(!current())return
                publish(readFirst(kind))
            }
            if(!global&&candidate is AriaAuthorialGenreSession){
                val segment=candidate.route(nativeId,canonicalMusicBrainzGenreLabel(tag)?:tag,"tracks")
                    ?.let(::ariaGenreTrackSegment)
                if(segment!=null){
                    val result=withContext(Dispatchers.IO){
                        val owner=candidate.authorial()?:return@withContext null
                        val page=owner.playlists(segment)
                        val station=if(!musicAllowed(MusicFeature.STATIONS))null else owner.genreStation(segment,canonicalMusicBrainzGenreLabel(tag)?:tag)
                        Triple(owner,page,station)
                    }
                    if(result!=null&&current()&&session===candidate&&result.first.isCurrent()){
                        signedOwner=result.first;signedSegment=segment
                        signedDescriptors=result.second?.rows.orEmpty();signedCursor=result.second?.next;signedTotal=result.second?.total?:0
                        stationDescriptor=result.third
                        modules=modules.map(::withOverlap)
                    }
                }
            }
            for(chunk in kinds.drop(2).chunked(2)){
                if(!current())return
                val results=coroutineScope{chunk.map{kind->async{readFirst(kind)}}.awaitAll()}
                if(!current()||session!==candidate)return
                results.forEach(::publish)
            }
        }finally{
            preparing=false
            if(tag==ARIA_GLOBAL_CATALOG_TAG&&modules.isEmpty())globalError=true
        }
    }
    fun retry(){
        if(preparing||!alive.get())return
        scope.launch{prepare()}
    }
    fun derive(base:CatalogGenreDisplay):CatalogGenreDisplay{
        if(tag==ARIA_GLOBAL_CATALOG_TAG){
            val state=when{
                current()&&modules.isNotEmpty()->UiState.Success(ariaPagedGenreShelves(emptyList(),modules,limits,visiblePrefix))
                globalError->UiState.Error("Catálogo do índice indisponível.")
                else->UiState.Loading
            }
            return CatalogGenreDisplay(state,null)
        }
        val active=current()
        return ariaGenreLanding(base,if(active)modules else emptyList(),if(active)ownShelves()else emptyList(),limits,visiblePrefix)
    }
    private fun ownShelves():List<HomeShelf> =listOfNotNull(ownShelf(),
        stationDescriptor?.takeIf{current()&&signedOwner?.isCurrent()==true&&musicAllowed(MusicFeature.STATIONS)}?.let{
            HomeShelf("Estações",listOf(ariaSignedStationCard(it)),catalogRole=CatalogShelfRole.GENRE_STATIONS)
        })
    fun openStation(card:ShelfItem,visibleTag:String):AriaStationRequest?{
        if(tag!=visibleTag||!current()||signedOwner?.isCurrent()!=true||!musicAllowed(MusicFeature.STATIONS))return null
        val segment=signedSegment?:return null
        val d=stationDescriptor?.takeIf{ariaSignedStationCard(it)==card}?:return null
        return AriaStationRequest.Genre(segment,d)
    }
    private fun ownShelf():HomeShelf? {
        if(!current() || signedOwner?.isCurrent()==false)return null
        val cards=signedDescriptors.map(::ariaSignedPlaylistCard)+authorialPlaylists().map{it.card}
        return cards.takeIf{it.isNotEmpty()}?.let{HomeShelf("Playlists",it,catalogRole=CatalogShelfRole.GENRE_PLAYLISTS)}
    }
    private fun authorialPlaylists():List<AriaAuthorialPlaylist>{
        if(tag==null||tag==ARIA_GLOBAL_CATALOG_TAG||!current())return emptyList()
        if(signedOwner?.isCurrent()==false || signedCursor!=null)return emptyList()
        val tracks=modules.singleOrNull{it.kind=="tracks"}?:return emptyList()
        if(signedSegment!=null && ariaGenreTrackSegment(tracks.route)!=signedSegment)return emptyList()
        // The three core recipes share exclusions. Never mix independently
        // computed versions of those lists. Period-only pages can coexist.
        val label=canonicalMusicBrainzGenreLabel(tag)?:tag
        val contexts=visibleCountryRecipes(tracks.contextPlaylists(label),countryReady())
        if(signedDescriptors.any{it.recipe==AriaAuthorialRecipe.ESSENTIALS.id || it.recipe==AriaAuthorialRecipe.PANORAMA.id ||
                it.recipe==AriaAuthorialRecipe.DISCOVERY.id})return contexts
        return ariaGenreAuthorialPlaylists(label,modules)+contexts
    }
    fun openAuthorial(card:ShelfItem,visibleTag:String):AriaAuthorialPlaylistHandle?{
        if(tag!=visibleTag||!current())return null
        val owner=session?:return null
        if(signedOwner?.isCurrent()==false)return null
        val d=signedDescriptors.singleOrNull{ariaSignedPlaylistCard(it)==card}
        if(d!=null){
            val source=signedOwner?:return null
            return AriaSignedPlaylistPresentation(source,d).handle{current()&&session===owner&&signedOwner===source}
        }
        val chosen=authorialPlaylists().singleOrNull{it.card==card}?:return null
        return AriaAuthorialPlaylistHandle(chosen){current()&&session===owner&&signedOwner?.isCurrent()!=false&&
            (chosen.recipe !in setOf(AriaAuthorialRecipe.PANORAMA,AriaAuthorialRecipe.ESSENTIALS,AriaAuthorialRecipe.DISCOVERY) ||
                signedDescriptors.none{it.recipe==AriaAuthorialRecipe.ESSENTIALS.id || it.recipe==AriaAuthorialRecipe.PANORAMA.id||it.recipe==AriaAuthorialRecipe.DISCOVERY.id})}
    }
    fun pagingKeys(base:CatalogGenreDisplay):Set<String> = if(alive.get()){
        val shelves=if(tag==ARIA_GLOBAL_CATALOG_TAG)emptyList()else (base.state as? UiState.Success)?.data.orEmpty()+ownShelves()
        (if(tag==ARIA_GLOBAL_CATALOG_TAG)globalGroups else genreGroups).filter{(it.key=="playlists"&&signedOwner?.isCurrent()==true&&signedCursor!=null)||groupHasMore(it,shelves,if(current())modules else emptyList(),limits,visiblePrefix)}.mapTo(mutableSetOf(),::marker)
    }else emptySet()
    /** A valid cursor must not become unreachable just because the first page
     * overlaps the visible shelves. Bounded background fill, no fake cards. */
    fun hiddenDiscoveryPrimeKey(base:CatalogGenreDisplay):String?{
        if(tag==ARIA_GLOBAL_CATALOG_TAG||!current()||hiddenDiscoveryAttempts>=3)return null
        val group=genreGroups.single{it.key=="discover"}
        val shelves=(base.state as? UiState.Success)?.data.orEmpty()
        if(eligibleCount(group,shelves,modules,limits,visiblePrefix)>0)return null
        return groupModules(group,modules).mapNotNull{it.next?.let{cursor->cursor.route+":"+cursor.page}}
            .takeIf{it.isNotEmpty()}?.joinToString("|")
    }
    fun primeHiddenDiscovery(base:CatalogGenreDisplay){
        if(hiddenDiscoveryPrimeKey(base)==null||"discover" in busy)return
        hiddenDiscoveryAttempts++
        loadNext(ARIA_PAGED_MODULE_PREFIX+"group:discover",base)
    }
    fun row(card:ShelfItem,visibleTag:String):CanonicalCatalogSearchRow? {
        if(visibleTag!=tag||!current())return null
        return modules.asSequence().mapNotNull{it.canonicalRow(card)}.firstOrNull()
    }
    fun isVideo(card:ShelfItem,visibleTag:String):Boolean = visibleTag==tag&&current()&&modules.any{it.kind=="videos"&&it.canonicalRow(card)!=null}
    fun native(card:ShelfItem,visibleTag:String):AriaNativeGenreItem? {
        if(visibleTag!=tag||!current())return null
        return modules.asSequence().mapNotNull{it.nativeRow(card)}.firstOrNull()
    }
    fun contains(row:CanonicalCatalogSearchRow,visibleTag:String):Boolean=
        visibleTag==tag&&current()&&modules.any{it.contains(row)}
    fun nativePagingNeeded(destination:String,base:CatalogGenreDisplay):Boolean{
        val g=genreGroups.singleOrNull{marker(it)==destination}?:return false
        val native=ariaGenreNativeUniqueCount((base.state as? UiState.Success)?.data.orEmpty(),g.role)
        return native<ariaAdvanceVisibleLimit(visibleLimit(g,modules,limits))
    }
    fun revealProviderNext(role:CatalogShelfRole){
        val g=genreGroups.singleOrNull{role in it.roles}?:return
        limits=limits+(g.key to ariaAdvanceVisibleLimit(visibleLimit(g,modules,limits)))
    }
    fun loadNext(destination:String,base:CatalogGenreDisplay){
        if(!alive.get())return
        val g=(if(tag==ARIA_GLOBAL_CATALOG_TAG)globalGroups else genreGroups).singleOrNull{marker(it)==destination}?:return
        val original=if(tag==ARIA_GLOBAL_CATALOG_TAG)emptyList()else (base.state as? UiState.Success)?.data.orEmpty()
        val shelves=original+ownShelves()
        val members=if(current())groupModules(g,modules)else emptyList()
        val oldLimit=visibleLimit(g,modules,limits)
        val limit=ariaAdvanceVisibleLimit(oldLimit)
        if(g.key=="playlists"&&signedOwner?.isCurrent()==true){
            val source=signedOwner?:return
            val segment=signedSegment?:return
            if(!busy.add(g.key))return
            scope.launch{
                try{
                    for(round in 0 until 3){
                        val latest=original+listOfNotNull(ownShelf())
                        if(eligibleCount(g,latest,modules,limits,visiblePrefix)>=limit)break
                        val cursor=signedCursor?:break
                        val page=withContext(Dispatchers.IO){source.playlists(segment,cursor)}?:break
                        if(!current()||!source.isCurrent()||signedOwner!==source||signedCursor!=cursor)return@launch
                        val merged=signedDescriptors+page.rows
                        if(page.total!=signedTotal||merged.size>signedTotal||
                            merged.map{it.id}.distinct().size!=merged.size||((page.next==null)!=(merged.size==signedTotal)))break
                        signedDescriptors=merged;signedCursor=page.next
                    }
                    if(current()&&signedOwner===source&&eligibleCount(g,original+listOfNotNull(ownShelf()),modules,limits,visiblePrefix)>oldLimit)
                        limits=limits+(g.key to limit)
                }finally{busy.remove(g.key)}
            }
            return
        }
        val eligible=eligibleCount(g,shelves,if(current())modules else emptyList(),limits,visiblePrefix)
        if(!ariaGenreRequiresFetch(eligible,limit,members.any{it.next!=null})){
            if(eligibleCount(g,shelves,if(current())modules else emptyList(),limits,visiblePrefix)>oldLimit)
                limits=limits+(g.key to limit)
            return
        }
        if(!busy.add(g.key))return
        val owner=session?:run{busy.remove(g.key);return}
        scope.launch{
            try{
                // A raw page can contain only duplicates of other sources.
                // Follow each authenticated cursor in bounded rounds until the
                // requested visible window has eligible cards, or no progress.
                for(round in 0 until 3){
                    if(eligibleCount(g,shelves,modules,limits,visiblePrefix)>=limit)break
                    var progressed=false
                    for(old in groupModules(g,modules)){
                        val cursor=old.next?:continue
                        if(eligibleCount(g,shelves,modules,limits,visiblePrefix)>=limit)break
                        val page=withContext(Dispatchers.IO){owner.page(old.route,cursor)}?:continue
                        if(!current()||session!==owner)return@launch
                        val latest=modules.firstOrNull{it.route==old.route}?:return@launch
                        if(latest!==old && latest.copy(popularity=old.popularity)!=old)return@launch
                        val m=appendAriaPagedModule(latest,old.route,old.kind,page)?:continue
                        modules=modules.map{if(it.route==old.route)withOverlap(m) else it}
                        if(tag!=ARIA_GLOBAL_CATALOG_TAG)measure(owner,m,old.rows.size)
                        progressed=true
                    }
                    if(!progressed)break
                }
                if(!current()||session!==owner)return@launch
                if(eligibleCount(g,shelves,modules,limits,visiblePrefix)>oldLimit)limits=limits+(g.key to limit)
            }finally{busy.remove(g.key)}
        }
    }

}
@Composable
internal fun rememberAriaPagedGenreUiState(tag:String?,visible:Boolean):AriaPagedGenreUiState{
    val policy=ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val credentialRevision=com.music.aria.data.catalog.metadata.AriaIndexCredentialVault.changes.collectAsStateWithLifecycle().value
    val scope=rememberCoroutineScope()
    val overlap=remember(policy,credentialRevision){AriaGenreOverlap()}
    val window=remember{mutableStateOf(false)}
    val state=remember(tag,visible,policy,credentialRevision){AriaPagedGenreUiState(tag?.takeIf{visible},scope,overlap){window.value}}
    val ready=rememberCountryRankingsReady(state.hasPopularity)
    SideEffect{window.value=ready}
    DisposableEffect(state){onDispose{state.close()}}
    LaunchedEffect(state,visible){
        if(visible){
            state.prepare()
            // A temporary initial gateway failure must not permanently leave a
            // visible genre on the legacy shelves. Stop when the session exists
            // or the route is disposed; do not loop endlessly on a logged-out device.
            for(wait in listOf(31_000L,60_000L)){
                if(state.current())break
                if(com.music.aria.data.catalog.metadata.ariaGatewayOrigin()==null)break
                delay(wait)
                if(state.current())break
                state.prepare()
            }
        }
    }
    return state
}
