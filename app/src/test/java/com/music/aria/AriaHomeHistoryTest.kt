package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.*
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
}
