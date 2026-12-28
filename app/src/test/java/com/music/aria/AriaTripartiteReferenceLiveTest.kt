package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.catalog.provider.spotify.*
import com.music.aria.data.catalog.provider.youtubemusic.*
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Real native source metadata only. All three sources are independent;
 * public Spotify never requires SpotifyLibrary.Auth. */
class AriaTripartiteReferenceLiveTest {
    @Test fun publicMetadataThreeCatalogs()=runBlocking{
        assumeTrue(System.getenv("ARIA_TRIPARTITE_LIVE")=="1")
        val keys=mapOf(
            AriaReferenceCatalog.AMS to BuiltInProviderKeys.APPLE_MUSIC_WEB,
            AriaReferenceCatalog.SPOTIFY to BuiltInProviderKeys.SPOTIFY,
            AriaReferenceCatalog.YOUTUBE_MUSIC to BuiltInProviderKeys.YOUTUBE_MUSIC)
        val caps=setOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors=keys.values.map{ProviderDescriptor(it,caps,ProviderReadiness.READY)},
            choices=caps.associateWith{keys.values.mapIndexed{i,key->ProviderChoice(key,true,i)}}))
        val ams=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission=RateLimitedProviderTransport{gate})),gate)
        val yt=YouTubeMusicCatalogGateway(YouTubeMusicTransport(guardedTransport=RateLimitedProviderTransport{gate}),gate)
        val spAllowed={gate.open(ProviderCapability.CATALOG_SEARCH,BuiltInProviderKeys.SPOTIFY)!=null}
        val spotify=SpotifyCatalogSearchAdapter(Discovery(SpotifyAnonymousCatalogHttp({spAllowed()}),spAllowed)::load)
        val reader=CatalogSearchAdapterReader(gate,listOf(AppleMusicWebSearchAdapter(ams),YouTubeMusicSearchAdapter(yt),spotify))
        val proof=AriaDirectReferenceReader(gate,{gate},ams,yt)
        val columns=listOf("case","source","search_rows","native_candidates","artist_details","common_titles","album_details","complete_editions","album_credit","audio_rows","duration_rows","track_credit_rows","failure")
        val observations=mutableListOf(columns.joinToString("\t"))
        val pairs=mutableListOf("case\tams_spotify\tams_ytm\tspotify_ytm\tconfirmed_artists\tverified_editions\tverified_tracks")
        val rejections=mutableListOf<String>()
        val responded=mutableSetOf<AriaReferenceCatalog>()
        for((i,q) in listOf("NewJeans","ILLIT","Caligula's Horse","Ella Fitzgerald").withIndex()){
            val anchors=mutableListOf<AriaDirectReferenceReader.Anchor>()
            val rawCounts=mutableMapOf<AriaReferenceCatalog,Int>()
            val candidateCounts=mutableMapOf<AriaReferenceCatalog,Int>()
            val failures=mutableMapOf<AriaReferenceCatalog,String>()
            for((source,key) in keys){
                val result=withTimeoutOrNull(40_000L){
                    reader.read(key,CatalogSearchRequest(CatalogSearchKind.ARTIST,q,"br",1,20))
                }
                val page=(result as? ProviderCallResult.Success)?.value?.takeUnless{it.partial}
                if(page!=null)responded+=source
                else failures[source]=((result as? ProviderCallResult.Failed)?.cause as? Failure)?.problem?.name.orEmpty().ifBlank{"UNAVAILABLE"}
                val rows=page?.items.orEmpty()
                rawCounts[source]=page?.items?.size?:-1
                val candidates=rows.filter{ariaSearchFold(it.title)==ariaSearchFold(q)}.take(3)
                candidateCounts[source]=candidates.size
                for(row in candidates){
                    proof.artist(AriaDirectReferenceReader.Seed(source,row.identity.nativeId,row.title))?.let{anchors+=it}
                }
            }
            // Choose titles observed in >=2 independent artist discographies.
            // This only selects probes; title equality itself never validates.
            val shared=anchors.flatMap{a->a.refs.map{directReferenceEditionTitle(it.title) to a.seed.catalog}}
                .groupBy({it.first},{it.second}).filter{(title,sources)->title.isNotBlank()&&sources.distinct().size>=2}
                .entries.sortedByDescending{it.value.distinct().size}.take(10).map{it.key}.toSet()
            val evidence=mutableListOf<DirectReferenceArtist>()
            for(source in keys.keys){
                var reads=0;var complete=0;var credits=0;var audio=0;var durations=0;var trackCredit=0
                val reasons=sortedMapOf<String,Int>()
                val selected=anchors.filter{it.seed.catalog==source}
                for(anchor in selected){
                    val editions=mutableListOf<DirectReferenceEdition>()
                    for(ref in anchor.refs.filter{directReferenceEditionTitle(it.title) in shared}.take(8)){
                        val read=proof.edition(anchor,ref)
                        read.reasons.forEach{reasons[it]=(reasons[it]?:0)+1}
                        read.failure?.let{reasons[it.name.lowercase()]=(reasons[it.name.lowercase()]?:0)+1}
                        read.edition?.let{e->
                            reads++;if(e.completeOfficialAudio)complete++
                            trackCredit+=e.tracks.count{anchor.seed.nativeId in it.artistNativeIds}
                            editions+=e
                        }
                        if(read.exactCredit)credits++
                        audio+=read.explicitAudioRows;durations+=read.durationRows
                    }
                    if(anchor.current())evidence+=DirectReferenceArtist(source,anchor.seed.nativeId,anchor.title,editions)
                }
                observations+=listOf(i+1,source.name,rawCounts[source]?:-1,candidateCounts[source]?:0,selected.size,shared.size,
                    reads,complete,credits,audio,durations,trackCredit,failures[source].orEmpty().ifBlank{"none"}).joinToString("\t")
                rejections+="case=${i+1} source=${source.name} "+reasons.entries.joinToString(","){(k,v)->"$k=$v"}
            }
            val matches=matchDirectReferenceArtists(evidence)
            fun pair(a:AriaReferenceCatalog,b:AriaReferenceCatalog)=matches.count{setOf(it.left.catalog,it.right.catalog)==setOf(a,b)}
            val graph=buildVerifiedReferenceGraph(matches)
            pairs+=listOf(i+1,pair(AriaReferenceCatalog.AMS,AriaReferenceCatalog.SPOTIFY),pair(AriaReferenceCatalog.AMS,AriaReferenceCatalog.YOUTUBE_MUSIC),
                pair(AriaReferenceCatalog.SPOTIFY,AriaReferenceCatalog.YOUTUBE_MUSIC),
                graph.groups.count{it.type==AriaSearchType.ARTIST},graph.groups.count{it.type==AriaSearchType.ALBUM},
                graph.groups.count{it.type==AriaSearchType.TRACK}).joinToString("\t")
        }
        val dir=File(System.getenv("ARIA_TRIPARTITE_REPORT")?:"build/tripartite-reference")
        check(dir.exists()||dir.mkdirs())
        File(dir,"source-observation.tsv").writeText(observations.joinToString("\n")+"\n")
        File(dir,"pair-confirmation.tsv").writeText(pairs.joinToString("\n")+"\n")
        File(dir,"integrity-rejections.txt").writeText(rejections.joinToString("\n")+"\n")
        assertEquals("All three real public catalog sources must respond for an actual tripartite observation",keys.keys,responded)
    }
}
