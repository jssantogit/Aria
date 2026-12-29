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

internal data class AriaAuthorialCandidate(val row:CanonicalCatalogSearchRow,val evidence:AriaAuthorialEvidence)
internal enum class AriaAuthorialRecipe(val id:String) { PANORAMA("genre_panorama"), DISCOVERY("genre_discovery"), YEAR("genre_year"), DECADE("genre_decade"), GLOBAL_YEAR("global_year"), GLOBAL_DECADE("global_decade"), ARTIST_PANORAMA("artist_panorama"), ARTIST_COLLABORATIONS("artist_collaborations"), ARTIST_YEAR("artist_year"), ARTIST_DECADE("artist_decade"), ARTIST_DISCOVERY("artist_discovery") }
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
    // Only local Panorama has a pool built exclusively from the exact genre
    // track route. Discovery can include context-only rows and is ineligible.
    fun canSeedGenreStation(seed:CanonicalCatalogSearchRow):Boolean =
        current() && signed==null && playlist.recipe==AriaAuthorialRecipe.PANORAMA &&
            ariaGenreTrackSegment(playlist.scope)!=null && playlist.members.size>1 &&
            playlist.members.any{it===seed}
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
    val eligible=candidates.filter{it.row.kind==CanonicalSearchKind.RECORDING&&
        it.row.musicBrainzId !in exclude&&credit(it.row).isNotBlank()&&
        when(recipe){
            AriaAuthorialRecipe.PANORAMA->it.evidence!=AriaAuthorialEvidence.CONTEXT
            AriaAuthorialRecipe.DISCOVERY->it.evidence==AriaAuthorialEvidence.CONTEXT
            else->false
        }}.distinctBy{it.row.musicBrainzId}
    val counts=mutableMapOf<String,Int>()
    val chosen=mutableListOf<CanonicalCatalogSearchRow>()
    // Stronger evidence first. A bounded second pass permits sparse styles
    // without inventing genre membership or claiming popularity rankings.
    for(proof in listOf(AriaAuthorialEvidence.DIRECT,AriaAuthorialEvidence.INFERRED,AriaAuthorialEvidence.CONTEXT)){
        val groups=eligible.filter{it.evidence==proof}.sortedBy{hash(scope+"|"+it.row.musicBrainzId)}
            .groupBy{credit(it.row)}
        for(round in 0 until 3)for((artist,rows) in groups){
            val item=rows.getOrNull(round)?.row?:continue
            if(chosen.size>=limit)break
            if((counts[artist]?:0)<3){chosen+=item;counts[artist]=(counts[artist]?:0)+1}
        }
    }
    if(chosen.size<6||chosen.map(::credit).distinct().size<2)return null
    val ordered=chosen.take(limit)
    val id=ariaAuthorialPlaylistId(recipe,scope)
    val title=when(recipe){
        AriaAuthorialRecipe.PANORAMA->"Panorama: $label"
        AriaAuthorialRecipe.DISCOVERY->"Descobertas: $label"
        else->return null
    }
    return AriaAuthorialPlaylist(id,recipe,scope,hash("aria-recipe-v1|"+ordered.joinToString("|"){it.musicBrainzId}),title,ordered)
}

internal fun ariaAuthorialCandidates(module:AriaPagedGenreModule):List<AriaAuthorialCandidate> =
    module.rows.mapNotNull{r->module.authorialEvidence[r.musicBrainzId]?.let{AriaAuthorialCandidate(r,it)}}

internal fun ariaGenreAuthorialPlaylists(label:String,modules:List<AriaPagedGenreModule>):List<AriaAuthorialPlaylist>{
    val tracks=modules.singleOrNull{it.kind=="tracks"}?:return emptyList()
    val segment=ariaGenreTrackSegment(tracks.route)?:return emptyList()
    val panorama=composeAriaAuthorialPlaylist(AriaAuthorialRecipe.PANORAMA,tracks.route,label,ariaAuthorialCandidates(tracks))
    val discovery=composeAriaAuthorialPlaylist(AriaAuthorialRecipe.DISCOVERY,tracks.route,label,
        modules.filter{it.kind in setOf("related_releases","related_artists") && it.route=="genre/$segment/${it.kind}"}.flatMap(::ariaAuthorialCandidates),
        panorama?.members.orEmpty().mapTo(hashSetOf()){it.musicBrainzId})
    return listOfNotNull(panorama,discovery)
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
            if(!allowed() || seed!=null && !handle.canSeedGenreStation(seed))return null
            val rows=handle.playback(null,false)?.rows?:return null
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
