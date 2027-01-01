package com.music.aria.data.catalog.metadata

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.json.*

private fun JsonObject.aText(k:String)=(get(k) as? JsonPrimitive)?.takeIf{it.isString}?.content
private fun JsonObject.aInt(k:String)=(get(k) as? JsonPrimitive)?.takeUnless{it.isString}?.intOrNull
private fun JsonObject.aObj(k:String)=get(k) as? JsonObject
private fun aUuid(s:String?)=s?.takeIf{runCatching{UUID.fromString(it).toString()==it}.getOrDefault(false)}
private val aHash=Regex("[0-9a-f]{64}")
private val aRoute=Regex("genre/([A-Za-z0-9_-]{1,512})/tracks(?::(year|decade):([0-9]{4}))?")
private val directEvidence=setOf("direct_recording_membership","musicbrainz_signed_community_tag",
    "reviewed_metallum_artist_genre","wikidata_artist_genre_claim","musicbrainz_signed_artist_json_tag")
private val contextEvidence=setOf("official_tagged_release_context","solo_artist_discography_context")
private fun uuid5(namespace:UUID,value:String):UUID{
    val digest=MessageDigest.getInstance("SHA-1")
    digest.update(ByteBuffer.allocate(16).putLong(namespace.mostSignificantBits).putLong(namespace.leastSignificantBits).array())
    val b=digest.digest(value.toByteArray(Charsets.UTF_8)).copyOf(16)
    b[6]=((b[6].toInt() and 15) or 80).toByte();b[8]=((b[8].toInt() and 63) or 128).toByte()
    val buffer=ByteBuffer.wrap(b);return UUID(buffer.long,buffer.long)
}
private val ns=uuid5(UUID.fromString("6ba7b810-9dad-11d1-80b4-00c04fd430c8"),"aria.editorial.collection.identity.v1")
internal fun ariaSignedCollectionId(kind:String,recipe:String,scope:String):String=
    uuid5(ns,JsonArray(listOf(JsonPrimitive(kind),JsonPrimitive(recipe),JsonPrimitive(scope))).toString()).toString()

internal data class AriaSignedPlaylistDescriptor(
    val id:String,val recipe:String,val scope:String,val title:String,val revision:String,val memberCount:Int,
    val generation:String,val route:String,
)
internal data class AriaSignedStationDescriptor(
    val id:String,val scope:String,val title:String,val revision:String,val generation:String,val seedRoute:String,
    val localLabel:String?=null,
)
internal data class AriaSignedAuthorialPage<T>(val rows:List<T>,val total:Int,val next:AriaPagedCursor?)
internal fun ariaArtistRecipeTitle(profile:AriaSignedArtistProfile,recipe:AriaArtistRecipeDefinition):String?=when(recipe.recipe){
    in ariaArtistCollectionTitles->ariaArtistCollectionTitles.getValue(recipe.recipe)+": "+profile.title
    "artist_panorama"->"Panorama: "+profile.title
    "artist_collaborations"->"Colaborações: "+profile.title
    "artist_discovery"->"Descobertas: "+profile.title
    "artist_year"->profile.title+" em "+recipe.bucket
    "artist_decade"->profile.title+": anos "+recipe.bucket
    else->null
}
internal data class AriaSignedPlaylistBuffer(
    val descriptor:AriaSignedPlaylistDescriptor,val members:List<JsonObject>,val next:AriaPagedCursor?,
)

/** Only created from three independently authenticated roots of one channel.
 * Descriptor identities and member ordinals are verified before presenting.
 * Unsigned bank artifacts are not themselves a readable session. */
internal interface AriaAuthorialGenreSession:AriaGenrePageSession {
    fun authorial():AriaSignedAuthorialCatalog?
}

internal class AriaSignedAuthorialCatalog(
    val generation:String,val revision:String,
    private val genre:AriaStaticPageAccess,private val catalog:AriaStaticPageAccess,
    private val entities:AriaStaticPageAccess,private val authorized:()->Boolean,
){
    private val admitted=linkedMapOf<String,AriaSignedPlaylistDescriptor>()
    private val buffers=linkedMapOf<String,AriaSignedPlaylistBuffer>()
    private val admittedStations=linkedMapOf<String,AriaSignedStationDescriptor>()
    private val admittedArtists=linkedMapOf<String,AriaSignedArtistProfile>()
    fun isCurrent()=authorized()&&aHash.matches(generation)&&aHash.matches(revision)
    // Descriptor pages use the same fixed-size signed transport as members.
    // Validate the entire window before admitting any action from the page.
    private fun descriptorPage(source:AriaStaticPageAccess,route:String,cursor:AriaPagedCursor?):AriaPagedCatalogPage?{
        val index=cursor?.page?:0
        if(index<0 || !isCurrent() || cursor!=null &&
            (cursor.route!=route || cursor.generation!=source.binding || index==0))return null
        val page=source.page(route,cursor)?:return null
        val size=AriaPagedCatalogReader.PAGE
        val start=index.toLong()*size
        val remaining=page.total.toLong()-start
        if(!isCurrent() || remaining<0 || (remaining==0L && index!=0) ||
            page.rows.size!=minOf(size.toLong(),remaining).toInt())return null
        val next=page.next
        if((next!=null)!=(remaining>size))return null
        if(next!=null && (next.page!=index+1 || next.route!=route || next.generation!=source.binding))return null
        return page
    }
    private fun scopeMatches(recipe:String,scope:String,segment:String?,global:Boolean=false):Boolean{
        if(global){
            val m=Regex("catalog/recordings:(year|decade):([0-9]{4})").matchEntire(scope)?:return false
            val y=m.groupValues[2].toIntOrNull()?:return false
            return segment==null&&when(recipe){
                "global_year"->m.groupValues[1]=="year"&&y in 1900..2026
                "global_decade"->m.groupValues[1]=="decade"&&y in 1900..2020&&y%10==0
                else->false
            }
        }
        val m=aRoute.matchEntire(scope)?:return false
        if(segment!=null&&m.groupValues[1]!=segment)return false
        val type=m.groupValues[2];val year=m.groupValues[3].toIntOrNull()
        return when(recipe){
            "genre_panorama","genre_essentials","genre_discovery","genre"->type.isEmpty()
            "genre_year"->type=="year"&&year!=null&&year in 1900..2026
            "genre_decade"->type=="decade"&&year!=null&&year in 1900..2020&&year.rem(10)==0
            else->false
        }
    }
    private fun descriptor(raw:JsonObject,segment:String?,global:Boolean=false):AriaSignedPlaylistDescriptor?{
        val identity=raw.aObj("identity")?:return null
        val id=aUuid(identity.aText("id"))?:return null
        val recipe=raw.aText("recipe")?:return null
        val scope=raw.aText("scope")?:return null
        val title=raw.aText("title")?.takeIf{it.isNotBlank()&&it.length<=512&&it.none(Char::isISOControl)}?:return null
        val rev=raw.aText("editorial_revision")?.takeIf(aHash::matches)?:return null
        val count=raw.aInt("member_count")?.takeIf{it in 6..1000}?:return null
        val route="entity/aria_editorial_playlist/$id/members"
        if(recipe=="genre"||identity.aText("namespace")!="aria_editorial_playlist"||
            raw.aText("generation")!=generation||raw.aText("ownership")!="aria"||
            raw.aText("recipe_version")!="aria-authorial-bank-v1"||raw.aText("member_route")!=route||
            !scopeMatches(recipe,scope,segment,global)||id!=ariaSignedCollectionId("aria_editorial_playlist",recipe,scope))
            return null
        return AriaSignedPlaylistDescriptor(id,recipe,scope,title,rev,count,generation,route)
    }
    fun playlists(segment:String?=null,cursor:AriaPagedCursor?=null):AriaSignedAuthorialPage<AriaSignedPlaylistDescriptor>?{
        if(!isCurrent()||segment?.matches(Regex("[A-Za-z0-9_-]{1,512}"))==false)return null
        val source=if(segment==null)catalog else genre
        val route=if(segment==null)"catalog/aria_editorial_playlists"else "genre/$segment/aria_editorial_playlists"
        val p=descriptorPage(source,route,cursor)?:return null
        val rows=p.rows.map{descriptor(it,segment)?:return null}
        if(rows.map{it.id}.distinct().size!=rows.size||!isCurrent())return null
        for(row in rows){
            val prior=admitted[row.id]
            if(prior!=null&&prior!=row)return null
        }
        rows.forEach{admitted[it.id]=it}
        return AriaSignedAuthorialPage(rows,p.total,p.next)
    }
    fun globalPlaylists(cursor:AriaPagedCursor?=null):AriaSignedAuthorialPage<AriaSignedPlaylistDescriptor>?{
        if(!isCurrent())return null
        val route="catalog/aria_global_editorial_playlists"
        val p=descriptorPage(catalog,route,cursor)?:return null
        val rows=p.rows.map{descriptor(it,null,true)?:return null}
        if(rows.map{it.id}.distinct().size!=rows.size||!isCurrent())return null
        for(row in rows){val prior=admitted[row.id];if(prior!=null&&prior!=row)return null}
        rows.forEach{admitted[it.id]=it}
        return AriaSignedAuthorialPage(rows,p.total,p.next)
    }
    fun artistProfile(artistId:String):AriaSignedArtistProfile?{
        if(!isCurrent()||aUuid(artistId)==null)return null
        val route="entity/musicbrainz_artist/$artistId/aria_authorial_profile"
        val p=entities.page(route)?:return null
        if(p.total!=1||p.rows.size!=1||p.next!=null)return null
        val profile=ariaSignedArtistProfile(p.rows.single(),artistId,generation)?:return null
        if(!isCurrent())return null
        val prior=admittedArtists[artistId]
        if(prior!=null&&prior!=profile)return null
        admittedArtists[artistId]=profile
        return profile
    }
    /** Definition becomes a collection only after its exact authenticated
     * member route is present and every member passes artist/period evidence. */
    fun artistPlaylist(profile:AriaSignedArtistProfile,recipe:AriaArtistRecipeDefinition):AriaSignedPlaylistDescriptor?{
        if(!isCurrent()||admittedArtists[profile.artistId]!=profile)return null
        val recipes=profile.collections+listOfNotNull(profile.panorama,profile.collaborations,profile.discovery)+profile.years+profile.decades
        if(recipe !in recipes)return null
        val title=ariaArtistRecipeTitle(profile,recipe)?:return null
        val route=if(recipe.recipe=="artist_discovery")"entity/musicbrainz_artist/${profile.artistId}/aria_related_station_seed" else "entity/aria_editorial_playlist/${recipe.id}/members"
        val page=entities.page(route)?:return null
        if(page.total !in 6..minOf(recipe.eligibleRecordings,40)||page.rows.size!=page.total||page.next!=null)return null
        val d=AriaSignedPlaylistDescriptor(recipe.id,recipe.recipe,recipe.scope,title,revision,page.total,generation,route)
        if(!page.rows.withIndex().all{(i,row)->validMember(d,row,i)}||
            page.rows.map{it.aObj("identity")?.aText("id")}.distinct().size!=page.total||!isCurrent())return null
        if(recipe.recipe in ariaArtistCollectionTitles){
            if(page.total!=recipe.eligibleRecordings)return null
            if(recipe.recipe=="artist_career"){
                val years=page.rows.map{it.aInt("original_year")?:return null}
                if(years!=years.sorted() || years.distinct().size<2 ||
                    page.rows.map{it.aText("group_id")}.distinct().size!=page.total)return null
            }
            if(recipe.recipe in setOf("artist_related","artist_influences") &&
                page.rows.map{it.aText("related_artist_id")}.distinct().size<2)return null
            if(recipe.recipe=="artist_deep_cuts"){
                val main=profile.collections.singleOrNull{it.recipe=="artist_essentials"}?:return null
                val essentials=artistPlaylist(profile,main)?:return null
                val hits=entities.page(essentials.route)?.rows?:return null
                val ids=hits.map{it.aObj("identity")?.aText("id")}.toSet()
                if(page.rows.any{it.aObj("identity")?.aText("id") in ids}||!isCurrent())return null
            }
        }
        val prior=admitted[d.id];if(prior!=null&&prior!=d)return null
        admitted[d.id]=d
        return d
    }
    /** Direct seed lane is executable for self-sufficient artists. Related
     * pool eligibility is not yet a verified member route and is not played. */
    fun artistStationQueue(profile:AriaSignedArtistProfile):AriaStationQueue?{
        if(!profile.stationSelfSufficient)return null
        return directArtistQueue(profile)
    }
    private fun directArtistQueue(profile:AriaSignedArtistProfile):AriaStationQueue?{
        if(!isCurrent()||admittedArtists[profile.artistId]!=profile)return null
        val d=AriaSignedStationDescriptor(profile.stationId,profile.scope,"Estação: "+profile.title,revision,generation,profile.scope)
        return AriaStationQueue(d,{isCurrent()&&admittedArtists[profile.artistId]==profile},
            candidate=::ariaDirectArtistStationCandidate,artistCooldown=0){cursor->
            val route=profile.scope
            if(cursor!=null&&(cursor.route!=route||cursor.generation!=entities.binding))null
            else entities.page(route,cursor)?.takeIf{p->
                p.total>=profile.recordings&&p.rows.isNotEmpty()&&p.rows.size<=AriaPagedCatalogReader.PAGE&&
                    p.next?.let{it.route==route&&it.generation==entities.binding&&it.page==(cursor?.page?:0)+1}!=false&&
                    (cursor?.page?:0)*AriaPagedCatalogReader.PAGE+p.rows.size<=p.total&&
                    ((p.next==null)==((cursor?.page?:0)*AriaPagedCatalogReader.PAGE+p.rows.size==p.total))
            }
        }
    }
    /** Related rows must be exact signed solo recordings of another
     * artist who shares a small recording credit with this seed. */
    fun artistMixedStationQueue(profile:AriaSignedArtistProfile,requireRelated:Boolean=false):AriaArtistMixedStationQueue?{
        if(!isCurrent()||admittedArtists[profile.artistId]!=profile||!profile.stationVerifiedPool)return null
        val direct=directArtistQueue(profile)?:return null
        val related=if(profile.relatedSoloCandidates>0){
            val route="entity/musicbrainz_artist/${profile.artistId}/aria_related_station_seed"
            val page=entities.page(route)
            if(page==null||page.total==0)emptyList() else {
                if(page.total !in 1..minOf(40,profile.relatedSoloCandidates)||page.rows.size!=page.total||page.next!=null)return null
                val id=ariaSignedCollectionId("aria_editorial_playlist","artist_discovery",profile.scope)
                val d=AriaSignedPlaylistDescriptor(id,"artist_discovery",profile.scope,"Descobertas: "+profile.title,revision,page.total,generation,route)
                if(!page.rows.withIndex().all{(i,row)->validMember(d,row,i)})return null
                page.rows.map{row->
                    val rid=row.aObj("identity")?.aText("id")?:return null
                    AriaStationCandidate(rid,row.aText("credit")?:return null,row)
                }.also{if(it.map{row->row.recordingId}.distinct().size!=it.size)return null}
            }
        }else emptyList()
        if(requireRelated && (related.isEmpty() || profile.recordings==0))return null
        if(!isCurrent()||profile.recordings.toLong()+related.size<6)return null
        return AriaArtistMixedStationQueue(direct.descriptor,direct,related){isCurrent()&&admittedArtists[profile.artistId]==profile}
    }
    fun stations(segment:String?=null,cursor:AriaPagedCursor?=null):AriaSignedAuthorialPage<AriaSignedStationDescriptor>?{
        if(!isCurrent()||segment?.matches(Regex("[A-Za-z0-9_-]{1,512}"))==false)return null
        val source=if(segment==null)catalog else genre
        val route=if(segment==null)"catalog/aria_station_recipes"else "genre/$segment/aria_station_recipes"
        val p=descriptorPage(source,route,cursor)?:return null
        val rows=p.rows.map{raw->
            val identity=raw.aObj("identity")?:return null
            val id=aUuid(identity.aText("id"))?:return null
            val scope=raw.aText("scope")?:return null
            val title=raw.aText("title")?.takeIf{it.isNotBlank()&&it.length<=512}?:return null
            val rev=raw.aText("editorial_revision")?.takeIf(aHash::matches)?:return null
            val policy=raw.aObj("queue_policy")?:return null
            if(identity.aText("namespace")!="aria_station_recipe"||raw.aText("ownership")!="aria"||
                raw.aText("recipe")!="genre"||raw.aText("generation")!=generation||
                raw.aText("recipe_version")!="aria-station-v1"||raw.aText("seed_route")!=scope||
                raw.aText("detail_route")!="entity/aria_station_recipe/$id/descriptor"||
                !scopeMatches("genre",scope,segment)||id!=ariaSignedCollectionId("aria_station_recipe","genre",scope)||
                policy.aInt("buffer")!=20||(policy["repeat_same_recording"] as? JsonPrimitive)?.booleanOrNull!=false||
                policy.aText("availability")!="resolve_at_use"||policy.aInt("artist_cooldown")!=3||
                policy.aText("artist_cooldown_scope")!="all")return null
            AriaSignedStationDescriptor(id,scope,title,rev,generation,scope)
        }
        if(!isCurrent()||rows.map{it.id}.distinct().size!=rows.size||
            p.next?.let{it.route!=route||it.generation!=source.binding}==true)return null
        for(row in rows){ val prior=admittedStations[row.id];if(prior!=null&&prior!=row)return null }
        rows.forEach{admittedStations[it.id]=it}
        return AriaSignedAuthorialPage(rows,p.total,p.next)
    }
    /** Only a valid empty descriptor page allows a local recipe. Failed reads,
     * malformed descriptors and revoked generations never authorize a fallback. */
    fun genreStation(segment:String,label:String):AriaSignedStationDescriptor?{
        val page=stations(segment)?:return null
        if(page.total!=0)return page.rows.singleOrNull()?.takeIf{page.total==1 && page.next==null}
        if(label.isBlank() || label.length>240 || label.any(Char::isISOControl))return null
        val scope="genre/$segment/tracks"
        val candidates=descriptorPage(genre,scope,null)?.rows?.mapNotNull(::ariaStationCandidate)
            ?.distinctBy{it.recordingId}?:return null
        if(candidates.size<6 || candidates.map{it.credit.trim().lowercase()}.distinct().size<4 || !isCurrent())return null
        val id=ariaSignedCollectionId("aria_station_recipe","local_genre_v1",scope)
        val local=AriaSignedStationDescriptor(id,scope,"Estação: "+label,revision,generation,scope,label)
        admittedStations[id]=local
        return local
    }

    fun localGenrePage(segment:String,kind:String):AriaPagedCatalogPage?{
        if(!segment.matches(Regex("[A-Za-z0-9_-]{1,512}")) ||
            kind !in setOf("tracks","related_releases","related_artists"))return null
        return descriptorPage(genre,"genre/$segment/$kind",null)
    }
    fun stationQueue(d:AriaSignedStationDescriptor):AriaStationQueue?{
        if(!isCurrent()||admittedStations[d.id]!=d)return null
        return AriaStationQueue(d,{isCurrent()&&admittedStations[d.id]==d}){cursor->
            val route=d.seedRoute
            if(cursor!=null&&(cursor.route!=route||cursor.generation!=genre.binding))null
            else genre.page(route,cursor)?.takeIf{p->
                p.rows.isNotEmpty()&&p.rows.size<=AriaPagedCatalogReader.PAGE&&
                    p.next?.let{it.route==route&&it.generation==genre.binding&&it.page==(cursor?.page?:0)+1}!=false&&
                    (cursor?.page?:0)*AriaPagedCatalogReader.PAGE+p.rows.size<=p.total&&
                    ((p.next==null)==((cursor?.page?:0)*AriaPagedCatalogReader.PAGE+p.rows.size==p.total))
            }
        }
    }
    private fun validMember(d:AriaSignedPlaylistDescriptor,row:JsonObject,position:Int):Boolean{
        val id=row.aObj("identity")?:return false
        if(id.aText("namespace")!="musicbrainz_recording"||aUuid(id.aText("id"))==null||
            row.aInt("position")!=position||row.aText("origin")!="index"||
            row.aText("title").isNullOrBlank()||row.aText("credit").isNullOrBlank())return false
        val evidence=row.aText("evidence")?:return false
        if(d.recipe.startsWith("artist_")){
            val scope=Regex("entity/musicbrainz_artist/([0-9a-f-]{36})/artist_recordings(?::(year|decade):([0-9]{4}))?").matchEntire(d.scope)?:return false
            val aid=scope.groupValues[1]
            if(aUuid(aid)==null||row.aText("artist_id")!=aid||row.aText("recipe_id")!=d.id||
                (row.aInt("credit_artist_count")?:0)<1)return false
            if(d.recipe in ariaArtistCollectionTitles){
                if(scope.groupValues[2].isNotEmpty()||evidence!="verified_artist_recipe_v1"||
                    row["is_video"]!=JsonPrimitive(false))return false
                val count=row.aInt("credit_artist_count")?:return false
                val group=aUuid(row.aText("group_id"))
                val proof=!row.aText("proof_id").isNullOrBlank()
                return when(d.recipe){
                    "artist_related","artist_influences"->{
                        val peer=aUuid(row.aText("related_artist_id"))?:return false
                        proof && peer!=aid && count==1 && row.aText("relation")==
                            (if(d.recipe=="artist_related")"verified_similarity" else "documented_influence")
                    }
                    "artist_guest"->proof && count>=2 && row.aText("credit_role")=="guest"
                    "artist_live","artist_acoustic","artist_remixes"->group!=null && row.aText("version_type")==
                        (if(d.recipe=="artist_remixes")"remix" else d.recipe.removePrefix("artist_"))
                    else->{
                        if(group==null || row.aText("year_evidence")!="earliest_known_ordinary_group_year" ||
                            (row.aInt("original_year")?:0) !in 1900..2026)return false
                        if(d.recipe=="artist_career")return true
                        val score=(row["artist_percentile"] as? JsonPrimitive)?.takeUnless{it.isString}?.doubleOrNull?:return false
                        count==1 && score in 0.0..1.0 && (score>=0.5)==(d.recipe=="artist_essentials")
                    }
                }
            }
            if(d.recipe=="artist_discovery"){
                val related=aUuid(row.aText("related_artist_id"))?:return false
                return scope.groupValues[2].isEmpty()&&related!=aid&&row.aInt("credit_artist_count")==1&&
                    evidence=="exact_collaborator_solo_nonvideo"
            }
            val collab=d.recipe=="artist_collaborations"
            if(collab){
                if(evidence!="exact_small_credit_collaboration"||(row.aInt("credit_artist_count")?:0) !in 2..5)return false
            }else if(evidence!="exact_direct_nonvideo_artist_credit")return false
            val bucket=scope.groupValues[2]
            if(d.recipe in setOf("artist_year","artist_decade")){
                val year=row.aInt("original_year")?:return false
                val n=scope.groupValues[3].toIntOrNull()?:return false
                if(row.aText("year_evidence")!="earliest_known_ordinary_group_year"||year !in 1900..2026)return false
                return if(d.recipe=="artist_year")bucket=="year"&&year==n else bucket=="decade"&&year/10*10==n
            }
            return bucket.isEmpty()&&d.recipe in setOf("artist_panorama","artist_collaborations")
        }
        val membership=evidence in directEvidence||evidence.startsWith("inferred_from_")
        if(d.recipe=="genre_discovery")return evidence in contextEvidence
        val global=d.recipe in setOf("global_year","global_decade")
        if(if(global)evidence!="exact_ordinary_release_group_year" else !membership)return false
        if(d.recipe in setOf("genre_year","genre_decade","global_year","global_decade")){
            val year=row.aInt("original_year")?:return false
            val scoped=d.scope.substringAfterLast(':').toIntOrNull()?:return false
            if(row.aText("year_evidence")!="earliest_known_ordinary_group_year"||year !in 1900..2026)return false
            if(d.recipe in setOf("genre_year","global_year")&&year!=scoped||d.recipe in setOf("genre_decade","global_decade")&&year/10*10!=scoped)return false
        }
        return true
    }
    fun members(descriptor:AriaSignedPlaylistDescriptor,previous:AriaSignedPlaylistBuffer?=null):AriaSignedPlaylistBuffer?{
        if(!isCurrent()||admitted[descriptor.id]!=descriptor||previous?.descriptor?.let{it!=descriptor}==true)return null
        val cursor=previous?.next
        if(previous!=null&&(cursor==null||buffers[descriptor.id]!==previous))return null
        if(cursor!=null&&(cursor.route!=descriptor.route||cursor.generation!=entities.binding))return null
        val prefix=previous?.members.orEmpty()
        if(prefix.size!=(cursor?.page?:0)*AriaPagedCatalogReader.PAGE)return null
        val p=entities.page(descriptor.route,cursor)?:return null
        if(p.total!=descriptor.memberCount||p.rows.isEmpty()||prefix.size+p.rows.size>p.total||
            ((p.next==null)!=(prefix.size+p.rows.size==p.total)))return null
        if(p.next?.let{it.route!=descriptor.route||it.generation!=entities.binding||it.page!=(cursor?.page?:0)+1}==true)return null
        if(!p.rows.withIndex().all{(i,row)->validMember(descriptor,row,prefix.size+i)})return null
        val rows=prefix+p.rows
        if(rows.map{it.aObj("identity")?.aText("id")}.distinct().size!=rows.size||!isCurrent())return null
        return AriaSignedPlaylistBuffer(descriptor,rows,p.next).also{buffers[descriptor.id]=it}
    }
}
