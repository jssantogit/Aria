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

class AriaDirectReferenceEvidenceTest {
    private fun artist(source:AriaReferenceCatalog,id:String):DirectReferenceArtist {
        val editions=listOf("Blue","Red").mapIndexed{e,title->
            DirectReferenceEdition(source,"$id-$e",id,title,2025,true,setOf(id),
                (1..2).map{n->DirectReferenceTrack("$id-$e-$n","Song $e $n",180_000L+n*500,n,setOf(id))})
        }
        return DirectReferenceArtist(source,id,"Artist",editions)
    }
    @Test fun multiDiscPhysicalPositionProofIsCompleteAndContiguous(){
        assertEquals(listOf(1,2,3,4),referencePhysicalPositions(listOf(1 to 1,1 to 2,2 to 1,2 to 2),true))
        assertNull(referencePhysicalPositions(listOf(1 to 1,2 to 2),true))
        assertNull(referencePhysicalPositions(listOf(1 to 1,3 to 1),true))
        assertNull(referencePhysicalPositions(listOf(1 to 1,2 to null),true))
        assertNull(referencePhysicalPositions(listOf(1 to 1,2 to 1),false))
        assertEquals(listOf(1,2),referencePhysicalPositions(listOf(null to null,null to null),true))
    }
    @Test fun fullCreditedEditionsCanConfirmWithoutMusicBrainz(){
        val a=artist(AriaReferenceCatalog.AMS,"a");val b=artist(AriaReferenceCatalog.YOUTUBE_MUSIC,"b")
        val match=matchDirectReferenceArtists(listOf(a,b)).single()
        assertEquals(2,match.editions.size)
        val spotify=artist(AriaReferenceCatalog.SPOTIFY,"s")
        val withSpotify=matchDirectReferenceArtists(listOf(a,spotify)).single()
        assertEquals(AriaCatalogConfidence.CONSENSUS,ariaCatalogConfidence(withSpotify.identity,withSpotify.claims))
        assertEquals(setOf(AriaReferenceCatalog.AMS,AriaReferenceCatalog.SPOTIFY),withSpotify.claims.map{it.catalog}.toSet())
        val spotifyYtm=matchDirectReferenceArtists(listOf(spotify,b)).single()
        assertEquals(AriaCatalogConfidence.CONSENSUS,ariaCatalogConfidence(spotifyYtm.identity,spotifyYtm.claims))
        assertEquals(AriaCatalogConfidence.CONSENSUS,ariaCatalogConfidence(match.identity,match.claims))
        assertTrue(matchDirectReferenceArtists(listOf(a,b.copy(editions=b.editions.take(1)))).isEmpty())
        assertTrue(matchDirectReferenceArtists(listOf(a,b.copy(editions=b.editions.map{it.copy(completeOfficialAudio=false,officialArtistAlbumContext=false)}))).isEmpty())
        assertTrue(matchDirectReferenceArtists(listOf(a,b.copy(editions=b.editions.map{it.copy(creditedArtistIds=setOf("other"))}))).isEmpty())
        assertTrue(matchDirectReferenceArtists(listOf(a,b.copy(editions=b.editions.map{it.copy(tracks=it.tracks.map{r->r.copy(durationMs=r.durationMs+4000)})}))).isEmpty())
        assertTrue(matchDirectReferenceArtists(listOf(a,b,artist(AriaReferenceCatalog.YOUTUBE_MUSIC,"c"))).isEmpty())
        assertTrue(matchDirectReferenceArtists(listOf(a,b.copy(editions=b.editions.map{it.copy(title=it.title+" (Live)")}))).isEmpty())
    }

    @Test fun partialAudioOccurrencesCanCorroborateArtistButNotIncompleteAlbum(){
        val a=artist(AriaReferenceCatalog.AMS,"a")
        val y=artist(AriaReferenceCatalog.YOUTUBE_MUSIC,"y")
        // One video omitted, with no invented track. Two actual album
        // contexts and three matched official audio slots remain.
        val partial=y.copy(editions=listOf(y.editions[0],y.editions[1].copy(
            completeOfficialAudio=false,officialArtistAlbumContext=true,
            tracks=y.editions[1].tracks.take(1).map{it.copy(contextualCredit=true)})))
        val proof=matchDirectReferenceArtists(listOf(a,partial)).single()
        assertEquals(1,proof.editions.size);assertEquals(1,proof.partialAnchors.size)
        assertEquals(1,proof.partialAnchors.single().tracks.size)
        val graph=buildVerifiedReferenceGraph(listOf(proof))
        assertEquals(1,graph.groups.count{it.type==AriaSearchType.ARTIST})
        assertEquals(1,graph.groups.count{it.type==AriaSearchType.ALBUM})
        assertEquals(3,graph.groups.count{it.type==AriaSearchType.TRACK})
        val contradictory=partial.copy(editions=listOf(partial.editions[0],partial.editions[1].copy(
            tracks=partial.editions[1].tracks.map{it.copy(title="Different version")})))
        assertTrue(matchDirectReferenceArtists(listOf(a,contradictory)).isEmpty())
        val contextualA=a.copy(editions=listOf(a.editions[0],a.editions[1].copy(
            tracks=a.editions[1].tracks.map{it.copy(contextualCredit=true)})))
        assertTrue(matchDirectReferenceArtists(listOf(contextualA,partial)).isEmpty())
        val video=partial.copy(editions=listOf(partial.editions[0],partial.editions[1].copy(
            tracks=partial.editions[1].tracks.map{it.copy(explicitAudio=false)})))
        assertTrue(matchDirectReferenceArtists(listOf(a,video)).isEmpty())
    }

    private suspend fun <T> bounded(block:suspend ()->T):T?=withTimeoutOrNull(45_000L){
        try{block()}catch(c:CancellationException){throw c}catch(_:Exception){null}
    }
    @Test fun actualDirectDiscographyEvidence()=runBlocking{
        assumeTrue(System.getenv("ARIA_DIRECT_REFERENCE_LIVE")=="1")
        val amsKey=BuiltInProviderKeys.APPLE_MUSIC_WEB;val ytKey=BuiltInProviderKeys.YOUTUBE_MUSIC
        val keys=listOf(amsKey,ytKey)
        val caps=setOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors=keys.map{ProviderDescriptor(it,caps,ProviderReadiness.READY)},
            choices=caps.associateWith{keys.mapIndexed{i,key->ProviderChoice(key,true,i)}}))
        val ams=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission=RateLimitedProviderTransport{gate})),gate)
        val yt=YouTubeMusicCatalogGateway(YouTubeMusicTransport(guardedTransport=RateLimitedProviderTransport{gate}),gate)
        val reader=CatalogSearchAdapterReader(gate,listOf(AppleMusicWebSearchAdapter(ams),YouTubeMusicSearchAdapter(yt)))
        suspend fun page(key:ProviderKey,q:String):List<CatalogSearchItem>?{
            val result=bounded{reader.read(key,CatalogSearchRequest(CatalogSearchKind.ARTIST,q,"br",1,20))}
            return (result as? ProviderCallResult.Success)?.value?.takeUnless{it.partial}?.items
        }
        val reference=AriaDirectReferenceReader(gate,{gate},ams,yt)
        val report=mutableListOf("case\tams_artist_candidates\tytm_artist_candidates\tams_artist_details\tytm_artist_details\tcommon_titles\tams_album_details\tytm_album_details\tams_complete\tytm_complete\tconfirmed_artists\tconfirmed_editions\tpaired_track_occurrences\tytm_missing_header\tytm_missing_tracklist\tytm_other_failure\tytm_audio_tracks\tytm_tracks_with_duration\tytm_exact_album_credit")
        var searches=0
        for((i,q) in listOf("NewJeans","ILLIT","Caligula's Horse","Ella Fitzgerald").withIndex()){
            val aRows=page(amsKey,q);val yRows=page(ytKey,q)
            searches+=listOfNotNull(aRows,yRows).size
            val aCandidates=aRows.orEmpty().filter{ariaSearchFold(it.title)==ariaSearchFold(q)}.take(3)
            val yCandidates=yRows.orEmpty().filter{ariaSearchFold(it.title)==ariaSearchFold(q)}.take(3)
            val aArtists=aCandidates.mapNotNull{row->reference.artist(AriaDirectReferenceReader.Seed(
                AriaReferenceCatalog.AMS,row.identity.nativeId,row.title))}
            val yArtists=yCandidates.mapNotNull{row->reference.artist(AriaDirectReferenceReader.Seed(
                AriaReferenceCatalog.YOUTUBE_MUSIC,row.identity.nativeId,row.title))}
            val aAll=aArtists.flatMap{it.refs}.distinctBy{it.id}
            val yAll=yArtists.flatMap{it.refs}.distinctBy{it.id}
            val common=aAll.map{directReferenceEditionTitle(it.title)}.toSet().intersect(yAll.map{directReferenceEditionTitle(it.title)}.toSet()).filter{it.isNotBlank()}.take(8).toSet()
            var aDetails=0;var yDetails=0;var aComplete=0;var yComplete=0
            var yMissingHeader=0;var yMissingTracklist=0;var yOtherFailure=0;var yAudio=0;var yDuration=0;var yCredit=0
            val artistEvidence=mutableListOf<DirectReferenceArtist>()
            val yReasons=sortedMapOf<String,Int>()
            for(anchor in aArtists+yArtists){
                val editions=mutableListOf<DirectReferenceEdition>()
                for(ref in anchor.refs.filter{directReferenceEditionTitle(it.title) in common}.take(8)){
                    val read=reference.edition(anchor,ref)
                    val e=read.edition
                    if(anchor.seed.catalog==AriaReferenceCatalog.YOUTUBE_MUSIC)read.reasons.forEach{reason->yReasons[reason]=(yReasons[reason]?:0)+1}
                    if(anchor.seed.catalog==AriaReferenceCatalog.AMS){
                        if(e!=null)aDetails++
                        if(e?.completeOfficialAudio==true)aComplete++
                    }else{
                        if(e!=null)yDetails++
                        if(e?.completeOfficialAudio==true)yComplete++
                        when(read.failure){
                            AriaDirectReferenceReader.Failure.MISSING_HEADER->yMissingHeader++
                            AriaDirectReferenceReader.Failure.MISSING_TRACKLIST->yMissingTracklist++
                            null->Unit
                            else->yOtherFailure++
                        }
                        yAudio+=read.explicitAudioRows;yDuration+=read.durationRows
                        if(read.exactCredit)yCredit++
                    }
                    if(e!=null)editions+=e
                }
                if(anchor.current())artistEvidence+=DirectReferenceArtist(anchor.seed.catalog,anchor.seed.nativeId,anchor.title,editions)
            }
            val matches=matchDirectReferenceArtists(artistEvidence)
            val row=listOf(i+1,aRows?.let{aCandidates.size}?:-1,yRows?.let{yCandidates.size}?:-1,aArtists.size,yArtists.size,common.size,
                aDetails,yDetails,aComplete,yComplete,matches.size,matches.sumOf{it.editions.size},
                matches.sumOf{m->m.editions.sumOf{it.left.tracks.size}},yMissingHeader,yMissingTracklist,yOtherFailure,yAudio,yDuration,yCredit).joinToString("\t")
            report+=row;println("ARIA_DIRECT_EVIDENCE "+row)
            println("ARIA_DIRECT_REJECTIONS case=${i+1} "+yReasons.entries.joinToString(","){(k,v)->"$k=$v"})
        }
        val dir=File(System.getenv("ARIA_DIRECT_REFERENCE_REPORT")?:"build/direct-reference-observation")
        check(dir.exists()||dir.mkdirs())
        File(dir,"direct-reference.tsv").writeText(report.joinToString("\n")+"\n")
        println("ARIA_DIRECT_COMPLETE cases=4 completed_search_reads=$searches no_musicbrainz=true spotify=not_tested_account_required")
        assertTrue("No live reference search response",searches>0)
    }
}
