package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.*
import com.music.aria.data.listening.*
import com.music.aria.ui.*
import java.time.LocalDate
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.Assert.*

class AriaHomeHistoryTest{
    private val week=LocalDate.of(2026,12,28)
    private val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
    private fun raw(id:String=this.id,age:Int=10,evidence:String="exact_original_album_anniversary",anniversary:String="2027-01-01")=buildJsonObject{
        put("identity",buildJsonObject{put("namespace","musicbrainz_release_group");put("id",id)})
        put("title","Album");put("credit","Artist");put("primary_type","Album")
        put("first_year",2017);put("first_month",1);put("first_day",1)
        put("anniversary_date",anniversary);put("anniversary_years",age);put("evidence",evidence)
    }
    @Test fun authenticatedHistoryMarkerMustBeExact54WeekWindow(){
        val marker=buildJsonObject{
            put("policy","home_original_album_anniversary_v1");put("first_week",week.toString())
            put("end_exclusive",week.plusWeeks(54).toString());put("weeks",54);put("rows",100)
        }
        val w=ariaHomeHistoryWindow(marker)!!
        assertEquals("home/anniversary/2026-12-28",w.route(LocalDate.of(2027,1,3)))
        assertNull(w.route(week.minusDays(1)))
        assertNull(w.route(week.plusWeeks(54)))
        assertNull(ariaHomeHistoryWindow(JsonObject(marker+("weeks" to JsonPrimitive(53)))))
        assertNull(ariaHomeHistoryWindow(JsonObject(marker+("policy" to JsonPrimitive("guessed")))))
    }
    @Test fun exactOriginalDateAndWeekAreRequiredAndDuplicatesFailClosed(){
        val route="home/anniversary/$week"
        val valid=ariaHomeAnniversaryRow(raw(),week)!!
        assertEquals("2017-01-01",valid.releaseDate)
        assertEquals("catalog:RELEASE_GROUP:$id",ariaPagedShelfCard(valid).browseId)
        assertNull(ariaHomeAnniversaryRow(raw(age=5),week))
        assertNull(ariaHomeAnniversaryRow(raw(evidence="reissue"),week))
        assertNull(ariaHomeAnniversaryRow(raw(anniversary="2027-01-08"),week))
        val base=appendAriaHomeHistoryPage(null,route,week,AriaPagedCatalogPage(listOf(raw()),1,null))!!
        assertEquals(1,base.rows.size)
        assertNull(appendAriaHomeHistoryPage(null,route,week,AriaPagedCatalogPage(listOf(raw(),raw()),2,null)))
        assertNull(appendAriaHomeHistoryPage(null,route,week,AriaPagedCatalogPage(listOf(raw(age=5)),1,null)))
        val card=ariaPagedShelfCard(valid)
        val other=HomeShelf("Existing",listOf(card))
        assertTrue(ariaHomeHistoryCards(base,listOf(other),emptyList()).isEmpty())
        assertEquals(listOf(card),ariaHomeHistoryCards(base,listOf(other),listOf(card.browseId!!)))
    }

    private fun mixTrack(i:Int, known:Boolean):MixTrack{
        val song=Song("track-$i","Song $i","Artist $i",null,localUri="content://media/$i")
        return MixTrack("$i",song,if(known)MixHistory("$i",8,3,4,12,300,300)else null,
            if(known)5.0 else null,"credit-${i%6}",setOf("Jazz"),setOf("Relax"),
            LocalDate.of(2026,12,25))
    }
    @Test fun replayMixesRequireEvidenceAndStayInTheSelectedWindow(){
        val tracks=(1..24).map{mixTrack(it,it<=12)}
        val day=LocalDate.of(2026,12,31)
        val mixes=buildReplayMixes(tracks,day,200,personalized=true)
        for(name in listOf("Favoritas","Mais ouvidas","Em repetição","Seu ano","Lançamentos","Novidades","Gênero","Década","Clima","Descobertas")){
            assertTrue(name,mixes.any{it.title.startsWith(name)})
        }
        val station=mixes.single{it.station}.tracks
        assertTrue(station.any{it.history==null})
        assertTrue(station.windowed(4).all{window->window.map{it.artist}.distinct().size==4})
        assertFalse(mixes.any{it.title.startsWith("Redescobrir")})
        assertTrue(mixes.all{it.tracks.distinctBy{t->t.id}.size==it.tracks.size})
        val next=buildReplayMixes(tracks,day.plusDays(1),200,personalized=true)
        assertFalse(next.any{it.title.startsWith("Lançamentos")||it.title.startsWith("Novidades")})
        assertNull(knownOriginalDate(listOf("2026-12-25","2026")))
        assertEquals(LocalDate.of(2000,1,1),knownOriginalDate(listOf("2026-12-25","2000-01-01")))
        assertFalse(buildReplayMixes(tracks.map{it.copy(history=null,rating=null,original=null)},day,200,personalized=true).isNotEmpty())
    }
    @Test fun staleAndExcludedTracksCannotSeedPersonalLists(){
        val old=(1..12).map{mixTrack(it,true).copy(history=MixHistory("$it",0,0,0,5,100,100),rating=null,original=null)}
        val day=LocalDate.of(2026,12,31)
        assertEquals("Redescobrir",buildReplayMixes(old,day,200,personalized=true).single().title.substringBefore(" ·"))
        assertTrue(buildReplayMixes(old.map{it.copy(song=it.song.copy(isVideo=true))},day,200,personalized=true).isEmpty())
        assertTrue(buildReplayMixes(old.map{it.copy(rating=1.0)},day,200,personalized=true).isEmpty())
        assertTrue(buildReplayMixes(old.map{it.copy(song=it.song.copy(isAudioPreview=true))},day,200,personalized=true).isEmpty())
        assertTrue(buildReplayMixes(old.map{it.copy(history=it.history!!.copy(lastEvent=250))},day,200,personalized=true).isEmpty())
    }

    @Test fun calendarWithoutConsentIgnoresRatingsAndHistoryAndExpires(){
        val day=LocalDate.of(2026,12,25)
        val tracks=(1..12).map{mixTrack(it,true).copy(moods=setOf("Natal"),
            growth=ReplayGrowth("$it",1,3))}
        val calendar=buildReplayMixes(tracks,day,200,personalized=false)
        assertEquals(setOf("Natal · na biblioteca","Lançamentos locais · 7 dias","Lançamentos de Jazz · 7 dias"),
            calendar.map{it.title}.toSet())
        assertTrue(calendar.flatMap{it.tracks}.all{it.rating==null && it.history==null && it.growth==null})
        assertFalse(buildReplayMixes(tracks,day.plusDays(1),200,false).any{it.title.startsWith("Natal")})
        assertFalse(buildReplayMixes(tracks.map{it.copy(moods=setOf("Festa"))},day,200,false)
            .any{it.title.startsWith("Natal")})
        assertTrue(buildReplayMixes(tracks.map{it.copy(original=day.plusDays(1),moods=emptySet())},
            day,200,false).isEmpty())
    }

    @Test fun growthRequiresBothPeriodsAndRanksByIncrease(){
        val day=LocalDate.of(2027,1,2)
        val tracks=(1..6).map{mixTrack(it,true).copy(growth=ReplayGrowth("$it",2,it+2L))}
        fun trend(items:List<MixTrack>)=buildReplayMixes(items,day,200,personalized=true).singleOrNull{it.title.startsWith("Em alta")}
        assertEquals(tracks.reversed(),trend(tracks)?.tracks)
        for(bad in listOf(ReplayGrowth("1",0,8),ReplayGrowth("1",4,4),ReplayGrowth("1",5,2),
            ReplayGrowth("other",1,4),null)){
            assertNull(trend(tracks.drop(1)+tracks.first().copy(growth=bad)))
        }
    }

    @Test fun catalogPersonalizationStaysOffEvenWithAccountOrSessionConsent(){
        assertFalse(com.music.aria.data.catalog.CatalogPersonalization.enabled)
        assertFalse(com.music.aria.data.catalog.CatalogPersonalization.allows(true))
        assertFalse(com.music.aria.data.catalog.CatalogPersonalization.allows(false))
        val day=LocalDate.of(2026,12,25)
        val tracks=(1..24).map{mixTrack(it,it<=12)}
        val neutral=buildReplayMixes(tracks,day,200)
        assertTrue(neutral.isNotEmpty())
        assertEquals(buildReplayMixes(tracks.map{it.copy(history=null,rating=null)},day,200),neutral)
        assertFalse(neutral.any{it.station})
    }
}
