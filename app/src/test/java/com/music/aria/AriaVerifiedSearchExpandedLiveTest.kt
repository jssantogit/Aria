package com.music.aria

import com.music.aria.data.providers.*
import com.music.aria.ui.*
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Independent broader corpus; actual production Android search session.
 * No synthetic expected results, no media requests. */
class AriaVerifiedSearchExpandedLiveTest{
    private data class Case(val query:String,val artist:String?,val targetTrack:String?=null)
    @Test fun representativeCatalogQueries()=runBlocking{
        assumeTrue(System.getenv("ARIA_VERIFIED_EXPANDED_LIVE")=="1")
        val providers=listOf(BuiltInProviderKeys.APPLE_MUSIC_WEB,BuiltInProviderKeys.SPOTIFY,BuiltInProviderKeys.YOUTUBE_MUSIC)
        val caps=setOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY,
            ProviderCapability.ARTIST_ARTWORK,ProviderCapability.RELEASE_ARTWORK)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors=providers.map{ProviderDescriptor(it,caps,ProviderReadiness.READY)},
            choices=caps.associateWith{providers.mapIndexed{i,k->ProviderChoice(k,true,i)}}))
        val session=AriaContributionUiSession(this,{gate})
        val cases=listOf(Case("TWICE","TWICE"),Case("Metallica","Metallica"),Case("Miles Davis","Miles Davis"),
            Case("Beyoncé","Beyoncé"),Case("Tim Maia","Tim Maia"),Case("The Beatles","The Beatles"),
            Case("ILLIT Magnetic","ILLIT","Magnetic"),Case("TWICE The Feels","TWICE","The Feels"),
            Case("Caligula's Horse Dream","Caligula's Horse","Dream"),Case("Ella Fitzgerald Summertime","Ella Fitzgerald","Summertime"),
            Case("Dream",null),Case("New Jeans",null))
        val report=mutableListOf("case\tsettled\tvisible\tartists\talbums\ttracks\tvalid_target\tartwork\tduplicate_identity\tlatency_ms\tgraph_artists\tgraph_tracks\tproof_target_tracks\tcandidate_target_tracks\tconfirmed_artist_labels\tvisible_artist_labels\tmatched_target_labels")
        var known=0;var targets=0;var unresolved=0;var invalid=0
        for((i,case) in cases.withIndex()){
            val started=System.currentTimeMillis()
            session.start(case.query,CatalogSearchKind.entries.toSet())
            val settled=withTimeoutOrNull(180_000L){session.search.first{it.query==case.query&&!it.loading}}!=null
            val rows=session.visibleVerifiedRows().take(20)
            val proofs=rows.mapNotNull{session.visibleProof(it)}
            val artistCount=rows.count{it.identity.kind==CatalogSearchKind.ARTIST}
            val trackCount=rows.count{it.identity.kind==CatalogSearchKind.TRACK}
            val target=when{
                case.targetTrack!=null->rows.count{it.identity.kind==CatalogSearchKind.TRACK&&
                    ariaSearchFold(it.subtitle.orEmpty())==ariaSearchFold(case.artist.orEmpty())&&
                    (ariaSearchFold(it.title)==ariaSearchFold(case.targetTrack)||ariaSearchFold(it.title).startsWith(ariaSearchFold(case.targetTrack)+" "))}
                case.artist!=null->rows.count{it.identity.kind==CatalogSearchKind.ARTIST&&ariaSearchFold(it.title)==ariaSearchFold(case.artist)}
                else->0
            }
            if(case.targetTrack!=null&&target>0)targets++
            if(case.artist!=null&&case.targetTrack==null&&target==1)known++
            if(!settled)unresolved++
            val duplicate=proofs.size-proofs.map{it.identity}.distinct().size
            if(proofs.size!=rows.size||duplicate!=0||proofs.any{ariaCatalogConfidence(it.identity,it.claims)==AriaCatalogConfidence.UNVERIFIED})invalid++
            val diag=session.proofDiagnostics()
            report+=listOf(i+1,settled,rows.size,artistCount,rows.count{it.identity.kind==CatalogSearchKind.ALBUM},trackCount,target,
                rows.count{!it.artworkUrl.isNullOrBlank()},duplicate,System.currentTimeMillis()-started,diag.graphArtists,diag.graphTracks,
                diag.graphTargetTracks,diag.candidateTargetTracks,
                session.diagnosticArtistLabels().joinToString(" | "){it.replace(Regex("[\\t\\r\\n]")," ")},
                rows.filter{it.identity.kind==CatalogSearchKind.ARTIST}.joinToString(" | "){it.title.replace(Regex("[\\t\\r\\n]")," ")},
                rows.filter{r->case.targetTrack!=null&&r.identity.kind==CatalogSearchKind.TRACK&&
                    ariaSearchFold(r.subtitle.orEmpty())==ariaSearchFold(case.artist.orEmpty())&&ariaSearchFold(r.title).startsWith(ariaSearchFold(case.targetTrack))}
                    .joinToString(" | "){it.title.replace(Regex("[\\t\\r\\n]")," ")}).joinToString("\t")
        }
        session.clear()
        val dir=File(System.getenv("ARIA_VERIFIED_EXPANDED_REPORT")?:"build/verified-expanded")
        check(dir.exists()||dir.mkdirs())
        File(dir,"expanded.tsv").writeText(report.joinToString("\n")+"\n")
        assertEquals("No unverified or duplicate identity",0,invalid)
        assertEquals("All queries settle within the bounded time",0,unresolved)
        assertEquals("Six exact popular artist identities",6,known)
        assertEquals("Four exact official compound track intents",4,targets)
    }
}
