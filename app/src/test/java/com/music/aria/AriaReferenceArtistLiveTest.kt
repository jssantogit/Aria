package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.catalog.provider.youtubemusic.*
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class AriaReferenceArtistLiveTest {
    @Test fun typedDetailsAreRequiredAndConflictsCannotPass(){
        val a=ReferenceArtistLink(AriaReferenceCatalog.AMS,"123")
        val y=ReferenceArtistLink(AriaReferenceCatalog.YOUTUBE_MUSIC,"UC123")
        val links=mapOf("alpha" to listOf(a,y))
        val details=listOf(ReferenceArtistDetail(a.catalog,a.nativeId,"Artist"),
            ReferenceArtistDetail(y.catalog,y.nativeId,"Artist"))
        assertEquals(AriaCatalogConfidence.CONSENSUS,
            ariaCatalogConfidence("alpha",referenceArtistClaims("alpha","Artist",links,details)))
        assertEquals(AriaCatalogConfidence.UNVERIFIED,
            ariaCatalogConfidence("alpha",referenceArtistClaims("alpha","Artist",links,details.take(1))))
        assertEquals(AriaCatalogConfidence.UNVERIFIED,ariaCatalogConfidence("alpha",
            referenceArtistClaims("alpha","Artist",links+("beta" to listOf(a)),details)))
        assertEquals(AriaCatalogConfidence.UNVERIFIED,ariaCatalogConfidence("alpha",
            referenceArtistClaims("alpha","Artist",links,details+ReferenceArtistDetail(a.catalog,a.nativeId,"Different"))))
        assertTrue(referenceArtistClaims("alpha","Artist",links,emptyList()).isEmpty())
    }

    private suspend fun <T> bounded(block:suspend ()->T):T? = withTimeoutOrNull(45_000L) {
        try{block()}catch(c:CancellationException){throw c}catch(_:Exception){null}
    }
    @Test fun actualReferenceArtistAndTrackLanding()=runBlocking{
        assumeTrue(System.getenv("ARIA_REFERENCE_LIVE")=="1")
        val caps=setOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.IDENTITY)
        val mbKey=BuiltInProviderKeys.MUSICBRAINZ
        val amsKey=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val ytKey=BuiltInProviderKeys.YOUTUBE_MUSIC
        val keys=listOf(mbKey,amsKey,ytKey)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors=keys.map{ProviderDescriptor(it,caps,ProviderReadiness.READY)},
            choices=caps.associateWith{keys.mapIndexed{i,key->ProviderChoice(key,true,i)}},
        ))
        val mb=MusicBrainzClient(admission={gate})
        val mbSearch=MusicBrainzCatalogSearch(mb)
        val ams=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission=RateLimitedProviderTransport{gate})),gate)
        val yt=YouTubeMusicCatalogGateway(YouTubeMusicTransport(guardedTransport=RateLimitedProviderTransport{gate}),gate)
        val reader=CatalogSearchAdapterReader(gate,listOf(AppleMusicWebSearchAdapter(ams),YouTubeMusicSearchAdapter(yt)))
        val report=mutableListOf("case\tmb_candidates\tmb_checked\tams_artist_rows\tytm_artist_rows\tams_linked\tytm_linked\tconsensus_artists\tams_tracks\tytm_tracks\tams_linked_credit_tracks\tytm_linked_credit_tracks")
        suspend fun page(key:ProviderKey,kind:CatalogSearchKind,q:String):List<CatalogSearchItem>?{
            val answer=bounded{reader.read(key,CatalogSearchRequest(kind,q,"br",1,20))}
            return (answer as? ProviderCallResult.Success)?.value?.takeUnless{it.partial}?.items
        }
        val corpus=listOf("NewJeans","ILLIT","Caligula's Horse","Ella Fitzgerald")
        var actualSourceReads=0
        for((index,q) in corpus.withIndex()){
            val aRows=page(amsKey,CatalogSearchKind.ARTIST,q)
            val yRows=page(ytKey,CatalogSearchKind.ARTIST,q)
            actualSourceReads+=listOfNotNull(aRows,yRows).size
            val aTracks=page(amsKey,CatalogSearchKind.TRACK,q)
            val yTracks=page(ytKey,CatalogSearchKind.TRACK,q)
            actualSourceReads+=listOfNotNull(aTracks,yTracks).size
            val hit=(bounded{mbSearch.searchArtists(q,15)} as? MusicBrainzCatalogSearchResult.Success)?.page
            val exact=hit?.items.orEmpty().filter{ariaSearchFold(it.name)==ariaSearchFold(q)}.take(8)
            val links=mutableMapOf<String,List<ReferenceArtistLink>>()
            for(row in exact){
                val raw=bounded{mb.get("artist/${row.musicBrainzId}",mapOf("fmt" to "json","inc" to "url-rels"),ProviderCapability.IDENTITY)}
                if(raw!=null)links[row.musicBrainzId]=referenceArtistLinks(row.musicBrainzId,raw)
            }
            val details=mutableListOf<ReferenceArtistDetail>()
            val sourceLinks=links.values.flatten().distinct()
            val aIds=sourceLinks.filter{it.catalog==AriaReferenceCatalog.AMS}.map{it.nativeId}
            if(aIds.isNotEmpty()){
                val result=bounded{ams.linkedArtistMetadata(aIds,"br")} as? ProviderCallResult.Success
                val out=result?.value?.outcome
                if(out is AppleMusicWebOutcome.Complete)out.value.filter{
                    it.kind==AppleMusicWebKind.ARTIST&&it.storefront=="br"&&it.id in aIds
                }.forEach{details+=ReferenceArtistDetail(AriaReferenceCatalog.AMS,it.id,it.title)}
            }
            for(link in sourceLinks.filter{it.catalog==AriaReferenceCatalog.YOUTUBE_MUSIC}){
                val result=bounded{yt.artist(link.nativeId)} as? ProviderCallResult.Success
                val out=result?.value?.outcome
                if(out is YouTubeMusicOutcome.Complete){
                    val item=out.value
                    if(item.id==link.nativeId&&item.market.equals("br",true))
                        details+=ReferenceArtistDetail(link.catalog,item.id,item.name)
                }
            }
            val confirmed=exact.mapNotNull{row->
                val claims=referenceArtistClaims(row.musicBrainzId,row.name,links,details)
                claims.takeIf{ariaCatalogConfidence(row.musicBrainzId,it)==AriaCatalogConfidence.CONSENSUS}
            }
            val aConfirmed=confirmed.flatten().filter{it.catalog==AriaReferenceCatalog.AMS}.map{it.nativeId}.toSet()
            val yConfirmed=confirmed.flatten().filter{it.catalog==AriaReferenceCatalog.YOUTUBE_MUSIC}.map{it.nativeId}.toSet()
            // These are scoped credit observations, NOT recording identity confirmation.
            val values=listOf(index+1,exact.size,links.size,aRows?.size?:-1,yRows?.size?:-1,
                details.count{it.catalog==AriaReferenceCatalog.AMS},details.count{it.catalog==AriaReferenceCatalog.YOUTUBE_MUSIC},
                confirmed.size,aTracks?.size?:-1,yTracks?.size?:-1,
                aTracks?.count{it.artistNativeId?.let(aConfirmed::contains)==true}?:-1,yTracks?.count{it.artistNativeId?.let(yConfirmed::contains)==true}?:-1)
            val line=values.joinToString("\t")
            report+=line;println("ARIA_REFERENCE_LIVE_CASE "+line)
        }
        val dir=File(System.getenv("ARIA_REFERENCE_REPORT")?:"build/reference-observation")
        check(dir.exists()||dir.mkdirs())
        File(dir,"reference-artist-observation.tsv").writeText(report.joinToString("\n")+"\n")
        println("ARIA_REFERENCE_LIVE_COMPLETE cases=${corpus.size} completed_search_reads=$actualSourceReads spotify=not_tested_account_required track_identity=not_verified")
        assertTrue("No live reference catalog search response; observation inconclusive",actualSourceReads>0)
    }
}
