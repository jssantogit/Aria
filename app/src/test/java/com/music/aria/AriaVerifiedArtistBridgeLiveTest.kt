package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Actual current native artist proof plus exact MusicBrainz links. This
 * observes candidate bridge effectiveness, NOT signed index activation. */
class AriaVerifiedArtistBridgeLiveTest{
    @Test fun observeExactArtistLookupBridge()=runBlocking{
        assumeTrue(System.getenv("ARIA_ARTIST_BRIDGE_LIVE")=="1")
        val providers=listOf(BuiltInProviderKeys.APPLE_MUSIC_WEB,BuiltInProviderKeys.SPOTIFY,
            BuiltInProviderKeys.YOUTUBE_MUSIC,BuiltInProviderKeys.MUSICBRAINZ)
        val caps=setOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.IDENTITY)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors=providers.map{ProviderDescriptor(it,caps,ProviderReadiness.READY)},
            choices=caps.associateWith{providers.mapIndexed{i,k->ProviderChoice(k,true,i)}}))
        val mb=MusicBrainzClient(admission={gate});val search=MusicBrainzCatalogSearch(mb)
        val session=AriaContributionUiSession(this,{gate})
        val cases=listOf("NewJeans","ILLIT","Caligula's Horse","Ella Fitzgerald","TWICE","Miles Davis","Beyoncé","Tim Maia")
        val lines=mutableListOf("case\tsettled\tnative_confirmed\tmb_candidates\tmb_checked\tmatching_reference_links\tbounded_candidate_match\tcomplete_search_bridge")
        var reads=0
        for((i,q) in cases.withIndex()){
            session.start(q,setOf(CatalogSearchKind.ARTIST))
            val settled=withTimeoutOrNull(120_000L){session.search.first{it.query==q&&!it.loading}}!=null
            val proof=session.exactVerifiedArtist(q)
            val p=(withTimeoutOrNull(30_000L){search.searchArtists(q,20)} as? MusicBrainzCatalogSearchResult.Success)?.page
            val rows=p?.items.orEmpty().filter{directReferenceArtistTitle(it.name)==directReferenceArtistTitle(q)}
            if(p!=null)reads++
            val candidates=rows.associate{it.musicBrainzId to it.name}
            val links=linkedMapOf<String,List<ReferenceArtistLink>>()
            if(p!=null&&candidates.size in 1..8){
                for(id in candidates.keys){
                    val raw=try{withTimeoutOrNull(20_000L){mb.get("artist/$id",mapOf("fmt" to "json","inc" to "url-rels"),
                        ProviderCapability.IDENTITY)}}catch(c:CancellationException){throw c}catch(_:Exception){null}
                    if(raw!=null)links[id]=referenceArtistLinks(id,raw)
                }
            }
            val matched=if(proof==null)0 else links.values.flatten().count{link->proof.keys.any{it.catalog==link.catalog&&it.id==link.nativeId}}
            val bridge=proof?.let{verifiedReferenceArtistMbid(it,q,candidates,links)}
            val completeBridge=bridge!=null&&p?.nextOffset==null
            if(bridge!=null){
                assertTrue(bridge in candidates)
                assertTrue(links[bridge].orEmpty().count{link->proof.keys.any{it.catalog==link.catalog&&it.id==link.nativeId}}>=2)
            }
            lines+=listOf(i+1,settled,proof!=null,candidates.size,links.size,matched,bridge!=null,completeBridge).joinToString("\t")
        }
        session.clear()
        val dir=File(System.getenv("ARIA_ARTIST_BRIDGE_REPORT")?:"build/artist-bridge")
        check(dir.exists()||dir.mkdirs())
        File(dir,"artist-bridge.tsv").writeText(lines.joinToString("\n")+"\n")
        assertTrue("No real MusicBrainz response",reads>0)
    }
}
