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

/** Actual typed public filters and one deliberate page advance. */
class AriaVerifiedTypedSearchLiveTest{
    private data class Case(val query:String,val kind:CatalogSearchKind,val work:String,val artist:String,val required:Boolean)
    @Test fun typedAlbumArtistTrackAndPagination()=runBlocking{
        assumeTrue(System.getenv("ARIA_TYPED_SEARCH_LIVE")=="1")
        val providers=listOf(BuiltInProviderKeys.APPLE_MUSIC_WEB,BuiltInProviderKeys.SPOTIFY,BuiltInProviderKeys.YOUTUBE_MUSIC)
        val caps=setOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.ARTIST_ARTWORK,ProviderCapability.RELEASE_ARTWORK)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors=providers.map{ProviderDescriptor(it,caps,ProviderReadiness.READY)},
            choices=caps.associateWith{providers.mapIndexed{i,k->ProviderChoice(k,true,i)}}))
        val session=AriaContributionUiSession(this,{gate})
        val cases=listOf(
            Case("NewJeans Get Up",CatalogSearchKind.ALBUM,"Get Up","NewJeans",true),
            Case("Metallica Hardwired To Self Destruct",CatalogSearchKind.ALBUM,"Hardwired To Self Destruct","Metallica",true),
            Case("Caligula's Horse In Contact",CatalogSearchKind.ALBUM,"In Contact","Caligula's Horse",true),
            Case("ILLIT SUPER REAL ME",CatalogSearchKind.ALBUM,"SUPER REAL ME","ILLIT",true),
            Case("Ella Fitzgerald Ella à Nice",CatalogSearchKind.ALBUM,"Ella à Nice","Ella Fitzgerald",false),
            Case("The Beatles Abbey Road",CatalogSearchKind.ALBUM,"Abbey Road","The Beatles",false),
            Case("TWICE The Feels",CatalogSearchKind.ALBUM,"The Feels","TWICE",false),
            Case("NewJeans Ditto",CatalogSearchKind.TRACK,"Ditto","NewJeans",true),
            Case("Metallica",CatalogSearchKind.ARTIST,"Metallica","Metallica",true)
        )
        val lines=mutableListOf("case\tkind\tsettled\tvisible\ttarget\tartwork\tduplicate\tms\tmatched_labels\tproof_types\tconfirmed_album_labels")
        var errors=0;var missed=0
        for((i,c) in cases.withIndex()){
            val start=System.currentTimeMillis()
            session.start(c.query,setOf(c.kind))
            val settled=withTimeoutOrNull(180_000L){session.search.first{it.query==c.query&&!it.loading}}!=null
            val rows=session.visibleVerifiedRows().take(20)
            val claims=rows.mapNotNull{session.visibleProof(it)}
            val target=rows.filter{r->
                (ariaSearchFold(r.title)==ariaSearchFold(c.work)||ariaSearchFold(r.title).contains(ariaSearchFold(c.work)))&&
                    (c.kind==CatalogSearchKind.ARTIST||directReferenceArtistTitle(r.subtitle.orEmpty())==directReferenceArtistTitle(c.artist))
            }
            val duplicate=claims.size-claims.map{it.identity}.distinct().size
            if(!settled||rows.any{it.identity.kind!=c.kind}||claims.size!=rows.size||duplicate!=0||
                claims.any{ariaCatalogConfidence(it.identity,it.claims)==AriaCatalogConfidence.UNVERIFIED})errors++
            if(c.required&&target.isEmpty())missed++
            fun safe(s:String)=s.replace(Regex("[\\t\\r\\n]")," ")
            lines+=listOf(i+1,c.kind,settled,rows.size,target.size,rows.count{!it.artworkUrl.isNullOrBlank()},duplicate,
                System.currentTimeMillis()-start,target.joinToString(" | "){safe(it.title)},
                target.flatMap{r->session.visibleProof(r)?.claims.orEmpty().map{it.proof.name}}.distinct().joinToString(","),
                session.diagnosticAlbumLabels().joinToString(" | "){safe(it)}).joinToString("\t")
        }
        // Typed artist queries are actual discography views: exact current
        // artist group, no same-name credit noise, AMS when proof has it.
        for((artist,kind) in listOf("NewJeans" to CatalogSearchKind.ALBUM,
                "ILLIT" to CatalogSearchKind.TRACK,"Metallica" to CatalogSearchKind.ALBUM)){
            val start=System.currentTimeMillis()
            session.start(artist,setOf(kind))
            val settled=withTimeoutOrNull(180_000L){session.search.first{it.query==artist&&!it.loading}}!=null
            val group=session.exactVerifiedArtist(artist)
            val rows=session.visibleVerifiedRows().take(20)
            val claims=rows.mapNotNull{session.visibleProof(it)}
            val duplicate=claims.size-claims.map{it.identity}.distinct().size
            val owned=claims.count{group?.identity in it.artists}
            val ams=rows.count{it.identity.provider==BuiltInProviderKeys.APPLE_MUSIC_WEB}
            if(!settled||group==null||rows.isEmpty()||claims.size!=rows.size||owned!=rows.size||
                duplicate!=0||rows.any{it.identity.kind!=kind})errors++
            lines+="discography:$artist\t$kind\t$settled\t${rows.size}\t$owned\t${rows.count{!it.artworkUrl.isNullOrBlank()}}\t$duplicate\t${System.currentTimeMillis()-start}\tams=$ams\t\t"
        }
        session.start("NewJeans",CatalogSearchKind.entries.toSet())
        val initial=withTimeoutOrNull(180_000L){session.search.first{it.query=="NewJeans"&&!it.loading}}!=null
        val before=session.visibleVerifiedRows().take(20).map{it.identity.kind to ariaSearchFold(it.title)}
        session.more()
        val paged=withTimeoutOrNull(180_000L){session.search.first{it.query=="NewJeans"&&!it.loading}}!=null
        val after=session.visibleVerifiedRows().take(session.search.value.visibleLimit)
        val samePrefix=after.take(before.size).map{it.identity.kind to ariaSearchFold(it.title)}==before
        if(!initial||!paged||before.isEmpty()||!samePrefix||after.any{session.visibleProof(it)==null})errors++
        lines+="page\tALL\t$paged\t${after.size}\t${before.size}\t${after.count{!it.artworkUrl.isNullOrBlank()}}\t0\t0\tprefix_stable=$samePrefix\t"
        session.clear()
        val dir=File(System.getenv("ARIA_TYPED_SEARCH_REPORT")?:"build/typed-search")
        check(dir.exists()||dir.mkdirs());File(dir,"typed.tsv").writeText(lines.joinToString("\n")+"\n")
        assertEquals("All typed rows and user pagination preserve exact proof",0,errors)
        assertEquals("Known official album/track/artist intents remain available",0,missed)
    }
}
