package com.music.aria

import com.music.aria.data.providers.*
import com.music.aria.data.catalog.metadata.*
import com.music.aria.ui.*
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Runtime UI-session path, not a parallel fixture ranker. Uses the three
 * native public adapters, independent proof reader, current authority,
 * and exact same strict projection that Android displays. */
class AriaVerifiedSearchSessionLiveTest{
    @Test fun actualCommittedPublicSearch()=runBlocking{
        assumeTrue(System.getenv("ARIA_VERIFIED_SESSION_LIVE")=="1")
        val keys=listOf(BuiltInProviderKeys.APPLE_MUSIC_WEB,BuiltInProviderKeys.SPOTIFY,BuiltInProviderKeys.YOUTUBE_MUSIC)
        val caps=setOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.ARTIST_ARTWORK,ProviderCapability.RELEASE_ARTWORK)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors=keys.map{ProviderDescriptor(it,caps,ProviderReadiness.READY)},
            choices=caps.associateWith{keys.mapIndexed{i,k->ProviderChoice(k,true,i)}}))
        val session=AriaContributionUiSession(this,{gate})
        val corpus=listOf("NewJeans","ILLIT","Caligula's Horse","Ella Fitzgerald","NewJeans Ditto","NewJeans OMG")
        val report=mutableListOf("case\tsettled\tvisible\tartists\talbums\ttracks\tmatching_artist\tmatching_track\tams_representatives\tspotify_representatives\tytm_representatives\tconsensus\tverified_single\tduplicate_identity\tlatency_ms\traw_candidates\tseeds\tcompound_hints\tsupplemental\tgraph_artists\tgraph_tracks\twith_artwork\tproof_target_tracks\tcandidate_target_tracks\tverified_official_labels\tfirst_visible_ms")
        var exactArtistCases=0;var exactTrackCases=0;var officialVariant=false
        val exactAlbums=linkedSetOf<Long>()
        for((i,q) in corpus.withIndex()){
            val start=System.currentTimeMillis()
            session.start(q,CatalogSearchKind.entries.toSet())
            val first=withTimeoutOrNull(180_000L){session.search.first{it.query==q&&(it.rows.isNotEmpty()||!it.loading)}}
            val firstMs=if(first?.rows?.isNotEmpty()==true)System.currentTimeMillis()-start else -1L
            val settled=withTimeoutOrNull(180_000L){session.search.first{it.query==q&&!it.loading}}!=null
            val all=session.visibleVerifiedRows().take(20)
            // Local handoff only. Never upload CDN URLs or use a user account.
            System.getenv("ARIA_ART_SAMPLE")?.let { folder->
                exactAlbums+=all.flatMap{it.artworkSources}.mapNotNull{it.appleAlbumId}
                check(all.flatMap{it.artworkSources}.none{it.url?.contains('{')==true})
                val input=File(folder,"case-$i")
                input.parentFile.mkdirs()
                input.writeText(all.take(6).joinToString("\n"){row->
                    row.artworkSources.mapNotNull{src->src.url?.takeIf{url->
                        url.startsWith("https://") && url.none(Char::isISOControl)
                    }?.let{src.provider.providerId+"="+it}}.joinToString("\t").ifEmpty{"-"}
                })
            }
            val proof=all.mapNotNull{session.visibleProof(it)}
            val artists=all.filter{it.identity.kind==CatalogSearchKind.ARTIST}
            val tracks=all.filter{it.identity.kind==CatalogSearchKind.TRACK}
            val albums=all.filter{it.identity.kind==CatalogSearchKind.ALBUM}
            val targetArtist=artists.count{ariaSearchFold(it.title)==ariaSearchFold(q)}
            val targetTrack=if(i>=4)tracks.count{t->
                val wanted=if(i==4)"ditto" else "omg"
                (ariaSearchFold(t.title)==wanted||ariaSearchFold(t.title).startsWith("$wanted "))&&
                    ariaSearchFold(t.subtitle.orEmpty())=="newjeans"
            }else 0
            if(i<4&&targetArtist==1)exactArtistCases++
            if(i>=4&&targetTrack>0)exactTrackCases++
            if(i==5)officialVariant=all.any{row->
                val key=referenceSearchKey(row)
                "omg" in ariaSearchFold(row.title).split(' ')&&key?.catalog==AriaReferenceCatalog.AMS&&
                    officialSourceEditionLabel(key.catalog,row.title)&&
                    session.visibleProof(row)?.let{p->ariaCatalogConfidence(p.identity,p.claims)!=AriaCatalogConfidence.UNVERIFIED}==true
            }
            val counts=proof.map{ariaCatalogConfidence(it.identity,it.claims)}
            val duplicate=proof.map{it.identity}.size-proof.map{it.identity}.distinct().size
            val diagnostics=session.proofDiagnostics()
            val line=listOf(i+1,settled,all.size,artists.size,albums.size,tracks.size,targetArtist,targetTrack,
                all.count{it.identity.provider==BuiltInProviderKeys.APPLE_MUSIC_WEB},
                all.count{it.identity.provider==BuiltInProviderKeys.SPOTIFY},
                all.count{it.identity.provider==BuiltInProviderKeys.YOUTUBE_MUSIC},
                counts.count{it==AriaCatalogConfidence.CONSENSUS},counts.count{it==AriaCatalogConfidence.VERIFIED_SINGLE},
                duplicate,System.currentTimeMillis()-start,diagnostics.rawRows,diagnostics.seeds,diagnostics.compoundHints,diagnostics.supplemental,diagnostics.graphArtists,diagnostics.graphTracks,all.count{!it.artworkUrl.isNullOrBlank()},diagnostics.graphTargetTracks,diagnostics.candidateTargetTracks,
                all.filter{r->referenceSearchKey(r)?.let{officialSourceEditionLabel(it.catalog,r.title)}==true}
                    .joinToString(" | "){it.title.replace(Regex("[\\t\\r\\n]")," ")},firstMs).joinToString("\t")
            report+=line
            assertEquals("Every displayed row retains current evidence",all.size,proof.size)
            assertTrue(counts.none{it==AriaCatalogConfidence.UNVERIFIED})
            assertEquals(0,duplicate)
        }
        // Return to the exact first query within the short memo lifetime.
        // Measure instant proven display separately from the live refresh.
        val repeatStart=System.currentTimeMillis()
        session.start(corpus.first(),CatalogSearchKind.entries.toSet())
        val immediate=session.visibleVerifiedRows().take(20)
        val immediateProof=immediate.mapNotNull{session.visibleProof(it)}
        val memoMs=System.currentTimeMillis()-repeatStart
        assertEquals("Cached visible rows must still have current proof",immediate.size,immediateProof.size)
        assertTrue(immediateProof.none{ariaCatalogConfidence(it.identity,it.claims)==AriaCatalogConfidence.UNVERIFIED})
        val repeatSettled=withTimeoutOrNull(180_000L){session.search.first{it.query==corpus.first()&&!it.loading}}!=null
        val repeated=session.visibleVerifiedRows().take(20)
        assertTrue(repeatSettled&&repeated.count{it.identity.kind==CatalogSearchKind.ARTIST&&ariaSearchFold(it.title)=="newjeans"}==1)
        report+="repeat\t$repeatSettled\t${repeated.size}\tinstant_proven=${immediate.size}\tmemo_ms=$memoMs\trefresh_ms=${System.currentTimeMillis()-repeatStart}"
        session.clear()
        System.getenv("ARIA_ART_SAMPLE")?.let{folder->
            val cap=ProviderCapability.RELEASE_ARTWORK
            val itunes=BuiltInProviderKeys.ITUNES
            val caa=BuiltInProviderKeys.COVER_ART_ARCHIVE
            val fallbackGate=ProviderPolicyGate(ProviderCapabilityPolicy(
                listOf(itunes,caa).map{ProviderDescriptor(it,setOf(cap),ProviderReadiness.READY)},
                mapOf(cap to listOf(ProviderChoice(itunes,true,0),ProviderChoice(caa,true,1)))))
            val client=ItunesCatalogClient(KtorItunesCatalogTransport(admission=RateLimitedProviderTransport{fallbackGate})){fallbackGate}
            val archive=CoverArtArchive(PolicyGuardedCoverArtArchiveTransport(KtorCoverArtArchiveTransport(),{fallbackGate}))
            val extras=mutableListOf<String>()
            for(id in exactAlbums.take(3)){
                val result=client.lookupAlbumForArtwork(id,"br") as? ItunesCatalogResult.Success
                result?.items?.singleOrNull{it.id==id&&it.type==ItunesCatalogItemType.ALBUM&&it.storefront=="br"}?.artworkUrl?.let{
                    extras+=itunes.providerId+"="+it
                }
            }
            val mb=File(folder,"releases")
            if(mb.exists())for(id in mb.readLines().take(3)){
                kotlinx.coroutines.delay(1100)
                archive.findPublicReleaseFront(id)?.let{extras+=caa.providerId+"="+it}
            }
            if(extras.isNotEmpty())File(folder,"case-extras").writeText(extras.joinToString("\n"))
            // Independently exercise the alternatives, without changing the real source order.
            for(key in keys){
                val sample=File(folder).listFiles().orEmpty().filter{it.name.matches(Regex("case-[0-9]+"))}
                    .flatMap{it.readLines()}.flatMap{it.split('\t')}.filter{it.startsWith(key.providerId+"=")}.distinct().take(5)
                if(sample.isNotEmpty())File(folder,"case-provider-"+key.providerId).writeText(sample.joinToString("\n"))
            }
        }
        System.getenv("ARIA_ART_SAMPLE")?.let{folder->
            val client=artworkHttpClient()
            val report=File("build/cover-report/http.tsv")
            report.parentFile.mkdirs()
            report.writeText("provider\tstatus\tmime\tbytes\tms\n")
            val probes=File(folder).listFiles().orEmpty().filter{it.name.startsWith("case-provider")||it.name=="case-extras"}
                .flatMap{it.readLines()}.distinct()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
                for(record in probes){
                    val source=record.substringBefore('=')
                    val url=record.substringAfter('=')
                    if(!url.startsWith("https://"))continue
                    val start=System.nanoTime()
                    try{
                        client.newCall(okhttp3.Request.Builder().url(url).build()).execute().use{response->
                            val mime=response.header("Content-Type").orEmpty().substringBefore(';')
                            var size=0
                            if(response.isSuccessful&&mime.startsWith("image/")){
                                val buffer=ByteArray(16384)
                                val input=response.body.byteStream()
                                while(size<5_000_000){
                                    val read=input.read(buffer)
                                    if(read<0)break
                                    size+=read
                                }
                            }
                            report.appendText(listOf(source,response.code,mime,size,(System.nanoTime()-start)/1000000).joinToString("\t")+"\n")
                        }
                    }catch(e:java.io.IOException){report.appendText(source+"\t"+e.javaClass.simpleName+"\t-\t0\t-1\n")}
                }
            }
        }
        val dir=File(System.getenv("ARIA_VERIFIED_SESSION_REPORT")?:"build/verified-session")
        check(dir.exists()||dir.mkdirs())
        File(dir,"verified-search-session.tsv").writeText(report.joinToString("\n")+"\n")
        assertEquals("All four known artist intents must appear exactly once",4,exactArtistCases)
        assertEquals("Both targeted official recording intents require actual confirmed results",2,exactTrackCases)
        assertTrue("Previously observed official OMG Apple Music edition must remain visible with evidence",officialVariant)
    }
}
