package com.music.aria.ui

import com.music.aria.data.model.*
import com.music.aria.data.catalog.metadata.*
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.json.*

internal const val ARIA_AUTHORIAL_PLAYLIST_PREFIX="aria_editorial_playlist:"
internal enum class AriaAuthorialEvidence { DIRECT, INFERRED, CONTEXT }

/** Admit only source-proven identity and membership/context; the compiler
 * never infers a genre from a title or treats an association as playback. */
internal fun ariaAuthorialEvidence(kind:String,raw:JsonObject):AriaAuthorialEvidence? {
    fun text(o:JsonObject,k:String)= (o[k] as? JsonPrimitive)?.takeIf{it.isString}?.content
    fun n(k:String)= (raw[k] as? JsonPrimitive)?.intOrNull?:0
    if(raw.containsKey("is_video") && (raw["is_video"] as? JsonPrimitive)?.booleanOrNull!=false)return null
    val identity=raw["identity"] as? JsonObject?:return null
    val id=text(identity,"id")?:return null
    if(text(identity,"namespace")!="musicbrainz_recording"||
        runCatching{UUID.fromString(id).toString()==id}.getOrDefault(false)==false||
        text(raw,"title").isNullOrBlank()||text(raw,"credit").isNullOrBlank())return null
    val evidence=text(raw,"evidence")?:return null
    return when {
        kind=="tracks"&&evidence in setOf("direct_recording_membership","musicbrainz_signed_community_tag")&&
            (n("direct_votes")>0||n("prior_confirmed")>0)->AriaAuthorialEvidence.DIRECT
        kind=="tracks"&&evidence.startsWith("inferred_from_")&&
            (n("artist_votes")>0||n("artist_support")>0||n("source_votes")>0)&&
            text(raw,"inferred_artist_mbid")?.let{runCatching{UUID.fromString(it).toString()==it}.getOrDefault(false)}==true->AriaAuthorialEvidence.INFERRED
        kind=="related_releases"&&evidence=="official_tagged_release_context"->AriaAuthorialEvidence.CONTEXT
        kind=="related_artists"&&evidence=="solo_artist_discography_context"->AriaAuthorialEvidence.CONTEXT
        else->null
    }
}

internal data class AriaAuthorialCandidate(val row:CanonicalCatalogSearchRow,val evidence:AriaAuthorialEvidence,val popularity:AriaPopularity=AriaPopularity())
internal enum class AriaAuthorialRecipe(val id:String) { PANORAMA("genre_panorama"), DISCOVERY("genre_discovery"), YEAR("genre_year"), DECADE("genre_decade"), GLOBAL_YEAR("global_year"), GLOBAL_DECADE("global_decade"), ARTIST_PANORAMA("artist_panorama"), ARTIST_COLLABORATIONS("artist_collaborations"), ARTIST_YEAR("artist_year"), ARTIST_DECADE("artist_decade"), ARTIST_DISCOVERY("artist_discovery"),
    ARTIST_ESSENTIALS("artist_essentials"),
    ARTIST_DEEP_CUTS("artist_deep_cuts"),
    ARTIST_CAREER("artist_career"),
    ARTIST_GUEST("artist_guest"),
    ARTIST_LIVE("artist_live"),
    ARTIST_ACOUSTIC("artist_acoustic"),
    ARTIST_REMIXES("artist_remixes"),
    ARTIST_INFLUENCES("artist_influences"),
    ARTIST_RELATED("artist_related"),
    ESSENTIALS("genre_essentials"), COUNTRY("country_artists"), SCENE("scene"), CROSSOVER("genre_intersection"),
    INSTRUMENTAL("instrumental"), ACOUSTIC("acoustic"), MOOD("mood"), ACTIVITY("context_activity")
}
internal data class AriaRecordingFacet(val recipe:AriaAuthorialRecipe,val value:String,val peerRoute:String?=null)

/** Keep evidence attached to one signed recording. Never infer a tag from
 * the title, release territory, tempo or another member of the playlist. */
internal fun ariaRecordingFacets(raw:JsonObject):Set<AriaRecordingFacet>{
    fun proven(key:String)=(raw[key] as? JsonPrimitive)?.let{!it.isString && it.booleanOrNull==true}==true
    fun label(element:JsonElement?)=(element as? JsonPrimitive)?.takeIf{it.isString}?.content
        ?.trim()?.takeIf{it.length in 1..64 && it.none(Char::isISOControl)}
    if(raw.containsKey("is_video") && (raw["is_video"] as? JsonPrimitive)?.booleanOrNull!=false)return emptySet()
    return buildSet {
        fun tags(field:String,flag:String,recipe:AriaAuthorialRecipe){
            if(!proven(flag))return
            val items=raw[field] as? JsonArray?:return
            if(items.size>64)return
            for(item in items){
                val text=label(item)?:continue
                if(recipe==AriaAuthorialRecipe.COUNTRY && text !in isoArtistCountries)continue
                add(AriaRecordingFacet(recipe,text))
            }
        }
        tags("artist_countries","country_proven",AriaAuthorialRecipe.COUNTRY)
        tags("scenes","scenes_proven",AriaAuthorialRecipe.SCENE)
        tags("moods","moods_proven",AriaAuthorialRecipe.MOOD)
        tags("activities","activities_proven",AriaAuthorialRecipe.ACTIVITY)
        if(proven("recording_form_proven")){
            val forms=raw["recording_forms"] as? JsonArray
            if(forms?.contains(JsonPrimitive("instrumental"))==true)add(AriaRecordingFacet(AriaAuthorialRecipe.INSTRUMENTAL,"Instrumental"))
            if(forms?.contains(JsonPrimitive("acoustic"))==true)add(AriaRecordingFacet(AriaAuthorialRecipe.ACOUSTIC,"Acústico"))
        }
        val genres=raw["genres"] as? JsonObject
        if(genres!=null && genres.size<=64)for((name,proof) in genres){
            val genre=label(JsonPrimitive(name))?:continue
            if(label(proof) in setOf("direct","predominant","inferred"))
                add(AriaRecordingFacet(AriaAuthorialRecipe.CROSSOVER,genre))
        }
    }
}
private val isoArtistCountries by lazy { Locale.getISOCountries().toSet() }

internal data class AriaAuthorialPlaylist(
    val id:String,val recipe:AriaAuthorialRecipe,val scope:String,
    val revision:String,val title:String,val members:List<CanonicalCatalogSearchRow>,
) {
    val key get()=ARIA_AUTHORIAL_PLAYLIST_PREFIX+id
    val card get()=ShelfItem(title,"Playlist do Aria",null,null,key)
    fun page()=DetailPage(browseId=key,title=title,subtitle="Playlist do Aria",thumbnailUrl=null,
        songs=UiState.Success(emptyList()),type=BrowseType.PLAYLIST)
}

/** Immutable opened revision. The original signed session must still own it. */
internal data class AriaAuthorialPlaylistHandle(val playlist:AriaAuthorialPlaylist,
    val signed:AriaSignedPlaylistPresentation?=null,val authorized:()->Boolean) {
    fun current()=authorized()&&signed?.current()!=false
    // Only local Panorama can seed a station from the exact genre
    // track route. Discovery can include context-only rows and is ineligible.
    fun canSeedGenreStation(seed:CanonicalCatalogSearchRow):Boolean =
        current() && signed==null && playlist.recipe==AriaAuthorialRecipe.PANORAMA &&
            ariaGenreTrackSegment(playlist.scope)!=null && playlist.members.size>1 &&
            playlist.members.any{it===seed}
    // A seed narrows the current collection. Never claim recording similarity
    // from membership, a title, or a shared credit.
    fun stationSeedLabel(seed:CanonicalCatalogSearchRow):String? {
        if(canSeedGenreStation(seed))return "Estação pelo gênero da faixa"
        if(!current())return null
        val source=signed
        if(source!=null){
            val d=source.descriptor
            if(d.memberCount<2 || d.id!=playlist.id || d.recipe!=playlist.recipe.id ||
                d.scope!=playlist.scope || d.revision!=playlist.revision ||
                source.rows.none{it===seed})return null
            return when(playlist.recipe){
                AriaAuthorialRecipe.DECADE,AriaAuthorialRecipe.ARTIST_DECADE,
                AriaAuthorialRecipe.GLOBAL_DECADE->stationDecade()?.let{"Estação da década de $it"}
                AriaAuthorialRecipe.DISCOVERY->null
                else->"Estação desta playlist"
            }
        }
        if(playlist.members.size<2 || playlist.members.none{it===seed} ||
            playlist.id!=ariaAuthorialPlaylistId(playlist.recipe,playlist.scope))return null
        val label=when(playlist.recipe){
            AriaAuthorialRecipe.COUNTRY->"Estação por país dos artistas"
            AriaAuthorialRecipe.SCENE->"Estação desta cena"
            AriaAuthorialRecipe.MOOD->"Estação deste clima"
            AriaAuthorialRecipe.ACTIVITY->"Estação desta atividade"
            else->return null
        }
        val route=playlist.scope.substringBefore(":"+playlist.recipe.id+":")
        if(ariaGenreTrackSegment(route)==null ||
            playlist.scope.substringAfter(":"+playlist.recipe.id+":","").isBlank())return null
        return label
    }
    fun contains(row:CanonicalCatalogSearchRow)=current()&&row in (signed?.rows?:playlist.members)
    /** Whole-play and clicked-row suffix use complete current membership,
     * never the 20-card UI preview. The local playback gate resolves assets. */
    fun playback(clicked:CanonicalCatalogSearchRow?,shuffle:Boolean):AriaAuthorialPlaybackSelection? {
        if(!current()||clicked!=null&&!contains(clicked)||clicked!=null&&shuffle)return null
        val expected=signed?.descriptor?.memberCount?:playlist.members.size
        if(expected !in 1..com.music.aria.playback.CanonicalCollectionIntentPlanner.MAX_INPUT_SIZE)return null
        val source=signed
        if(source!=null){
            synchronized(source){
                var remaining=expected+1
                while(current()&&source.rows.size<expected&&remaining-- > 0){
                    val before=source.rows.size
                    if(!source.load()||source.rows.size<=before)return null
                }
            }
        }
        val rows=(source?.rows?:playlist.members).toList()
        if(!current()||rows.size!=expected||rows.map{it.musicBrainzId}.distinct().size!=rows.size||
            rows.any{it.kind!=CanonicalSearchKind.RECORDING||
                runCatching{UUID.fromString(it.musicBrainzId).toString()==it.musicBrainzId}.getOrDefault(false)==false})return null
        val index=clicked?.let{rows.indexOf(it).takeIf{n->n>=0}?:return null}
        return AriaAuthorialPlaybackSelection(rows,index,shuffle)
    }
}
internal data class AriaAuthorialPlaybackSelection(
    val rows:List<CanonicalCatalogSearchRow>,val selectedIndex:Int?,val shuffle:Boolean,
)
internal fun ariaSignedPlaylistCard(d:AriaSignedPlaylistDescriptor)=ShelfItem(
    d.title,"Playlist do Aria",null,null,ARIA_AUTHORIAL_PLAYLIST_PREFIX+d.id)

/** UI-facing immutable descriptor and verified cumulative member buffer.
 * The host requests metadata only when the user opens or pages this playlist. */
internal class AriaSignedPlaylistPresentation(
    private val owner:AriaSignedAuthorialCatalog,val descriptor:AriaSignedPlaylistDescriptor,
){
    private var buffer:AriaSignedPlaylistBuffer?=null
    @Volatile var rows:List<CanonicalCatalogSearchRow> = emptyList();private set
    fun current()=owner.isCurrent()
    fun hasMore()=current()&&rows.size<descriptor.memberCount
    @Synchronized fun load():Boolean{
        if(!hasMore())return false
        val next=owner.members(descriptor,buffer)?:return false
        val converted=next.members.map{ariaPagedCatalogRow("tracks",it)?:return false}
        if(!current()||converted.take(rows.size)!=rows)return false
        buffer=next;rows=converted
        return true
    }
    /** Read dates only from the validated signed member buffer, never a display caption. */
    @Synchronized fun decadeYears(playlist:AriaAuthorialPlaylist):Map<String,Int>?{
        if(!current() || descriptor.id!=playlist.id || descriptor.revision!=playlist.revision ||
            descriptor.recipe!=playlist.recipe.id || descriptor.scope!=playlist.scope)return null
        val decade=descriptor.scope.substringAfterLast(":decade:","").toIntOrNull()?:return null
        val raw=buffer?.members?:return null
        if(raw.size!=descriptor.memberCount || rows.size!=raw.size)return null
        return raw.mapIndexed{index,member->
            val year=member["original_year"]?.jsonPrimitive?.intOrNull?:return null
            if(year/10*10!=decade || member["year_evidence"]?.jsonPrimitive?.content!="earliest_known_ordinary_group_year")return null
            rows[index].musicBrainzId to year
        }.toMap()
    }
    fun handle(authorized:()->Boolean):AriaAuthorialPlaylistHandle?{
        val recipe=AriaAuthorialRecipe.values().singleOrNull{it.id==descriptor.recipe}?:return null
        val p=AriaAuthorialPlaylist(descriptor.id,recipe,descriptor.scope,descriptor.revision,descriptor.title,emptyList())
        return AriaAuthorialPlaylistHandle(p,this,authorized)
    }
}

private fun uuid5(namespace:UUID,value:String):UUID {
    val h=MessageDigest.getInstance("SHA-1")
    h.update(ByteBuffer.allocate(16).putLong(namespace.mostSignificantBits).putLong(namespace.leastSignificantBits).array())
    val b=h.digest(value.toByteArray(Charsets.UTF_8)).copyOf(16)
    b[6]=((b[6].toInt() and 15) or 80).toByte()
    b[8]=((b[8].toInt() and 63) or 128).toByte()
    val buffer=ByteBuffer.wrap(b)
    return UUID(buffer.long,buffer.long)
}
private val collectionNamespace=uuid5(UUID.fromString("6ba7b810-9dad-11d1-80b4-00c04fd430c8"),"aria.editorial.collection.identity.v1")
internal fun ariaAuthorialPlaylistId(recipe:AriaAuthorialRecipe,scope:String):String =
    uuid5(collectionNamespace,JsonArray(listOf(JsonPrimitive("aria_editorial_playlist"),JsonPrimitive(recipe.id),
        JsonPrimitive(scope))).toString()).toString()
private fun hash(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
    .joinToString(""){"%02x".format(it.toInt() and 255)}
private fun credit(row:CanonicalCatalogSearchRow)=row.subtitle.orEmpty().trim().lowercase(Locale.ROOT)

/** Curatorial preview from actual admitted rows, not a claim of global
 * popularity or a complete historical playlist. Prefer evidence, then
 * diversify displayed credits; never merge different recording IDs by name. */
internal fun composeAriaAuthorialPlaylist(
    recipe:AriaAuthorialRecipe,scope:String,label:String,candidates:List<AriaAuthorialCandidate>,
    exclude:Set<String> = emptySet(),limit:Int=40,
):AriaAuthorialPlaylist? {
    if(scope.isBlank()||label.isBlank()||limit !in 6..100||recipe !in setOf(AriaAuthorialRecipe.PANORAMA,AriaAuthorialRecipe.DISCOVERY))return null
    return composeAdmittedPlaylist(recipe,scope,label,candidates,exclude,limit,false)
}

private fun composeAdmittedPlaylist(recipe:AriaAuthorialRecipe,scope:String,label:String,
    candidates:List<AriaAuthorialCandidate>,exclude:Set<String>,limit:Int,contextual:Boolean):AriaAuthorialPlaylist?{
    val eligible=candidates.filter{it.row.kind==CanonicalSearchKind.RECORDING&&
        it.row.musicBrainzId !in exclude&&credit(it.row).isNotBlank()&&
        when(recipe){
            AriaAuthorialRecipe.PANORAMA->it.evidence!=AriaAuthorialEvidence.CONTEXT
            AriaAuthorialRecipe.DISCOVERY->it.evidence==AriaAuthorialEvidence.CONTEXT
            else->contextual && it.evidence!=AriaAuthorialEvidence.CONTEXT
        }}.distinctBy{it.row.musicBrainzId}
    val counts=mutableMapOf<String,Int>()
    val chosen=mutableListOf<CanonicalCatalogSearchRow>()
    val scores=ariaPopularityScores(eligible.associate{it.row.musicBrainzId to it.popularity})
    // Keep the original rotation only for missing observations. No evidence
    // is never interpreted as zero plays or as an underground discovery.
    fun add(candidate:AriaAuthorialCandidate){
        val artist=credit(candidate.row)
        val count=counts[artist]?:0
        if(count<3 && chosen.size<limit){
            chosen+=candidate.row
            counts[artist]=count+1
        }
    }
    if(scores.isNotEmpty()){
        val observed=eligible.filter{it.row.musicBrainzId in scores}
        observed.sortedWith(compareByDescending<AriaAuthorialCandidate>{
            val score=scores.getValue(it.row.musicBrainzId)
            if(recipe==AriaAuthorialRecipe.DISCOVERY) -kotlin.math.abs(score-0.55) else score
        }.thenBy{it.evidence.ordinal}.thenBy{it.row.musicBrainzId}).forEach(::add)
    }
    if(chosen.size<6){
        for(proof in AriaAuthorialEvidence.values()){
            val groups=eligible.filter{it.evidence==proof && it.row.musicBrainzId !in scores}
                .sortedBy{hash(scope+"|"+it.row.musicBrainzId)}.groupBy{credit(it.row)}
            for(round in 0 until 3)for(rows in groups.values)rows.getOrNull(round)?.let(::add)
        }
    }
    if(chosen.size<6||chosen.map(::credit).distinct().size<2)return null
    val ordered=chosen.take(limit)
    val id=ariaAuthorialPlaylistId(recipe,scope)
    val title=when(recipe){
        AriaAuthorialRecipe.PANORAMA->"Panorama: $label"
        AriaAuthorialRecipe.DISCOVERY->"Descobertas: $label"
        else->if(contextual)label else return null
    }
    return AriaAuthorialPlaylist(id,recipe,scope,hash("aria-recipe-v1|"+ordered.joinToString("|"){it.musicBrainzId}),title,ordered)
}

internal fun ariaAuthorialCandidates(module:AriaPagedGenreModule):List<AriaAuthorialCandidate> =
    module.rows.mapNotNull{r->module.authorialEvidence[r.musicBrainzId]?.let{AriaAuthorialCandidate(r,it,module.popularity[r.musicBrainzId]?:AriaPopularity())}}

// Pick a representative recording per credit before taking a second.
// Direct membership always precedes inferred membership, even for a hit.
private fun genreEssentials(scope:String,label:String,pool:List<AriaAuthorialCandidate>,
    limit:Int):AriaAuthorialPlaylist? {
    if(limit<6 || label.isBlank())return null
    val scores=ariaPopularityScores(pool.associate{it.row.musicBrainzId to it.popularity})
    val members=mutableListOf<CanonicalCatalogSearchRow>()
    val used=mutableMapOf<String,Int>()
    for(proof in listOf(AriaAuthorialEvidence.DIRECT,AriaAuthorialEvidence.INFERRED)){
        val groups=pool.filter{it.evidence==proof}
            .sortedWith(compareByDescending<AriaAuthorialCandidate>{scores[it.row.musicBrainzId]}
                .thenBy{it.row.musicBrainzId}).groupBy{credit(it.row)}
        for(round in 0..2)for((artist,items) in groups){
            if(members.size>=limit)break
            val count=used[artist]?:0
            if(count>=3)continue
            val candidate=items.getOrNull(round)?:continue
            members+=candidate.row
            used[artist]=count+1
        }
    }
    if(members.size<6 || used.size<2)return null
    val recipe=AriaAuthorialRecipe.ESSENTIALS
    return AriaAuthorialPlaylist(ariaAuthorialPlaylistId(recipe,scope),recipe,scope,
        hash("aria-recipe-v1|"+members.joinToString("|"){it.musicBrainzId}),"Essenciais: $label",members)
}

internal fun ariaGenreAuthorialPlaylists(label:String,modules:List<AriaPagedGenreModule>):List<AriaAuthorialPlaylist>{
    val tracks=modules.singleOrNull{it.kind=="tracks"}?:return emptyList()
    val segment=ariaGenreTrackSegment(tracks.route)?:return emptyList()
    val pool=ariaAuthorialCandidates(tracks).filter{it.row.kind==CanonicalSearchKind.RECORDING &&
        it.evidence!=AriaAuthorialEvidence.CONTEXT && credit(it.row).isNotBlank()}
        .distinctBy{it.row.musicBrainzId}
    // Reserve the existing Panorama budget. Never split a sparse page into two thin lists.
    val proposed=genreEssentials(tracks.route,label,pool,minOf(20,pool.size-40))
    fun panorama(exclude:Set<String>)=composeAriaAuthorialPlaylist(
        AriaAuthorialRecipe.PANORAMA,tracks.route,label,pool,exclude)
    val remaining=proposed?.let{p->panorama(p.members.mapTo(hashSetOf()){it.musicBrainzId})}
    val essentials=proposed?.takeIf{remaining!=null}
    val overview=remaining?:panorama(emptySet())
    val used=listOfNotNull(overview,essentials).flatMap{it.members}.mapTo(hashSetOf()){it.musicBrainzId}
    val discovery=composeAriaAuthorialPlaylist(AriaAuthorialRecipe.DISCOVERY,tracks.route,label,
        modules.filter{it.kind in setOf("related_releases","related_artists") && it.route=="genre/$segment/${it.kind}"}.flatMap(::ariaAuthorialCandidates),
        used)
    return listOfNotNull(overview,essentials,discovery)
}

internal fun ariaGenreTrackSegment(route:String):String? =
    Regex("genre/([A-Za-z0-9_-]{1,512})/tracks").matchEntire(route)?.groupValues?.get(1)

internal fun AriaAuthorialPlaylistHandle.stationDecade():Int?{
    if(playlist.recipe !in setOf(AriaAuthorialRecipe.DECADE,AriaAuthorialRecipe.ARTIST_DECADE,
            AriaAuthorialRecipe.GLOBAL_DECADE) || signed==null)return null
    return playlist.scope.substringAfterLast(":decade:","").toIntOrNull()?.takeIf{it%10==0}
}

/** Finite rotation of the exact, complete playlist. Never expand by title or
 * mistake an unresolved recording for a playable asset. */
internal class AriaPlaylistStation private constructor(
    private val handle:AriaAuthorialPlaylistHandle,
    private val allowed:()->Boolean,
    candidates:List<AriaStationCandidate>,
    private val years:Map<String,Int>,
    seed:CanonicalCatalogSearchRow?,
){
    private val members=candidates.associateBy{it.recordingId}
    private val credits=candidates.associate{it.recordingId to it.credit.trim().lowercase(Locale.ROOT)}
    private val remaining=candidates.toMutableList()
    private val recent=mutableListOf<String>().apply{
        seed?.subtitle?.trim()?.lowercase(Locale.ROOT)?.let{add(it)}
    }
    private val yearCounts=mutableMapOf<Int,Int>()
    @Volatile private var revoked=false
    fun current():Boolean{
        if(!revoked && (!allowed() || !handle.current()))revoked=true
        return !revoked
    }
    fun contains(row:AriaStationCandidate)=current() && members[row.recordingId]==row
    @Synchronized fun next():AriaStationWindow?{
        if(!current()||remaining.isEmpty())return null
        val batch=mutableListOf<AriaStationCandidate>()
        while(batch.size<20 && remaining.isNotEmpty()){
            val i=if(years.isEmpty())remaining.indexOfFirst{credits.getValue(it.recordingId) !in recent}
            else remaining.indices.minWithOrNull(compareBy<Int>(
                {credits.getValue(remaining[it].recordingId) in recent},
                {yearCounts[years.getValue(remaining[it].recordingId)]?:0}
            ))?:0
            val row=remaining.removeAt(i.coerceAtLeast(0))
            years[row.recordingId]?.let{yearCounts[it]=(yearCounts[it]?:0)+1}
            batch+=row
            recent+=credits.getValue(row.recordingId)
            if(recent.size>3)recent.removeAt(0)
        }
        return if(current())AriaStationWindow(batch,remaining.isNotEmpty()) else null
    }
    companion object{
        fun open(handle:AriaAuthorialPlaylistHandle,seed:CanonicalCatalogSearchRow?=null,allowed:()->Boolean):AriaPlaylistStation?{
            if(!allowed() || seed!=null && handle.stationSeedLabel(seed)==null)return null
            val rows=handle.playback(null,false)?.rows?:return null
            if(seed!=null && rows.none{it.musicBrainzId==seed.musicBrainzId})return null
            val years=if(handle.playlist.recipe.id.endsWith("_decade")){
                if(handle.stationDecade()==null)return null
                handle.signed?.decadeYears(handle.playlist)?:return null
            }else emptyMap()
            val candidates=rows.filterNot{it.musicBrainzId==seed?.musicBrainzId}.map{row->
                AriaStationCandidate(row.musicBrainzId,row.subtitle.orEmpty(),buildJsonObject{
                    putJsonObject("identity"){
                        put("namespace","musicbrainz_recording")
                        put("id",row.musicBrainzId)
                    }
                    years[row.musicBrainzId]?.let{put("original_year",it)}
                    put("title",row.title)
                    put("credit",row.subtitle.orEmpty())
                })
            }
            return AriaPlaylistStation(handle,allowed,candidates,years,seed).takeIf{it.current()}
        }
    }
}

/** A genre route supplies the first predicate. Each extra constraint must
 * hold on the same recording ID, including the second genre in a crossover. */
internal fun ariaContextPlaylists(label:String,tracks:AriaPagedGenreModule):List<AriaAuthorialPlaylist>{
    if(tracks.kind!="tracks" || ariaGenreTrackSegment(tracks.route)==null ||
        tracks.facets.isEmpty() || label.isBlank())return emptyList()
    val groups=linkedMapOf<AriaRecordingFacet,MutableList<AriaAuthorialCandidate>>()
    val nativePeers=tracks.facets.values.asSequence().flatten()
        .filter{it.recipe==AriaAuthorialRecipe.CROSSOVER && it.peerRoute==null}
        .associateBy{it.value.lowercase(Locale.ROOT)}
    for(candidate in ariaAuthorialCandidates(tracks)){
        if(candidate.evidence==AriaAuthorialEvidence.CONTEXT)continue
        for(facet in tracks.facets[candidate.row.musicBrainzId].orEmpty()){
            if(facet.recipe==AriaAuthorialRecipe.CROSSOVER && facet.value.equals(label.trim(),true))continue
            val key=if(facet.peerRoute==null)facet else nativePeers[facet.value.lowercase(Locale.ROOT)]?:facet
            groups.getOrPut(key){mutableListOf()}.add(candidate)
        }
    }
    return groups.entries.asSequence().filter{it.value.size>=6}
        .sortedWith(compareByDescending<Map.Entry<AriaRecordingFacet,MutableList<AriaAuthorialCandidate>>>{it.value.size}
            .thenBy{it.key.recipe.id}.thenBy{it.key.value})
        .mapNotNull{(facet,items)->
            val value=facet.value
            val title=when(facet.recipe){
                AriaAuthorialRecipe.COUNTRY->"Artistas de "+Locale("",value).getDisplayCountry(Locale("pt","BR"))
                AriaAuthorialRecipe.SCENE->"Cena · $value"
                AriaAuthorialRecipe.CROSSOVER->"$label × $value"
                AriaAuthorialRecipe.MOOD->"Clima · $value"
                AriaAuthorialRecipe.ACTIVITY->"Atividade · $value"
                AriaAuthorialRecipe.ACOUSTIC,AriaAuthorialRecipe.INSTRUMENTAL->value
                else->return@mapNotNull null
            }
            // The same two signed routes identify one collection in either direction.
            // A display label alone cannot establish a second route.
            val scope=facet.peerRoute?.let{peer->
                "genre_pair_v1:"+JsonArray(listOf(tracks.route,peer).sorted().map{JsonPrimitive(it)})
            }?:tracks.route+":"+facet.recipe.id+":"+value
            composeAdmittedPlaylist(facet.recipe,scope,
                if(facet.recipe==AriaAuthorialRecipe.CROSSOVER)title else "$label · $title",items,emptySet(),40,true)
        }.take(12).toList()
}

/** Only admitted recording IDs survive a genre change. Scoped to the current
 * composition, provider policy, credentials and signed index revision. */
internal class AriaGenreOverlap {
    private data class Entry(val label:String,val ids:Set<String>)
    private val recent=linkedMapOf<String,Entry>()
    private var binding=""
    fun include(version:String,label:String,input:AriaPagedGenreModule):AriaPagedGenreModule {
        // A page append can carry computed facets from an earlier buffer.
        // Rebuild those from current evidence, preserving signed attributes.
        val tracks=if(input.facets.values.none{set->set.any{it.peerRoute!=null}})input
            else input.copy(facets=input.facets.mapValues{(_,set)->
                set.filterTo(mutableSetOf()){it.peerRoute==null}
            }.filterValues{it.isNotEmpty()})
        if(version!=binding){recent.clear();binding=version}
        if(version.isBlank() || label.isBlank() || tracks.kind!="tracks" ||
            ariaGenreTrackSegment(tracks.route)==null)return tracks
        val ids=ariaAuthorialCandidates(tracks).asSequence()
            .filter{it.evidence!=AriaAuthorialEvidence.CONTEXT}
            .map{it.row.musicBrainzId}.take(500).toSet()
        recent.remove(tracks.route)
        val additions=mutableMapOf<String,Set<AriaRecordingFacet>>()
        for((peer,other) in recent){
            if(other.label.equals(label,true))continue
            val shared=ids.intersect(other.ids)
            if(shared.size<6)continue
            val facet=AriaRecordingFacet(AriaAuthorialRecipe.CROSSOVER,other.label,peer)
            for(id in shared){
                val prior=additions[id]?:tracks.facets[id].orEmpty()
                if(prior.none{it.recipe==facet.recipe && it.value.equals(facet.value,true)})
                    additions[id]=prior+facet
            }
        }
        recent[tracks.route]=Entry(label,ids)
        if(recent.size>10)recent.remove(recent.keys.first())
        return if(additions.isEmpty())tracks else tracks.copy(facets=tracks.facets+additions)
    }
}
