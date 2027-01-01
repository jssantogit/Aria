package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.ui.*
import com.music.aria.data.model.*
import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AriaSignedAuthorialCatalogTest{
    private val generation="a".repeat(64)
    private val revision="b".repeat(64)
    private val segment="ZXhhY3Q"
    private val scope="genre/$segment/tracks"
    private val id=ariaSignedCollectionId("aria_editorial_playlist","genre_panorama",scope)
    private val route="entity/aria_editorial_playlist/$id/members"
    private fun descriptor()=buildJsonObject{
        putJsonObject("identity"){put("namespace","aria_editorial_playlist");put("id",id)}
        put("recipe","genre_panorama");put("scope",scope);put("title","Panorama")
        put("editorial_revision","c".repeat(64));put("generation",generation)
        put("recipe_version","aria-authorial-bank-v1");put("ownership","aria");put("member_route",route);put("member_count",53)
    }
    private fun member(position:Int)=buildJsonObject{
        putJsonObject("identity"){put("namespace","musicbrainz_recording");put("id",UUID(0,position.toLong()+1).toString())}
        put("position",position);put("title","Track $position");put("credit","Artist")
        put("evidence","direct_recording_membership");put("origin","index")
    }
    private class Pages(override val binding:String,val routes:Map<String,List<JsonObject>>):AriaStaticPageAccess{
        override fun page(route:String,cursor:AriaPagedCursor?):AriaPagedCatalogPage?{
            if(cursor!=null&&(cursor.route!=route||cursor.generation!=binding))return null
            return pageAt(route,cursor?.page?:0)
        }
        override fun pageAt(route:String,page:Int):AriaPagedCatalogPage?{
            val all=routes[route]?:return null
            val start=page*50
            if(start>=all.size)return null
            val end=minOf(start+50,all.size)
            return AriaPagedCatalogPage(all.subList(start,end),all.size,
                if(end<all.size)AriaPagedCursor(binding,route,page+1)else null)
        }
    }
    private fun session(rows:List<JsonObject> = (0..52).map(::member),allowed:()->Boolean={true},
        descriptors:List<JsonObject> = listOf(descriptor()))=
        AriaSignedAuthorialCatalog(generation,revision,
            Pages("genre-root",mapOf("genre/$segment/aria_editorial_playlists" to descriptors)),
            Pages("catalog-root",mapOf("catalog/aria_editorial_playlists" to descriptors)),
            Pages("entity-root",mapOf(route to rows)),allowed)
    @Test fun essentialsRequireExactScopeAndMembershipEvidence(){
        val recipe="genre_essentials"
        val key=ariaSignedCollectionId("aria_editorial_playlist",recipe,scope)
        val target="entity/aria_editorial_playlist/$key/members"
        val meta=JsonObject(descriptor()+buildJsonObject{
            putJsonObject("identity"){put("namespace","aria_editorial_playlist");put("id",key)}
            put("recipe",recipe);put("member_route",target);put("member_count",6)
        })
        fun catalog(rows:List<JsonObject>)=AriaSignedAuthorialCatalog(generation,revision,
            Pages("genre-root",mapOf("genre/$segment/aria_editorial_playlists" to listOf(meta))),
            Pages("catalog-root",emptyMap()),Pages("entity-root",mapOf(target to rows)),{true})
        val rows=(0..5).map{JsonObject(member(it)+("credit" to JsonPrimitive("Artist $it")))}
        val accepted=catalog(rows)
        val descriptor=accepted.playlists(segment)!!.rows.single()
        assertEquals(rows,accepted.members(descriptor)!!.members)
        val rejected=catalog(rows.dropLast(1)+listOf(JsonObject(member(5)+
            ("evidence" to JsonPrimitive("official_tagged_release_context")))))
        assertNull(rejected.members(rejected.playlists(segment)!!.rows.single()))
    }
    @Test fun descriptorAndMembersRemainScopeAndRootBound(){
        var allowed=true
        val s=session(allowed={allowed})
        val d=s.playlists(segment)!!.rows.single()
        val first=s.members(d)!!
        assertEquals(50,first.members.size)
        val end=s.members(d,first)!!
        assertEquals(53,end.members.size);assertNull(end.next)
        assertEquals((0..52).toList(),end.members.map{it["position"]!!.jsonPrimitive.int})
        assertNull(s.members(d,first))
        assertNull(s.members(d.copy(title="Injected")))
        allowed=false
        assertNull(s.playlists(segment));assertNull(s.members(d))
    }
    @Test fun signedUiHandleLoadsExactMembersOnDemandAndRevokesActions(){
        var allowed=true
        val source=session(allowed={allowed})
        val d=source.playlists(segment)!!.rows.single()
        val ui=AriaSignedPlaylistPresentation(source,d)
        val handle=ui.handle{allowed}!!
        assertEquals(ariaSignedPlaylistCard(d),handle.playlist.card)
        assertTrue(ui.rows.isEmpty());assertTrue(ui.hasMore())
        assertTrue(ui.load());assertEquals(50,ui.rows.size)
        assertTrue(handle.contains(ui.rows.first()))
        assertTrue(ui.load());assertEquals(53,ui.rows.size)
        assertFalse(ui.hasMore());assertFalse(ui.load())
        allowed=false
        assertFalse(handle.contains(ui.rows.first()));assertFalse(ui.load())
    }
    @Test fun authorialPlaybackLoadsWholeSignedMembershipNotJustVisibleWindow(){
        var allowed=true
        val source=session(allowed={allowed})
        val d=source.playlists(segment)!!.rows.single()
        val ui=AriaSignedPlaylistPresentation(source,d)
        val handle=ui.handle{allowed}!!
        assertTrue(ui.load())
        val clicked=ui.rows[21]
        val selection=handle.playback(clicked,false)!!
        assertEquals(53,selection.rows.size)
        assertEquals(21,selection.selectedIndex)
        assertEquals(clicked,selection.rows[21])
        assertFalse(selection.shuffle)
        assertNull(handle.playback(clicked,true))
        val shuffled=handle.playback(null,true)!!
        assertNull(shuffled.selectedIndex)
        assertTrue(shuffled.shuffle)
        assertEquals(selection.rows,shuffled.rows)
        assertNull(handle.playback(clicked.copy(title="Injected"),false))
        allowed=false
        assertNull(handle.playback(null,false))
    }
    @Test fun incompleteSignedMembershipNeverSilentlyPlaysVisiblePrefix(){
        val source=session(rows=(0..49).map(::member))
        val d=source.playlists(segment)!!.rows.single()
        val handle=AriaSignedPlaylistPresentation(source,d).handle{true}!!
        assertNull(handle.playback(null,false))
    }
    @Test fun localGenreStationRequiresVerifiedAbsenceExactScopeAndCurrentGeneration(){
        var allowed=true
        val stationRoute="genre/$segment/aria_station_recipes"
        val tracks=(0..19).map{n->buildJsonObject{
            member(n).forEach{(k,v)->put(k,v)}
            put("credit","Artist ${n%6}");put("direct_votes",3)
        }}
        fun source(records:Map<String,List<JsonObject>>):AriaSignedAuthorialCatalog{
            val access=object:AriaStaticPageAccess{
                override val binding="genre-root"
                override fun pageAt(route:String,page:Int):AriaPagedCatalogPage?{
                    if(page!=0)return null
                    val rows=records[route]?:return null
                    return AriaPagedCatalogPage(rows,rows.size,null)
                }
                override fun page(route:String,cursor:AriaPagedCursor?)=pageAt(route,cursor?.page?:0)
            }
            return AriaSignedAuthorialCatalog(generation,revision,access,access,access){allowed}
        }
        assertNull(source(mapOf(scope to tracks)).genreStation(segment,"Style"))
        assertNull(source(mapOf(scope to tracks,stationRoute to listOf(descriptor()))).genreStation(segment,"Style"))
        val active=source(mapOf(scope to tracks,stationRoute to emptyList()))
        assertNull(active.genreStation("other","Style"))
        val local=checkNotNull(active.genreStation(segment,"Style"))
        assertEquals("Style",local.localLabel)
        assertNull(active.stationQueue(local.copy(seedRoute="genre/other/tracks")))
        val queue=checkNotNull(active.stationQueue(local))
        assertEquals(20,queue.next()!!.candidates.size)
        allowed=false
        assertNull(queue.next());assertNull(active.genreStation(segment,"Style"))
    }
    @Test fun stationQueueUsesOnlyAdmittedMembershipAndNoRepeatAcrossWindows(){
        var allowed=true
        val sid=ariaSignedCollectionId("aria_station_recipe","genre",scope)
        val station=buildJsonObject{
            putJsonObject("identity"){put("namespace","aria_station_recipe");put("id",sid)}
            put("recipe","genre");put("scope",scope);put("title","Station");put("seed_route",scope)
            put("editorial_revision","d".repeat(64));put("generation",generation)
            put("recipe_version","aria-station-v1");put("ownership","aria")
            put("detail_route","entity/aria_station_recipe/$sid/descriptor")
            putJsonObject("queue_policy"){put("buffer",20);put("repeat_same_recording",false);put("availability","resolve_at_use")
                put("artist_cooldown",3);put("artist_cooldown_scope","all")}
        }
        val seed=(0..79).map{n->buildJsonObject{
            member(n).forEach{(k,v)->put(k,v)}
            put("credit","Artist ${n%6}");put("direct_votes",if(n==22)0 else 3)
            if(n==23)put("evidence","official_tagged_release_context")
        }}
        val source=AriaSignedAuthorialCatalog(generation,revision,
            Pages("genre-root",mapOf("genre/$segment/aria_station_recipes" to listOf(station),scope to seed,
                "genre/$segment/aria_editorial_playlists" to listOf(descriptor()))),
            Pages("catalog-root",emptyMap()),Pages("entity-root",mapOf(route to (0..52).map(::member)))){allowed}
        assertNull(source.stations("other"))
        assertNull(source.playlists("other"))
        val d=source.stations(segment)!!.rows.single()
        val playlist=source.playlists(segment)!!.rows.single()
        val own=listOf(
            HomeShelf("Estações",listOf(ariaSignedStationCard(d)),catalogRole=CatalogShelfRole.GENRE_STATIONS),
            HomeShelf("Playlists",listOf(ariaSignedPlaylistCard(playlist)),catalogRole=CatalogShelfRole.GENRE_PLAYLISTS))
        val base=CatalogGenreDisplay(UiState.Loading,null)
        val result=ariaGenreLanding(base,emptyList(),own,emptyMap(),emptyMap())
        val shelves=(result.state as UiState.Success).data
        assertEquals(listOf("Playlists","Estações"),shelves.map{it.title})
        val ui=AriaSignedPlaylistPresentation(source,playlist)
        val handle=ui.handle{allowed}!!
        assertEquals(handle.playlist.card,shelves.first().items.single())
        assertTrue(ui.load());assertTrue(ui.load());assertEquals(53,ui.rows.size)
        assertEquals(ariaSignedStationCard(d),shelves.last().items.single())
        val nav=HomeShelf("Subgêneros",shelves.first().items,catalogRole=CatalogShelfRole.GENRE_RELATIONS)
        val merged=ariaPagedGenreShelves(listOf(nav)+own+own,emptyList())
        assertEquals(listOf("Playlists","Estações","Subgêneros"),merged.map{it.title})
        assertEquals(1,merged.first().items.size)
        assertNull(source.stationQueue(d.copy(title="Foreign")))
        val q=source.stationQueue(d)!!
        val one=q.next()!!;val two=q.next()!!;val three=q.next()!!
        val rows=one.candidates+two.candidates+three.candidates
        assertEquals(60,rows.size);assertEquals(60,rows.map{it.recordingId}.distinct().size)
        assertTrue(rows.indices.all{i->rows[i].credit !in rows.subList(maxOf(0,i-3),i).map{it.credit}})
        assertTrue(rows.none{it.recordingId in listOf(UUID(0,23).toString(),UUID(0,24).toString())})
        assertTrue(q.contains(three.candidates.first()));assertFalse(q.contains(one.candidates.first()))
        allowed=false;assertNull(q.next());assertFalse(q.contains(three.candidates.first()))
        assertFalse(handle.contains(ui.rows.first()))
        assertNull(source.stationQueue(d));assertNull(source.playlists(segment))
        assertSame(base,ariaGenreLanding(base,emptyList(),emptyList(),emptyMap(),ariaGenreVisiblePrefix(shelves)))
    }
    @Test fun artistProfileAdmitsExactScopeAndDirectStationDoesNotCooldownItsSeed(){
        var allowed=true
        val aid=UUID(1,1).toString()
        val artistScope="entity/musicbrainz_artist/$aid/artist_recordings"
        val profileRoute="entity/musicbrainz_artist/$aid/aria_authorial_profile"
        fun recipe(kind:String,scope:String,n:Int,field:String?=null,bucket:Int?=null)=buildJsonObject{
            put("id",ariaSignedCollectionId("aria_editorial_playlist",kind,scope))
            put("recipe",kind);put("scope",scope);put("eligible_recordings",n)
            put("member_policy",if(kind=="artist_discovery")"solo_recordings_of_exact_small_credit_collaborators_excluding_seed_artist" else "select_from_verified_artist_credit")
            put("ready_for_runtime",false)
            if(field!=null&&bucket!=null)put(field,bucket)
        }
        val profile=buildJsonObject{
            putJsonObject("identity"){put("namespace","musicbrainz_artist");put("id",aid)}
            put("title","Artist");put("generation",generation);put("policy","aria-artist-authorial-profile-v1")
            put("evidence","exact_direct_nonvideo_artist_credit");put("source_route",artistScope)
            put("recordings",44);put("solo_recordings",44);put("small_credit_collaboration_recordings",0)
            put("related_artist_count",1);put("related_solo_candidates",8)
            put("year_policy","earliest_known_ordinary_group_year");put("popularity_policy","not_inferred_from_count")
            putJsonObject("station"){
                put("id",ariaSignedCollectionId("aria_station_recipe","artist",artistScope));put("recipe","artist")
                put("scope",artistScope);put("seed_route",artistScope);put("eligible_recordings",44)
                put("self_sufficient",true);put("verified_related_solo_pool",8);put("verified_pool_sufficient",true)
                putJsonObject("queue_policy"){put("seed","exact_artist_credit");put("availability","resolve_at_use");put("buffer",20)
                    put("repeat_same_recording",false);put("related_policy","requires_exact_collaboration_or_verified_similarity");put("seed_artist_cooldown_exempt",true)}
            }
            put("panorama",recipe("artist_panorama",artistScope,44))
            put("collaborations",JsonNull);put("discovery",recipe("artist_discovery",artistScope,8))
            put("years",JsonArray(listOf(recipe("artist_year",artistScope+":year:2020",20,"year",2020))))
            put("decades",JsonArray(listOf(recipe("artist_decade",artistScope+":decade:2020",20,"decade",2020))))
        }
        val direct=(0..44).map{n->buildJsonObject{
            member(n).forEach{(k,v)->put(k,v)}
            put("evidence",if(n==4)"official_tagged_release_context" else "direct_recording_credit_nonvideo")
        }}
        val yearScope=artistScope+":year:2020"
        val yearId=ariaSignedCollectionId("aria_editorial_playlist","artist_year",yearScope)
        val yearRoute="entity/aria_editorial_playlist/$yearId/members"
        val decadeId=ariaSignedCollectionId("aria_editorial_playlist","artist_decade",artistScope+":decade:2020")
        fun yearRows(id:String,year:Int)=(0..19).map{n->buildJsonObject{
            member(n).forEach{(k,v)->put(k,v)}
            put("evidence","exact_direct_nonvideo_artist_credit");put("artist_id",aid);put("recipe_id",id)
            put("credit_artist_count",1);put("original_year",year);put("year_evidence","earliest_known_ordinary_group_year")
        }}
        val source=AriaSignedAuthorialCatalog(generation,revision,Pages("genre",emptyMap()),Pages("catalog",emptyMap()),
            Pages("entities",mapOf(profileRoute to listOf(profile),artistScope to direct,
                yearRoute to yearRows(yearId,2020),"entity/aria_editorial_playlist/$decadeId/members" to yearRows(decadeId,2019)))){allowed}
        val discoveryId=ariaSignedCollectionId("aria_editorial_playlist","artist_discovery",artistScope)
        val relatedRoute="entity/musicbrainz_artist/$aid/aria_related_station_seed"
        val relatedRows=(0..7).map{n->buildJsonObject{
            member(60+n).forEach{(k,v)->put(k,v)}
            put("position",n);put("evidence","exact_collaborator_solo_nonvideo")
            put("artist_id",aid);put("related_artist_id",UUID(1,2).toString())
            put("recipe_id",discoveryId);put("credit_artist_count",1);put("credit","Related")
        }}
        val relatedSource=AriaSignedAuthorialCatalog(generation,revision,Pages("genre",emptyMap()),Pages("catalog",emptyMap()),
            Pages("entities",mapOf(profileRoute to listOf(profile),artistScope to direct,relatedRoute to relatedRows))){allowed}
        val relatedProfile=relatedSource.artistProfile(aid)!!
        val discovery=relatedSource.artistPlaylist(relatedProfile,relatedProfile.discovery!!)!!
        assertEquals(8,relatedSource.members(discovery)!!.members.size)
        val mixed=relatedSource.artistMixedStationQueue(relatedProfile,requireRelated=true)!!
        val options=artistStationOptions(relatedProfile,true)
        assertEquals(2,options.size)
        assertEquals(2,options.map{it.browseId}.distinct().size)
        assertEquals(1,artistStationOptions(relatedProfile,false).size)
        assertTrue(artistStationOptions(relatedProfile.copy(stationSelfSufficient=false),false).isEmpty())
        val window=mixed.next()!!
        assertEquals(20,window.candidates.size)
        assertEquals(listOf("Artist","Artist","Artist","Related","Related"),window.candidates.take(5).map{it.credit})
        assertEquals(8,window.candidates.count{it.credit=="Related"})
        assertTrue(mixed.contains(window.candidates.first()))
        val nextMixed=mixed.next()!!
        assertEquals(20,nextMixed.candidates.size)
        assertTrue(nextMixed.candidates.none{it.recordingId in window.candidates.map{r->r.recordingId}})
        val evidencePolicy="verified_artist_recipe_v1"
        val extended=ariaArtistCollectionTitles.keys.map{kind->
            JsonObject(recipe(kind,artistScope,6)+("member_policy" to JsonPrimitive(evidencePolicy)))
        }
        val extendedProfile=JsonObject(profile+("collections" to JsonArray(extended)))
        fun extraCatalog(invalid:Boolean):AriaSignedAuthorialCatalog{
            val routes=mutableMapOf(profileRoute to listOf(extendedProfile))
            for((offset,kind) in ariaArtistCollectionTitles.keys.withIndex()){
                val key=ariaSignedCollectionId("aria_editorial_playlist",kind,artistScope)
                routes["entity/aria_editorial_playlist/$key/members"]=(0..5).map{i->buildJsonObject{
                    member(i).forEach{(k,v)->put(k,v)}
                    putJsonObject("identity"){put("namespace","musicbrainz_recording");put("id",UUID(10L+offset,i.toLong()).toString())}
                    put("artist_id",aid);put("recipe_id",key);put("is_video",false)
                    put("evidence",evidencePolicy);put("credit_artist_count",if(kind=="artist_guest")2 else 1)
                    put("original_year",if(invalid)2000 else 2000+i)
                    put("group_id",UUID(5,i.toLong()).toString())
                    put("year_evidence","earliest_known_ordinary_group_year")
                    if(!invalid)put("artist_percentile",if(kind=="artist_deep_cuts")0.2 else 0.8)
                    put("version_type",if(invalid)"unknown" else if(kind=="artist_remixes")"remix" else kind.removePrefix("artist_"))
                    put("credit_role",if(invalid)"unknown" else "guest");put("proof_id","verified")
                    put("related_artist_id",if(invalid)aid else UUID(3,i.toLong()).toString())
                    put("relation",if(kind=="artist_related")"verified_similarity" else "documented_influence")
                }}
            }
            return AriaSignedAuthorialCatalog(generation,revision,Pages("genre",emptyMap()),Pages("catalog",emptyMap()),
                Pages("entities",routes)){allowed}
        }
        for(invalid in listOf(false,true)){
            val catalog=extraCatalog(invalid)
            val extendedArtist=checkNotNull(catalog.artistProfile(aid))
            assertEquals(9,extendedArtist.collections.size)
            for(def in extendedArtist.collections){
                val desc=catalog.artistPlaylist(extendedArtist,def)
                if(invalid)assertNull(def.recipe,desc) else {
                    val entry=checkNotNull(desc){def.recipe}
                    assertEquals(6,catalog.members(entry)!!.members.size)
                    assertNotNull(AriaSignedPlaylistPresentation(catalog,entry).handle{allowed})
                }
            }
        }
        val parsed=source.artistProfile(aid)!!
        assertEquals(44,parsed.recordings);assertEquals(8,parsed.discovery!!.eligibleRecordings)
        assertEquals(2020,parsed.years.single().bucket)
        val y=source.artistPlaylist(parsed,parsed.years.single())!!
        assertEquals(20,y.memberCount);assertEquals(20,source.members(y)!!.members.size)
        assertNotNull(AriaSignedPlaylistPresentation(source,y).handle{allowed})
        assertNull(source.artistPlaylist(parsed,parsed.decades.single()))
        assertNull(source.artistPlaylist(parsed,parsed.discovery!!))
        assertNull(source.artistMixedStationQueue(parsed,requireRelated=true))
        val mixedFallback=source.artistMixedStationQueue(parsed)!!
        assertEquals(20,mixedFallback.next()!!.candidates.size)
        assertNull(source.artistPlaylist(parsed.copy(title="Foreign"),parsed.years.single()))
        assertNull(source.artistProfile(UUID(1,2).toString()))
        assertNull(source.artistStationQueue(parsed.copy(title="Foreign")))
        val q=source.artistStationQueue(parsed)!!
        val one=q.next()!!;val two=q.next()!!;val end=q.next()!!
        assertEquals(listOf(20,20,4),listOf(one.candidates.size,two.candidates.size,end.candidates.size))
        val all=one.candidates+two.candidates+end.candidates
        assertEquals(44,all.map{it.recordingId}.distinct().size)
        assertTrue(all.all{it.credit=="Artist"});assertFalse(end.hasMore)
        assertFalse(q.contains(one.candidates.first()));assertTrue(q.contains(end.candidates.first()))
        allowed=false;assertNull(q.next());assertNull(source.artistProfile(aid))
    }
    @Test fun globalPeriodRecipesRequireExactYearEvidenceAndSeparateRoute(){
        val scope="catalog/recordings:decade:2020"
        val id=ariaSignedCollectionId("aria_editorial_playlist","global_decade",scope)
        val route="entity/aria_editorial_playlist/$id/members"
        val descriptor=buildJsonObject{
            putJsonObject("identity"){put("namespace","aria_editorial_playlist");put("id",id)}
            put("recipe","global_decade");put("scope",scope);put("title","Anos 2020")
            put("editorial_revision","c".repeat(64));put("generation",generation);put("recipe_version","aria-authorial-bank-v1")
            put("ownership","aria");put("member_route",route);put("member_count",6)
        }
        fun dated(year:Int)= (0..5).map{n->buildJsonObject{
            member(n).forEach{(k,v)->put(k,v)}
            put("evidence","exact_ordinary_release_group_year");put("original_year",if(n<3)year else 2021);put("year_evidence","earliest_known_ordinary_group_year")
        }}
        fun source(year:Int)=AriaSignedAuthorialCatalog(generation,revision,Pages("genre",emptyMap()),
            Pages("catalog",mapOf("catalog/aria_global_editorial_playlists" to listOf(descriptor),"catalog/aria_editorial_playlists" to listOf(descriptor))),
            Pages("entities",mapOf(route to dated(year)))){true}
        val s=source(2024);assertNull(s.playlists())
        val d=s.globalPlaylists()!!.rows.single();assertEquals(6,s.members(d)!!.members.size)
        val handle=checkNotNull(AriaSignedPlaylistPresentation(s,d).handle{true})
        assertEquals(2020,handle.stationDecade())
        assertTrue(checkNotNull(handle.signed).load())
        val seed=checkNotNull(handle.signed).rows.first()
        assertEquals("Estação da década de 2020",handle.stationSeedLabel(seed))
        assertNull(handle.stationSeedLabel(seed.copy()))
        val seeded=checkNotNull(AriaPlaylistStation.open(handle,seed){true})
        val rest=checkNotNull(seeded.next()).candidates
        assertEquals(5,rest.size)
        assertFalse(rest.any{it.recordingId==seed.musicBrainzId})
        val queue=checkNotNull(AriaPlaylistStation.open(handle){true})
        val window=checkNotNull(queue.next())
        assertEquals(listOf(2024,2021,2024,2021,2024,2021),
            window.candidates.map{it.row.getValue("original_year").jsonPrimitive.int})
        assertFalse(window.hasMore)
        assertNull(queue.next())
        assertNull(AriaPlaylistStation.open(handle.copy(signed=null)){true})
        val foreign=handle.copy(playlist=handle.playlist.copy(scope="catalog/recordings:decade:2010"))
        assertNull(AriaPlaylistStation.open(foreign){true})
        val wrong=source(2019);assertNull(wrong.members(wrong.globalPlaylists()!!.rows.single()))
    }
    @Test fun descriptorWindowsRejectBrokenTotalsSkippedPagesAndWrongRoutes(){
        val path="genre/$segment/aria_editorial_playlists"
        fun catalog(total:Int,next:AriaPagedCursor?):AriaSignedAuthorialCatalog {
            val bad=object:AriaStaticPageAccess{
                override val binding="root"
                override fun page(route:String,cursor:AriaPagedCursor?)=pageAt(route,0)
                override fun pageAt(route:String,page:Int)=AriaPagedCatalogPage(listOf(descriptor()),total,next)
            }
            return AriaSignedAuthorialCatalog(generation,revision,bad,bad,bad){true}
        }
        assertNull(catalog(2,null).playlists(segment))
        assertNull(catalog(1,AriaPagedCursor("root",path,1)).playlists(segment))
        assertNull(catalog(51,AriaPagedCursor("root",path,2)).playlists(segment))
        val source=catalog(1,null)
        assertNull(source.playlists(segment,AriaPagedCursor("root","genre/parent/aria_editorial_playlists",1)))
        assertNull(source.playlists(segment,AriaPagedCursor("old",path,1)))
        assertEquals(id,source.playlists(segment)!!.rows.single().id)
    }
    @Test fun rejectsForeignDescriptorAndWrongMemberOrdinal(){
        val wrong=buildJsonObject{descriptor().forEach{(k,v)->put(k,v)};put("scope","genre/foreign/tracks")}
        assertNull(session(descriptors=listOf(wrong)).playlists(segment))
        val rows=(0..52).map(::member).toMutableList()
        rows[50]=member(0)
        val s=session(rows)
        val d=s.playlists(segment)!!.rows.single()
        val first=s.members(d)!!
        assertNull(s.members(d,first))
    }
}
