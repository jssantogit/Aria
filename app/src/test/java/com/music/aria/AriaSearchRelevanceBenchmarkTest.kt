package com.music.aria

import com.music.aria.ui.*
import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AriaSearchRelevanceBenchmarkTest {
    private fun artist(key:String,name:String,identity:String?,trusted:Boolean=true,rank:Int=0)=
        AriaSearchCandidate(key,AriaSearchType.ARTIST,name,canonicalIdentity=identity,verifiedArtist=identity!=null,sourceRank=rank,precisionAnchor=trusted)
    private fun track(key:String,title:String,credit:String,artist:String?=null,official:Boolean=false,rank:Int=0,identity:String?=null)=
        AriaSearchCandidate(key,AriaSearchType.TRACK,title,credit,canonicalIdentity=identity,
            artistIdentities=artist?.let{setOf(it)}.orEmpty(),official=official,sourceRank=rank,precisionAnchor=true)

    /** Ground truth of the desired UI behavior, based on João's reference
     * screenshots (not a provider rank claim or live availability proof).
     * Synthetic IDs here test actual identity behavior. */
    @Test fun artistIntentShowsUniqueArtistAndOfficialAssociatedWorksNotKeywordNoise(){
        for((name,titles) in listOf(
            "NewJeans" to listOf("Ditto","New Jeans","Supernatural","How Sweet","Super Shy","Attention","OMG"),
            "ILLIT" to listOf("You're Under Arrest","It's Me","Pop","jellyous","Tick-Tack","Billyeoon Goyangi (Do the Dance)")
        )){
            val canonical="artist:$name"
            val one=artist("ams:$name",name,canonical,true)
            val two=artist("spotify:$name",name,canonical,true,rank=1)
            val noise=listOf(artist("other:$name","MOKA $name",null,false),artist("fake:$name",name,null,false),
                track("cover","$name Tribute","Unrelated",null,false),
                AriaSearchCandidate("irrelevant-playlist",AriaSearchType.PLAYLIST,"Top 100: Macau","",sourceRank=1))
            val works=titles.mapIndexed{i,title->track("t:$i",title,name,canonical,true,i+1,"recording:$i")}
            // A verified same-name title with the wrong parent is not official
            // work of this identity; unauthorized/unproven entries cannot fill.
            val unrelated=track("other-track",titles.first(),"Other Artist","artist:other",true)
            val ordered=rankAriaSearch(name,listOf(two,unrelated)+noise+works+one,requireCatalogConsensus=false)
            assertEquals(canonical,ordered.artistIntent)
            assertEquals(1,ordered.ranked.count{it.item.type==AriaSearchType.ARTIST})
            assertEquals(AriaSearchType.ARTIST,ordered.ranked.first().item.type)
            assertEquals(titles,ordered.ranked.drop(1).map{it.item.title})
            assertTrue(ordered.rejected.containsAll(noise.map{it.key}+unrelated.key))
        }
    }
    @Test fun compoundSearchNeedsCreditAndWorkAndDoesNotCollapseLiveRecordings(){
        val original=track("a","Ditto","NewJeans","artist:newjeans",true,1,"recording:original")
        val live=track("b","Ditto (Live)","NewJeans","artist:newjeans",true,2,"recording:live")
        val same=original.copy(key="spotify:duplicate",sourceRank=3)
        val noise=track("c","Ditto","Another Artist",rank=0)
        val wrong=track("d","Attention","NewJeans",rank=0)
        val result=rankAriaSearch("NewJeans Ditto",listOf(wrong,noise,original,live,same),requireCatalogConsensus=false)
        assertEquals(listOf("a","b"),result.ranked.map{it.item.key})
        assertTrue(result.rejected.containsAll(listOf("c","d","spotify:duplicate")))
    }
    @Test fun homonymsStaySeparateAndShortTokensDoNotMatchArbitraryNames(){
        val a=artist("a","IU","artist:one")
        val b=artist("b","IU","artist:two")
        val c=artist("c","Iuri",null)
        val res=rankAriaSearch("IU",listOf(c,a,b),requireCatalogConsensus=false)
        assertNull(res.artistIntent);assertEquals(listOf("a","b"),res.ranked.map{it.item.key})
        assertEquals("a",rankAriaSearch("newjens",listOf(artist("a","NewJeans",null)),requireCatalogConsensus=false).ranked.single().item.key)
    }

    @Test fun twoIndependentCatalogsOrOneVerifiedOfficialEditionNotTwoNames(){
        val standard="recording:omg"
        val exclusive="recording:omg-apple-version"
        val ams=AriaReferenceClaim(AriaReferenceCatalog.AMS,"ams-standard",standard,AriaIdentityProof.EXACT_NATIVE_LINK)
        val spotify=AriaReferenceClaim(AriaReferenceCatalog.SPOTIFY,"spotify-standard",standard,AriaIdentityProof.CONCORDANT_RECORDING_ISRC)
        assertEquals(AriaCatalogConfidence.CONSENSUS,ariaCatalogConfidence(standard,listOf(ams,spotify)))
        assertEquals(AriaCatalogConfidence.UNVERIFIED,ariaCatalogConfidence(standard,listOf(ams,ams.copy(nativeId="another-storefront-id"))))
        assertEquals(AriaCatalogConfidence.UNVERIFIED,ariaCatalogConfidence(standard,listOf(ams,spotify.copy(canonicalIdentity=exclusive))))
        assertEquals(AriaCatalogConfidence.UNVERIFIED,ariaCatalogConfidence(standard,listOf(ams,spotify.copy(proof=AriaIdentityProof.NAME_ONLY))))
        val only=AriaReferenceClaim(AriaReferenceCatalog.AMS,"ams-exclusive",exclusive,
            AriaIdentityProof.OFFICIAL_SOURCE_EDITION,officialCreditAndEdition=true)
        assertEquals(AriaCatalogConfidence.VERIFIED_SINGLE,ariaCatalogConfidence(exclusive,listOf(only)))
        val regular=track("standard","OMG","NewJeans",official=true,identity=standard).copy(catalogClaims=listOf(ams,spotify))
        val special=track("exclusive","OMG (Apple Music Version)","NewJeans",official=true,identity=exclusive).copy(catalogClaims=listOf(only))
        val noise=track("unconfirmed","OMG","NewJeans",identity="recording:noise")
        for(top in listOf(true,false)){
            val result=rankAriaSearch("OMG",listOf(noise,regular,special),topResults=top)
            assertEquals(setOf("standard","exclusive"),result.ranked.map{it.item.key}.toSet())
            assertTrue("unconfirmed" in result.rejected)
        }
    }

    /** Evaluate against the frozen actual 30-cell AMS historical review,
     * never use relevance labels as input to ranking. Report unresolved
     * labels and recall as well as precision; do not hide an empty cell. */
    @Test fun historicalAmsReferenceReportsPrecisionAndRecallWithoutShrinkingDenominator(){
        val file=listOf(File("docs/ams-search-relevance-20261126.json"),File("../docs/ams-search-relevance-20261126.json"))
            .first{it.isFile}
        val root=Json.parseToJsonElement(file.readText()).jsonObject
        val cells=root["cells"]!!.jsonArray
        assertEquals(30,cells.size)
        assertEquals(223,cells.sumOf{it.jsonObject["rows"]!!.jsonArray.size})
        data class Counts(var cases:Int=0,var totalRelevant:Int=0,var retainedRelevant:Int=0,
            var beforeRelevant:Int=0,var beforeJudged:Int=0,var beforeUnknown:Int=0,
            var afterRelevant:Int=0,var afterJudged:Int=0,var afterUnknown:Int=0,var afterReturned:Int=0)
        val counters=linkedMapOf<String,Counts>()
        for(raw in cells){
            val c=raw.jsonObject;val kind=c["kind"]!!.jsonPrimitive.content
            val type=when(kind){"artist"->AriaSearchType.ARTIST;"album"->AriaSearchType.ALBUM;"track"->AriaSearchType.TRACK;else->continue}
            val query=c["query"]!!.jsonPrimitive.content
            val rows=c["rows"]!!.jsonArray.map{it.jsonObject}
            val labels=rows.map{it["relevance"]!!.jsonPrimitive.content}
            val candidates=rows.mapIndexed{i,r->AriaSearchCandidate("r$i",type,
                r["title"]!!.jsonPrimitive.content,r["credit"]!!.jsonPrimitive.content,sourceRank=i,precisionAnchor=true)}
            val ranked=rankAriaSearch(query,candidates,requireCatalogConsensus=false).ranked.map{labels[it.item.key.removePrefix("r").toInt()]}
            val before=labels.take(5);val after=ranked.take(5)
            val stats=counters.getOrPut(kind){Counts()}
            stats.cases++;stats.totalRelevant+=labels.count{it=="relevant"}
            stats.retainedRelevant+=ranked.count{it=="relevant"}
            stats.beforeRelevant+=before.count{it=="relevant"};stats.beforeJudged+=before.count{it in setOf("relevant","irrelevant")}
            stats.beforeUnknown+=before.count{it=="unresolved"}
            stats.afterRelevant+=after.count{it=="relevant"};stats.afterJudged+=after.count{it in setOf("relevant","irrelevant")}
            stats.afterUnknown+=after.count{it=="unresolved"};stats.afterReturned+=after.size
        }
        for((kind,c) in counters){
            println("ARIA_SEARCH_CALIBRATION $kind "+buildJsonObject{
                put("cases",c.cases);put("before_top5_relevant",c.beforeRelevant);put("before_top5_judged",c.beforeJudged)
                put("before_top5_unresolved",c.beforeUnknown);put("after_top5_relevant",c.afterRelevant)
                put("after_top5_judged",c.afterJudged);put("after_top5_unresolved",c.afterUnknown)
                put("after_top5_returned",c.afterReturned);put("total_relevant",c.totalRelevant);put("retained_relevant",c.retainedRelevant)
            }.toString())
        }
        // Do not treat a more aggressive filter as high precision if it
        // removes too many independently judged relevant results.
        val total=counters.values.sumOf{it.totalRelevant}
        assertTrue(total>0)
        assertTrue(counters.values.sumOf{it.retainedRelevant}*100>=total*80)
    }
}
