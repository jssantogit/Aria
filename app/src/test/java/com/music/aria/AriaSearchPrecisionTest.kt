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

class AriaSearchPrecisionTest {
    @Test fun consensusAndAmbiguity(){
        val verified=listOf(listOf("Metallica","Metallica"))
        assertEquals("Metallica",verifiedArtistSpelling("metalica",verified))
        assertNull(verifiedArtistSpelling("metalica",verified+verified))
        assertNull(verifiedArtistSpelling("metalica",verified+listOf(listOf("Metalica"))))
        assertNull(verifiedArtistSpelling("metalica",verified+listOf(listOf("Metalico"))))
        val votes=listOf(listOf("NewJeans","NewJean"),listOf("NewJeans"),listOf("NewJean"))
        for(q in listOf("newjeanz","newjean","newjeanss","newjaens"))
            assertEquals("NewJeans",dominantArtistSpelling(q,votes))
        for(q in listOf("newjeans","newjeans ditto","newjxxns","jean"))
            assertNull(dominantArtistSpelling(q,votes))
        assertNull(dominantArtistSpelling("newjean",votes.takeLast(2)))
        assertNull(dominantArtistSpelling("newjean",votes+listOf(listOf("NewJeans","NewJeans"))))
        assertEquals("Metallica",dominantArtistSpelling("metalica",List(2){listOf("Metallica")}))
    }

    @Test fun precision()=runBlocking{
        assumeTrue(System.getenv("ARIA_VERIFIED_SESSION_LIVE")=="1")
        val keys=listOf(BuiltInProviderKeys.APPLE_MUSIC_WEB,BuiltInProviderKeys.SPOTIFY,BuiltInProviderKeys.YOUTUBE_MUSIC)
        val caps=setOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.ARTIST_ARTWORK,ProviderCapability.RELEASE_ARTWORK)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors=keys.map{ProviderDescriptor(it,caps,ProviderReadiness.READY)},
            choices=caps.associateWith{keys.mapIndexed{i,k->ProviderChoice(k,true,i)}}))
        val dir=File("build/search-precision").apply{mkdirs()}
        val rows=File(dir,"rows.tsv")
        val totals=File(dir,"summary.tsv")
        fun File.line(vararg fields:Any?){
            appendText(fields.joinToString("\t"){it.toString().replace('\t',' ').replace('\n',' ').replace('\r',' ')}+"\n")
        }
        rows.writeText("query\ttab\trank\ttype\ttitle\tcredit\tprovider\tnative_id\tproof\tartist_links\tlinked_to_target\n")
        totals.writeText("query\ttab\texpected\thint\tsettled\tfirst_ms\ttotal_ms\ttop_artist\tsame_artist\tartists\ttracks\talbums\tlinked_tracks\tlinked_albums\tduplicates\tcorrection_retry\n")
        val failures=mutableListOf<String>()
        val cases=linkedMapOf("NewJeans" to listOf("newjeans","newjeanz","newjean","newjaens","newjeanss"),
            "Metallica" to listOf("metallica","metalica"),"The Beatles" to listOf("the beatles","the beatlez"),
            "Ella Fitzgerald" to listOf("ella fitzgerald","ella fitzgerlad"))
        for((target,queries) in cases){
            var baseline=emptySet<String>()
            var exactWorks=0
            for(q in queries){
                val session=AriaContributionUiSession(this,{gate})
                try{
                    for(tab in listOf("ALL","ALBUM","TRACK","ARTIST")){
                        val start=System.nanoTime()
                        fun elapsed()=(System.nanoTime()-start)/1_000_000L
                        session.start(q,if(tab=="ALL")CatalogSearchKind.entries.toSet() else setOf(CatalogSearchKind.valueOf(tab)))
                        val first=withTimeoutOrNull(90000L){session.search.first{it.query==q&&(it.rows.isNotEmpty()||!it.loading)}}
                        val firstMs=if(first?.rows?.isNotEmpty()==true)elapsed() else -1L
                        val settled=first!=null && withTimeoutOrNull(90000L){session.search.first{it.query==q&&!it.loading}}!=null
                        val ms=elapsed()
                        val result=session.search.value.rows.take(20)
                        val artist=session.exactVerifiedArtist(target)
                        val ids=artist?.keys?.map{"${it.catalog}:${it.id}"}?.toSet().orEmpty()
                        if(q==queries.first()&&tab=="ALL")baseline=ids
                        val same=ids.intersect(baseline).isNotEmpty()
                        val proofs=result.map{session.visibleProof(it)}
                        val dup=proofs.filterNotNull().let{list->list.size-list.distinctBy{it.identity}.size}
                        val top=result.firstOrNull()?.takeIf{it.identity.kind==CatalogSearchKind.ARTIST}
                        var tracks=0;var albums=0
                        result.forEachIndexed{i,row->
                            val proof=proofs[i]
                            val linked=artist!=null && proof!=null && artist.identity in proof.artists
                            if(linked && row.identity.kind==CatalogSearchKind.TRACK)tracks++
                            if(linked && row.identity.kind==CatalogSearchKind.ALBUM)albums++
                            rows.line(q,tab,i+1,row.identity.kind,row.title,row.subtitle.orEmpty(),row.identity.provider.providerId,
                                row.identity.nativeId,proof?.identity,proof?.artists?.joinToString("|"),linked)
                        }
                        fun count(kind:CatalogSearchKind)=result.count{it.identity.kind==kind}
                        totals.line(q,tab,target,session.artistSpelling.orEmpty(),settled,firstMs,ms,top?.title.orEmpty(),same,
                            count(CatalogSearchKind.ARTIST),count(CatalogSearchKind.TRACK),count(CatalogSearchKind.ALBUM),tracks,albums,dup,session.correctionRetried)
                        if(tab=="ALL" && q==queries.first())exactWorks=tracks+albums
                        if(!settled||dup>0||proofs.any{it==null}|| (tab=="ALL" && (!same||top==null||tracks==0||
                            (tracks+albums)*2<exactWorks||
                            tracks!=count(CatalogSearchKind.TRACK)||albums!=count(CatalogSearchKind.ALBUM)||
                            proofs.firstOrNull()?.identity!=artist?.identity||count(CatalogSearchKind.ARTIST)!=1)))failures+="$q/$tab"
                        if(!settled)break
                    }
                }finally{session.clear()}
            }
        }
        assertTrue("Search precision misses $failures",failures.isEmpty())
    }
}
