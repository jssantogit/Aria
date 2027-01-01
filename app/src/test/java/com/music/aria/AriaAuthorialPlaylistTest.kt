package com.music.aria

import com.music.aria.data.catalog.metadata.AriaPagedCatalogPage
import com.music.aria.data.catalog.metadata.AriaPopularity
import com.music.aria.data.catalog.metadata.ariaChartScore
import com.music.aria.data.catalog.metadata.ariaPopularityScores
import com.music.aria.data.model.*
import com.music.aria.ui.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import com.music.aria.data.catalog.metadata.AriaRecordingStation
import com.music.aria.data.catalog.metadata.RecordingDataset
import com.music.aria.data.catalog.metadata.recordingConsensus
import kotlinx.coroutines.test.runTest

class AriaAuthorialPlaylistTest {
    private fun mb(n:Int)=UUID(1,n.toLong()).toString()
    private fun edge(seed:Int,id:Int,score:Int,artist:Int=id)=buildJsonObject{
        put("reference_mbid",mb(seed));put("recording_mbid",mb(id))
        put("recording_name","Same title");put("artist_credit_name","Credit $artist")
        put("score",score)
    }

    @Test fun directRecordingVotesRequireExactSeedAndDistinctDatasets(){
        val one=JsonArray(listOf(edge(1,1,500),edge(2,8,400),edge(1,3,20),edge(1,3,19),
            edge(1,4,1),edge(1,5,0),edge(1,6,-1),buildJsonObject{put("recording_name","Same title")}))
        val two=JsonArray(listOf(edge(1,7,90),edge(1,4,10)))
        val rows=recordingConsensus(mb(1),mapOf(RecordingDataset.LISTENS to one.toString(),
            RecordingDataset.MLHD to two.toString()))
        assertEquals(listOf(mb(4),mb(3),mb(7)),rows.map{it.recordingId})
        assertTrue(recordingConsensus(mb(1),mapOf(RecordingDataset.LISTENS to "broken")).isEmpty())
    }

    @Test fun recordingStationKeepsOneHealthyDatasetAndRevokesIssuedRows()=runTest{
        var enabled=true
        val body=JsonArray((1..46).map{edge(1,it,100-it,it%5)}).toString()
        val queue=AriaRecordingStation.open(mb(1),"Credit 2",{enabled}){source,id,current->
            assertEquals(mb(1),id)
            assertTrue(current())
            if(source==RecordingDataset.LISTENS)error("offline")
            body
        }!!
        val first=queue.next()!!
        assertEquals(20,first.candidates.size)
        assertEquals(mb(3),first.candidates.first().recordingId)
        assertTrue(first.hasMore)
        assertTrue(queue.contains(first.candidates.first()))
        val second=queue.next()!!
        assertFalse(queue.contains(first.candidates.first()))
        val last=queue.next()!!
        val all=first.candidates+second.candidates+last.candidates
        assertEquals(45,all.size)
        assertEquals(45,all.distinctBy{it.recordingId}.size)
        assertFalse(all.any{it.recordingId==mb(1)})
        assertFalse(last.hasMore)
        assertNull(queue.next())
        enabled=false
        assertFalse(queue.contains(last.candidates.first()))
        enabled=true
        assertFalse(queue.current())
    }

    @Test fun revokedAndInvalidRecordingRequestsNeverStart()=runTest{
        var reads=0
        var enabled=true
        val body=JsonArray(listOf(edge(1,2,1))).toString()
        assertNull(AriaRecordingStation.open("wrong","",{true}){_,_,_->reads++;body})
        assertEquals(0,reads)
        assertNull(AriaRecordingStation.open(mb(1),"",{enabled}){_,_,_->enabled=false;body})
        assertNull(AriaRecordingStation.open(mb(1),"",{true}){_,_,_->"[]"})
    }

    private fun row(n:Int,evidence:String="direct_recording_membership",credit:String="Artist ${n%10}",votes:Int=2)=buildJsonObject{
        putJsonObject("identity"){put("namespace","musicbrainz_recording");put("id",UUID(0,n.toLong()).toString())}
        put("title","Recording $n");put("credit",credit);put("duration_ms",120000)
        put("evidence",evidence);put("direct_votes",votes)
        if(evidence.startsWith("inferred_from_")){
            put("artist_votes",3);put("inferred_artist_mbid",UUID(1,n.toLong()).toString())
        }
    }
    private fun module(kind:String,rows:List<JsonObject>)=appendAriaPagedModule(null,"genre/exact/$kind",kind,
        AriaPagedCatalogPage(rows,rows.size,null))!!

    @Test fun ownGenrePlaylistsUseOnlyAdmittedSignedIdentityAndDoNotRepeatPanorama(){
        val direct=(1..28).map{row(it)}
        val inferred=(29..34).map{row(it,"inferred_from_artist_genre")}
        val unsupported=row(35,"direct_recording_membership",votes=0)
        val tracks=module("tracks",direct+inferred+unsupported)
        assertNull(tracks.authorialEvidence[UUID(0,35).toString()])
        val context=module("related_releases",(1..48).map{row(it,"official_tagged_release_context")})
        val playlists=ariaGenreAuthorialPlaylists("Example",listOf(tracks,context))
        assertEquals(listOf(AriaAuthorialRecipe.PANORAMA,AriaAuthorialRecipe.DISCOVERY),playlists.map{it.recipe})
        val panorama=playlists.first()
        val discovery=playlists.last()
        assertTrue(panorama.members.size>=20)
        assertTrue(panorama.members.map{it.musicBrainzId}.toSet().intersect(discovery.members.map{it.musicBrainzId}.toSet()).isEmpty())
        assertTrue(panorama.card.browseId!!.startsWith(ARIA_AUTHORIAL_PLAYLIST_PREFIX))
        assertEquals("Playlist do Aria",panorama.card.subtitle)
        assertNull(panorama.card.thumbnailUrl)
        assertEquals(BrowseType.PLAYLIST,panorama.page().type)
        assertEquals(emptyList<Song>(),(panorama.page().songs as UiState.Success).data)
        // Same signed route = same playlist ID in Home and Explore, even when
        // the later catalog has a different member revision.
        val home=ariaGenreAuthorialPlaylists("Example",listOf(tracks)).single()
        assertEquals(panorama.id,home.id)
        val later=ariaGenreAuthorialPlaylists("Example",listOf(module("tracks",direct))).single()
        assertEquals(panorama.id,later.id)
        assertNotEquals(panorama.revision,later.revision)
        var current=true
        val handle=AriaAuthorialPlaylistHandle(panorama){current}
        assertTrue(handle.contains(panorama.members.first()))
        current=false
        assertFalse(handle.contains(panorama.members.first()))
    }
    @Test fun subgenreCannotBorrowDiscoveryFromParentOrSibling(){
        val tracks=module("tracks",(1..28).map{row(it)})
        val context=module("related_releases",(31..58).map{row(it,"official_tagged_release_context")})
        assertEquals("exact",ariaGenreTrackSegment(tracks.route))
        for(route in listOf("genre/parent/related_releases","genre/sibling/related_releases",
                "genre/exact/related_artists","catalog/related_releases")){
            val playlists=ariaGenreAuthorialPlaylists("Child",listOf(tracks,context.copy(route=route)))
            assertEquals(listOf(AriaAuthorialRecipe.PANORAMA),playlists.map{it.recipe})
        }
        for(route in listOf("catalog/tracks","genre/exact/tracks/more","genre//tracks","genre/exact/albums"))
            assertNull(ariaGenreTrackSegment(route))
    }
    @Test fun sparseOrContextOnlyDoesNotManufactureGenrePanorama(){
        val sparse=module("tracks",(1..4).map{row(it)})
        assertTrue(ariaGenreAuthorialPlaylists("Example",listOf(sparse)).isEmpty())
        val unproven=module("tracks",(1..20).map{row(it,"official_tagged_release_context")})
        assertTrue(ariaGenreAuthorialPlaylists("Example",listOf(unproven)).isEmpty())
        assertNull(ariaAuthorialEvidence("tracks",row(1,"inferred_from_artist_genre").let{
            buildJsonObject{it.forEach{(k,v)->if(k!="inferred_artist_mbid")put(k,v)}}
        }))
    }

    @Test fun playlistStationSpreadsCreditsAndStopsOnRevocation(){
        val tracks=module("tracks",(1..36).map{row(it)})
        val base=ariaGenreAuthorialPlaylists("Example",listOf(tracks)).first()
        val playlist=base.copy(members=base.members.mapIndexed{i,r->r.copy(subtitle=if(i<2)"Same" else "Artist $i")})
        var active=true
        var enabled=true
        val handle=AriaAuthorialPlaylistHandle(playlist){active}
        val queue=checkNotNull(AriaPlaylistStation.open(handle){enabled})
        val window=checkNotNull(queue.next())
        assertEquals(20,window.candidates.size)
        assertEquals("Same",window.candidates.first().credit)
        assertTrue(window.candidates.drop(1).take(3).none{it.credit=="Same"})
        enabled=false
        assertNull(queue.next())
        assertFalse(queue.contains(window.candidates.first()))
        assertNull(AriaPlaylistStation.open(handle){enabled})
        enabled=true
        assertNull(queue.next())
        val reopened=checkNotNull(AriaPlaylistStation.open(handle){enabled})
        active=false
        assertNull(reopened.next())
        assertNull(AriaPlaylistStation.open(handle){true})
    }

    @Test fun genreSeedRequiresExactPanoramaMembershipAndNeverReturnsToQueue(){
        val tracks=module("tracks",(1..36).map{row(it)})
        val playlist=ariaGenreAuthorialPlaylists("Example",listOf(tracks)).first()
        var current=true
        val handle=AriaAuthorialPlaylistHandle(playlist){current}
        val seed=playlist.members.first()
        assertNull(AriaPlaylistStation.open(handle,seed.copy()){true})
        assertNull(AriaPlaylistStation.open(handle.copy(playlist=playlist.copy(
            recipe=AriaAuthorialRecipe.DISCOVERY)),seed){true})
        val queue=checkNotNull(AriaPlaylistStation.open(handle,seed){true})
        val batch=checkNotNull(queue.next())
        assertTrue(batch.candidates.none{it.recordingId==seed.musicBrainzId})
        assertNotEquals(seed.subtitle,batch.candidates.first().credit)
        current=false
        assertNull(queue.next())
        assertFalse(handle.canSeedGenreStation(seed))
    }

    @Test fun contextualRecipesRequireEvidenceOnEachExactRecording(){
        fun tagged(n:Int,proven:Boolean=true)=buildJsonObject{
            row(n,votes=if(n==10)0 else 2).forEach{(k,v)->put(k,v)}
            put("country_proven",proven)
            putJsonArray("artist_countries"){add("BR");add("XW")}
            put("recording_form_proven",proven)
            putJsonArray("recording_forms"){add("acoustic");add("instrumental")}
            for((field,tag) in mapOf("moods" to "Calmo","activities" to "Foco","scenes" to "Recife")){
                put(field+"_proven",proven)
                putJsonArray(field){add(tag)}
            }
            putJsonObject("genres"){
                put("Jazz","direct")
                put("Soul",if(proven)"predominant" else "context")
                put("Pop","context")
            }
            if(n==9)put("is_video",true)
        }
        val tracks=module("tracks",(1..10).map{tagged(it,it!=8)})
        val groups=tracks.contextPlaylists("Jazz")
        val start=1_800_000_000_000L
        assertEquals(86_400_000L,countryWaitMs(0L,start))
        assertEquals(86_400_000L,countryWaitMs(start,start-1))
        assertEquals(1L,countryWaitMs(start,start+86_399_999L))
        assertEquals(0L,countryWaitMs(start,start+86_400_000L))
        assertEquals(0L,countryWaitMs(start,start+172_800_000L))
        val hidden=visibleCountryRecipes(groups,false)
        assertEquals(6,hidden.size)
        assertFalse(hidden.any{it.recipe==AriaAuthorialRecipe.COUNTRY})
        assertEquals(groups,visibleCountryRecipes(groups,true))
        assertEquals(7,groups.size)
        assertEquals(7,groups.map{it.id}.distinct().size)
        assertEquals(setOf("acoustic","instrumental","mood","context_activity","scene","country_artists","genre_intersection"),
            groups.map{it.recipe.id}.toSet())
        val expected=(1..7).map{UUID(0,it.toLong()).toString()}.toSet()
        for(group in groups){
            assertEquals(expected,group.members.map{it.musicBrainzId}.toSet())
            val handle=AriaAuthorialPlaylistHandle(group){true}
            val queue=checkNotNull(AriaPlaylistStation.open(handle){true})
            assertEquals(expected,checkNotNull(queue.next()).candidates.map{it.recordingId}.toSet())
            val seed=group.members.first()
            if(group.recipe in setOf(AriaAuthorialRecipe.COUNTRY,AriaAuthorialRecipe.SCENE,
                    AriaAuthorialRecipe.MOOD,AriaAuthorialRecipe.ACTIVITY)){
                assertNotNull(handle.stationSeedLabel(seed))
                assertNull(handle.stationSeedLabel(seed.copy()))
                assertNull(handle.copy(playlist=group.copy(scope="foreign")).stationSeedLabel(seed))
                var enabled=true
                val scoped=checkNotNull(AriaPlaylistStation.open(handle,seed){enabled})
                assertEquals(expected-seed.musicBrainzId,checkNotNull(scoped.next()).candidates.map{it.recordingId}.toSet())
                enabled=false
                assertFalse(scoped.current())
            }else assertNull(handle.stationSeedLabel(seed))
        }
        assertTrue(groups.any{it.title=="Jazz × Soul"})
        assertTrue(module("tracks",(1..7).map{tagged(it,false)}).contextPlaylists("Jazz").isEmpty())
        assertTrue(module("tracks",(1..5).map{tagged(it)}).contextPlaylists("Jazz").isEmpty())
    }

    @Test fun overlapRequiresDifferentSignedRoutesAndAdmittedRecordingsInOneGeneration(){
        val cache=AriaGenreOverlap()
        val first=module("tracks",(1..8).map{row(it)}+row(9,votes=0))
        val second=module("tracks",(3..12).map{row(it)}).copy(route="genre/soul/tracks")
        assertTrue(cache.include("a","Jazz",first).facets.isEmpty())
        assertTrue(cache.include("a","Alias",first).facets.isEmpty())
        cache.include("a","Jazz",first)
        val joined=cache.include("a","Soul",second)
        val group=joined.contextPlaylists("Soul").single()
        assertEquals("Soul × Jazz",group.title)
        assertEquals((3..8).map{UUID(0,it.toLong()).toString()}.toSet(),
            group.members.map{it.musicBrainzId}.toSet())
        val reverse=cache.include("a","Jazz",first).contextPlaylists("Jazz").single()
        assertEquals(group.id,reverse.id)
        assertEquals(group.revision,reverse.revision)
        assertEquals(group.members,reverse.members)
        val alternative=cache.include("a","Soul",second.copy(route="genre/other/tracks"))
        assertNotEquals(group.id,alternative.contextPlaylists("Soul").single().id)
        assertTrue(cache.include("b","Soul",joined).facets.isEmpty())
        assertTrue(cache.include("b","Soul",second).facets.isEmpty())
        assertTrue(cache.include("a","Jazz",first).facets.isEmpty())
    }

    @Test fun popularityNormalizesCountsAndRedistributesOnlyObservedWeights(){
        assertNull(ariaChartScore(0,10))
        assertNull(ariaChartScore(11,10))
        assertNull(ariaChartScore(1,1))
        val scores=ariaPopularityScores(mapOf(
            "a" to AriaPopularity(10000L,ariaChartScore(1,100),ariaChartScore(10,10),0L),
            "b" to AriaPopularity(0L,null,null,100L),
            "c" to AriaPopularity(ams=0.25),
            "d" to AriaPopularity(-1L,2.0,Double.NaN,null)))
        assertEquals(0.65,scores.getValue("a"),1e-9)
        assertEquals(10.0/45.0,scores.getValue("b"),1e-9)
        assertEquals(0.25,scores.getValue("c"),1e-9)
        assertFalse("d" in scores)
        val ties=ariaPopularityScores(mapOf("a" to AriaPopularity(3L),"b" to AriaPopularity(3L),"c" to AriaPopularity(9L)))
        assertEquals(0.25,ties.getValue("a"),1e-9)
        assertEquals(ties["a"],ties["b"])
    }

    @Test fun rankingPrecedesCutoffAndPreservesIdentityAndCreditLimits(){
        val base=module("tracks",(1..18).map{row(it,credit=if(it>14)"One" else "Artist $it")})
        val values=(1..18).associate{UUID(0,it.toLong()).toString() to AriaPopularity(spotify=it.toLong())}
        val ranked=base.copy(popularity=values)
        val playlist=ariaGenreAuthorialPlaylists("Jazz",listOf(ranked)).single()
        val ids=playlist.members.map{UUID.fromString(it.musicBrainzId).leastSignificantBits.toInt()}
        assertEquals(listOf(18,17,16,14,13,12),ids.take(6))
        assertEquals(3,playlist.members.count{it.subtitle=="One"})
        assertEquals(playlist.id,ariaGenreAuthorialPlaylists("Jazz",listOf(base)).single().id)
        val reversed=ranked.copy(rows=ranked.rows.reversed())
        assertEquals(playlist.revision,ariaGenreAuthorialPlaylists("Jazz",listOf(reversed)).single().revision)
        val pool=ariaAuthorialCandidates(ranked).map{it.copy(evidence=AriaAuthorialEvidence.CONTEXT)}
        val discovery=checkNotNull(composeAriaAuthorialPlaylist(AriaAuthorialRecipe.DISCOVERY,
            ranked.route,"Jazz",pool,limit=6))
        assertEquals(UUID(0,10L).toString(),discovery.members.first().musicBrainzId)
    }

    @Test fun aMarketScoreDoesNotAssignAnArtistCountry(){
        val module=module("tracks",(1..10).map{row(it)})
        val ranked=module.copy(popularity=module.rows.associate{it.musicBrainzId to AriaPopularity(ams=1.0)})
        assertTrue(ranked.contextPlaylists("Metal").isEmpty())
    }

    @Test fun essentialsUseDirectProofFirstAndShareExclusionsAcrossRecipes(){
        val tracks=module("tracks",(1..80).map{
            if(it<=12)row(it) else row(it,"inferred_from_artist_genre")
        })
        val ranked=tracks.copy(popularity=(1..80).associate{
            UUID(0,it.toLong()).toString() to AriaPopularity(spotify=it.toLong())
        })
        val related=module("related_releases",(1..100).map{row(it,"official_tagged_release_context")})
        val lists=ariaGenreAuthorialPlaylists("Jazz",listOf(ranked,related))
        assertEquals(3,lists.size)
        val essentials=lists.single{it.recipe==AriaAuthorialRecipe.ESSENTIALS}
        val ids=essentials.members.map{UUID.fromString(it.musicBrainzId).leastSignificantBits}
        assertEquals((1L..12L).toSet(),ids.take(12).toSet())
        assertEquals(12L,ids.first())
        assertEquals(20,ids.size)
        assertEquals(10,essentials.members.take(10).map{it.subtitle}.distinct().size)
        assertTrue(essentials.members.groupingBy{it.subtitle}.eachCount().values.all{it<=3})
        val all=lists.flatMap{it.members}.map{it.musicBrainzId}
        assertEquals(all.size,all.distinct().size)
        val reverse=ariaGenreAuthorialPlaylists("Jazz",listOf(ranked.copy(rows=ranked.rows.reversed())))
        assertEquals(essentials,reverse.single{it.recipe==AriaAuthorialRecipe.ESSENTIALS})
        var allowed=true
        val handle=AriaAuthorialPlaylistHandle(essentials){allowed}
        assertNotNull(handle.playback(null,false))
        assertFalse(handle.canSeedGenreStation(essentials.members.first()))
        allowed=false
        assertNull(handle.playback(null,false))
    }

    @Test fun essentialsDoNotSplitSparsePoolsOrAdmitVideos(){
        val small=module("tracks",(1..45).map{row(it)})
        assertEquals(AriaAuthorialRecipe.PANORAMA,ariaGenreAuthorialPlaylists("Soul",listOf(small)).single().recipe)
        val video=JsonObject(row(46)+("is_video" to JsonPrimitive(true)))
        assertNull(ariaAuthorialEvidence("tracks",video))
        val one=module("tracks",(1..70).map{row(it,credit="Only One")})
        assertTrue(ariaGenreAuthorialPlaylists("Soul",listOf(one)).isEmpty())
    }
}
