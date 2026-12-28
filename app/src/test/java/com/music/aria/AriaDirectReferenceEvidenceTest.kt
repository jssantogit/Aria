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
    @Test fun fullCreditedEditionsCanConfirmWithoutMusicBrainz(){
        val a=artist(AriaReferenceCatalog.AMS,"a");val b=artist(AriaReferenceCatalog.YOUTUBE_MUSIC,"b")
        val match=matchDirectReferenceArtists(listOf(a,b)).single()
        assertEquals(2,match.editions.size)
        assertEquals(AriaCatalogConfidence.CONSENSUS,ariaCatalogConfidence(match.identity,match.claims))
        assertTrue(matchDirectReferenceArtists(listOf(a,b.copy(editions=b.editions.take(1)))).isEmpty())
        assertTrue(matchDirectReferenceArtists(listOf(a,b.copy(editions=b.editions.map{it.copy(completeOfficialAudio=false)}))).isEmpty())
        assertTrue(matchDirectReferenceArtists(listOf(a,b.copy(editions=b.editions.map{it.copy(creditedArtistIds=setOf("other"))}))).isEmpty())
        assertTrue(matchDirectReferenceArtists(listOf(a,b.copy(editions=b.editions.map{it.copy(tracks=it.tracks.map{r->r.copy(durationMs=r.durationMs+4000)})}))).isEmpty())
        assertTrue(matchDirectReferenceArtists(listOf(a,b,artist(AriaReferenceCatalog.YOUTUBE_MUSIC,"c"))).isEmpty())
        assertTrue(matchDirectReferenceArtists(listOf(a,b.copy(editions=b.editions.map{it.copy(title=it.title+" (Live)")}))).isEmpty())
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
        fun <T> appleValue(r:ProviderCallResult<AppleMusicWebEditorialResult<T>>?):T?=when(val o=(r as? ProviderCallResult.Success)?.value?.outcome){
            is AppleMusicWebOutcome.Complete->o.value;is AppleMusicWebOutcome.Partial->o.value;else->null}
        fun <T> ytValue(r:ProviderCallResult<YouTubeMusicCatalogResponse<T>>?):T?=when(val o=(r as? ProviderCallResult.Success)?.value?.outcome){
            is YouTubeMusicOutcome.Complete->o.value;is YouTubeMusicOutcome.Partial->o.value;else->null}
        val report=mutableListOf("case\tams_artist_candidates\tytm_artist_candidates\tams_artist_details\tytm_artist_details\tcommon_titles\tams_album_details\tytm_album_details\tams_complete\tytm_complete\tconfirmed_artists\tconfirmed_editions\tpaired_track_occurrences\tytm_missing_header\tytm_missing_tracklist\tytm_other_failure\tytm_audio_tracks\tytm_tracks_with_duration\tytm_exact_album_credit")
        var searches=0
        for((i,q) in listOf("NewJeans","ILLIT","Caligula's Horse","Ella Fitzgerald").withIndex()){
            val aRows=page(amsKey,q);val yRows=page(ytKey,q)
            searches+=listOfNotNull(aRows,yRows).size
            val aCandidates=aRows.orEmpty().filter{ariaSearchFold(it.title)==ariaSearchFold(q)}.take(3)
            val yCandidates=yRows.orEmpty().filter{ariaSearchFold(it.title)==ariaSearchFold(q)}.take(3)
            val aArtists=aCandidates.mapNotNull{row->appleValue(bounded{ams.artist(row.identity.nativeId,"br")})?.takeIf{
                it.identity.id==row.identity.nativeId&&it.identity.storefront=="br"&&ariaSearchFold(it.identity.title)==ariaSearchFold(q)}}
            val yArtists=yCandidates.mapNotNull{row->ytValue(bounded{yt.artist(row.identity.nativeId)})?.takeIf{
                it.id==row.identity.nativeId&&it.market=="br"&&ariaSearchFold(it.name)==ariaSearchFold(q)}}
            val aAll=aArtists.flatMap{it.albums+it.singlesAndEps}.distinctBy{it.id}
            val yAll=yArtists.flatMap{it.albums+it.singlesAndEps}.distinctBy{it.id}
            val common=aAll.map{directReferenceEditionTitle(it.title)}.toSet().intersect(yAll.map{directReferenceEditionTitle(it.title)}.toSet()).filter{it.isNotBlank()}.take(8).toSet()
            var aDetails=0;var yDetails=0;var aComplete=0;var yComplete=0
            var yMissingHeader=0;var yMissingTracklist=0;var yOtherFailure=0;var yAudio=0;var yDuration=0;var yCredit=0
            val artistEvidence=mutableListOf<DirectReferenceArtist>()
            for(artist in aArtists){
                val id=artist.identity.id;val title=artist.identity.title
                val editions=mutableListOf<DirectReferenceEdition>()
                for(ref in (artist.albums+artist.singlesAndEps).distinctBy{it.id}.filter{directReferenceEditionTitle(it.title) in common}.take(8)){
                    val result=bounded{ams.album(ref.id,"br")}
                    val response=appleValue(result)?:continue
                    aDetails++
                    val sourceComplete=(result as? ProviderCallResult.Success)?.value?.outcome is AppleMusicWebOutcome.Complete
                    val album=response.identity
                    val credits=response.artists.filter{it.kind==AppleMusicWebKind.ARTIST}.map{it.id}.toSet()
                    val official=sourceComplete&&!response.possiblyTruncated&&album.id==ref.id&&album.storefront=="br"&&
                        album.isCompilation!=true&&album.trackCount==response.tracks.size&&
                        response.tracks.isNotEmpty()&&response.tracks.all{it.kind==AppleMusicWebKind.SONG}
                    if(official)aComplete++
                    val tracks=response.tracks.mapIndexed{index,t->
                        val ids=if(t.artistId!=null)setOf(t.artistId) else if(credits==setOf(id)&&ariaSearchFold(t.artistName.orEmpty())==ariaSearchFold(title))setOf(id)else emptySet()
                        DirectReferenceTrack(t.id,t.title,t.durationMillis?:-1,index+1,
                            ids.filterNotNull().toSet())
                    }
                    editions+=DirectReferenceEdition(AriaReferenceCatalog.AMS,album.id,id,album.title,album.releaseDate?.take(4)?.toIntOrNull(),
                        official&&response.tracks.withIndex().all{(index,t)->(t.discNumber?:1)==1&&(t.trackNumber?:index+1)==index+1},credits,tracks)
                }
                artistEvidence+=DirectReferenceArtist(AriaReferenceCatalog.AMS,id,title,editions)
            }
            for(artist in yArtists){
                val editions=mutableListOf<DirectReferenceEdition>()
                for(ref in (artist.albums+artist.singlesAndEps).distinctBy{it.id}.filter{directReferenceEditionTitle(it.title) in common}.take(8)){
                    val result=bounded{yt.album(ref.id)}
                    val response=ytValue(result)
                    if(response==null){
                        val cause=(result as? ProviderCallResult.Failed)?.cause
                        when{
                            cause is YouTubeMusicProtocolException&&cause.message=="Missing YouTube Music collection title"->yMissingHeader++
                            cause is YouTubeMusicProtocolException&&cause.message?.contains("tracklist")==true->yMissingTracklist++
                            else->yOtherFailure++
                        }
                        continue
                    }
                    yDetails++
                    val sourceComplete=(result as? ProviderCallResult.Success)?.value?.outcome is YouTubeMusicOutcome.Complete
                    val credits=response.artists.mapNotNull{it.browseId}.toSet()
                    yAudio+=response.tracks.count{YouTubeMusicVideoFilter.isAllowedAudioTrack(it.musicVideoType)}
                    yDuration+=response.tracks.count{it.durationMs!=null}
                    if(artist.id in credits)yCredit++
                    val official=sourceComplete&&response.kind==YouTubeMusicKind.ALBUM&&response.id==ref.id&&response.market=="br"&&
                        response.releaseType in setOf(YouTubeMusicReleaseType.ALBUM,YouTubeMusicReleaseType.EP,YouTubeMusicReleaseType.SINGLE)&&
                        response.continuation==null&&response.filteredVideoCount==0&&response.rawPositionCount==response.tracks.size&&
                        response.tracks.isNotEmpty()&&response.tracks.all{it.kind==YouTubeMusicKind.SONG&&YouTubeMusicVideoFilter.isAllowedAudioTrack(it.musicVideoType)}
                    if(official)yComplete++
                    val tracks=response.tracks.map{t->
                        val ids=t.artists.mapNotNull{it.browseId}.toSet().ifEmpty{
                            if(credits==setOf(artist.id)&&t.artists.size==1&&ariaSearchFold(t.artists[0].name)==ariaSearchFold(artist.name))setOf(artist.id)else emptySet()
                        }
                        DirectReferenceTrack(t.id,t.title,t.durationMs?:-1,t.sourcePosition?:-1,ids)
                    }
                    editions+=DirectReferenceEdition(AriaReferenceCatalog.YOUTUBE_MUSIC,response.id,artist.id,response.title,response.releaseYear,official,credits,tracks)
                }
                artistEvidence+=DirectReferenceArtist(AriaReferenceCatalog.YOUTUBE_MUSIC,artist.id,artist.name,editions)
            }
            val matches=matchDirectReferenceArtists(artistEvidence)
            val row=listOf(i+1,aRows?.let{aCandidates.size}?:-1,yRows?.let{yCandidates.size}?:-1,aArtists.size,yArtists.size,common.size,
                aDetails,yDetails,aComplete,yComplete,matches.size,matches.sumOf{it.editions.size},
                matches.sumOf{m->m.editions.sumOf{it.left.tracks.size}},yMissingHeader,yMissingTracklist,yOtherFailure,yAudio,yDuration,yCredit).joinToString("\t")
            report+=row;println("ARIA_DIRECT_EVIDENCE "+row)
        }
        val dir=File(System.getenv("ARIA_DIRECT_REFERENCE_REPORT")?:"build/direct-reference-observation")
        check(dir.exists()||dir.mkdirs())
        File(dir,"direct-reference.tsv").writeText(report.joinToString("\n")+"\n")
        println("ARIA_DIRECT_COMPLETE cases=4 completed_search_reads=$searches no_musicbrainz=true spotify=not_tested_account_required")
        assertTrue("No live reference search response",searches>0)
    }
}
