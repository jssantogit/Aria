package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Diagnostic metadata only: explain why exact artist and target recording
 * candidates fail, rather than adjusting admission without evidence. */
class AriaReferenceDiscographyGapLiveTest{
    @Test fun observeActualGapContexts()=runBlocking{
        assumeTrue(System.getenv("ARIA_REFERENCE_GAP_LIVE")=="1")
        val keys=mapOf(AriaReferenceCatalog.AMS to BuiltInProviderKeys.APPLE_MUSIC_WEB,
            AriaReferenceCatalog.SPOTIFY to BuiltInProviderKeys.SPOTIFY,
            AriaReferenceCatalog.YOUTUBE_MUSIC to BuiltInProviderKeys.YOUTUBE_MUSIC)
        val caps=setOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors=keys.values.map{ProviderDescriptor(it,caps,ProviderReadiness.READY)},
            choices=caps.associateWith{keys.values.mapIndexed{i,k->ProviderChoice(k,true,i)}}))
        val native=AriaCatalogContributionReader({gate},nativeCatalogContributionAdapters(gate))
        val direct=AriaDirectReferenceReader(gate,{gate})
        val cases=listOf("Metallica" to null,"The Beatles" to null,"TWICE" to "The Feels",
            "Caligula's Horse" to "Dream","Ella Fitzgerald" to "Summertime")
        val lines=mutableListOf<String>();var responded=0
        fun safe(s:String)=s.replace(Regex("[\\t\\r\\n]")," ")
        for((i,pair) in cases.withIndex()){
            val (name,work)=pair;val anchors=mutableListOf<AriaDirectReferenceReader.Anchor>()
            val candidateRows=mutableListOf<CatalogSearchItem>()
            for((catalog,key) in keys){
                suspend fun search(kind:CatalogSearchKind,q:String):List<CatalogSearchItem>{
                    val result=withTimeoutOrNull(30_000L){native.read(key,CatalogSearchRequest(kind,q,"br",1,20))}
                    return (result as? ProviderCallResult.Success)?.value?.takeUnless{it.partial}?.items.orEmpty()
                }
                val found=search(CatalogSearchKind.ARTIST,name)
                if(found.isNotEmpty())responded++
                val exact=found.filter{directReferenceArtistTitle(it.title)==directReferenceArtistTitle(name)}.take(3)
                lines+="case=${i+1} source=$catalog artist_hits=${found.size} exact=${exact.size}"
                for(r in exact){
                    val a=direct.artist(AriaDirectReferenceReader.Seed(catalog,r.identity.nativeId,r.title))?:continue
                    anchors+=a
                    lines+="anchor $catalog ${safe(a.title)} refs=${a.refs.size} top=${a.topSongs.size} target_top=${a.topSongs.count{ariaSearchFold(it.title)==ariaSearchFold(work.orEmpty())}}"
                    lines+="refs $catalog "+a.refs.take(16).joinToString(" | "){safe(it.title)+" ("+it.year+")"}
                }
                candidateRows+=exact
                if(work!=null){
                    val results=(search(CatalogSearchKind.TRACK,"$name $work")+search(CatalogSearchKind.TRACK,"$work $name")).distinctBy{it.identity}
                    val matching=results.filter{ariaSearchFold(it.title)==ariaSearchFold(work)&&directReferenceArtistTitle(it.subtitle.orEmpty())==directReferenceArtistTitle(name)}
                    lines+="target $catalog exact_rows=${matching.size} album_ids=${matching.count{it.albumNativeId!=null}} artist_ids=${matching.count{it.artistNativeId!=null}} isrc=${matching.count{it.recordingIsrc!=null}}"
                    candidateRows+=matching
                }
            }
            val shared=anchors.flatMap{a->a.refs.map{directReferenceEditionTitle(it.title) to a.seed.catalog}}
                .groupBy({it.first},{it.second}).filterValues{it.distinct().size>=2}.keys.take(8).toSet()
            val evidence=mutableListOf<DirectReferenceArtist>()
            for(a in anchors){
                val refs=(a.refs.filter{directReferenceEditionTitle(it.title) in shared}.take(8)+a.refs.take(3)).distinctBy{it.id}
                val editions=refs.mapNotNull{ref->
                    val r=direct.edition(a,ref);val e=r.edition
                    lines+="edition ${a.seed.catalog} ${safe(ref.title)} year=${e?.year} tracks=${e?.tracks?.size?:0} complete=${e?.completeOfficialAudio} context=${e?.officialArtistAlbumContext} code=${e?.tracks?.count{it.recordingIsrc!=null}?:0} reason=${r.reasons.joinToString(",")}"
                    if(work!=null&&e!=null){
                        val prefix=ariaSearchFold(work)
                        e.tracks.filter{ariaSearchFold(it.title)==prefix||ariaSearchFold(it.title).startsWith("$prefix ")}.forEach{t->
                            lines+="observed_target ${a.seed.catalog} ${safe(e.title)} song=${safe(t.title)} pos=${t.position} dur=${t.durationMs} credited=${a.seed.nativeId in t.artistNativeIds}"
                        }
                    }
                    e
                }
                if(work!=null){
                    val prefix=ariaSearchFold(work)
                    val targets=(candidateRows+a.topSongs).filter{r->
                        referenceSearchKey(r)?.catalog==a.seed.catalog&&r.identity.kind==CatalogSearchKind.TRACK&&
                            (ariaSearchFold(r.title)==prefix||ariaSearchFold(r.title).startsWith("$prefix "))&&
                            (r.artistNativeId?.let{it==a.seed.nativeId}?: (directReferenceArtistTitle(r.subtitle.orEmpty())==directReferenceArtistTitle(a.title)))
                    }.distinctBy{it.identity}.take(2)
                    for(row in targets){
                        val owns=direct.targetedSongEditions(a,row)
                        lines+="owning_target ${a.seed.catalog} song=${safe(row.title)} reads=${owns.size}"
                        for(read in owns){
                            val ed=read.edition?:continue
                            val track=ed.tracks.firstOrNull{it.nativeId==row.identity.nativeId}
                            lines+="owning_album ${a.seed.catalog} ${safe(ed.title)} year=${ed.year} tracks=${ed.tracks.size} complete=${ed.completeOfficialAudio} context=${ed.officialArtistAlbumContext} pos=${track?.position} dur=${track?.durationMs} isrc=${track?.recordingIsrc!=null}"
                        }
                    }
                }
                evidence+=DirectReferenceArtist(a.seed.catalog,a.seed.nativeId,a.title,editions)
            }
            val pairs=matchDirectReferenceArtists(evidence)
            lines+="case=${i+1} pairs="+pairs.joinToString(" | "){p->"${p.left.catalog}+${p.right.catalog} editions=${p.editions.size} partial=${p.partialAnchors.size} codes=${p.codeRecordings.size}"}
            for(a in evidence)for(b in evidence.filter{it.catalog.ordinal>a.catalog.ordinal}){
                val same=a.editions.flatMap{x->b.editions.filter{directReferenceEditionTitle(it.title)==directReferenceEditionTitle(x.title)}.map{x to it}}
                for((x,y) in same){
                    val tracks=x.tracks.zip(y.tracks).count{(l,r)->ariaSearchFold(l.title)==ariaSearchFold(r.title)&&kotlin.math.abs(l.durationMs-r.durationMs)<=2_000}
                    lines+="pair ${a.catalog}+${b.catalog} ${safe(x.title)} year_equal=${x.year==y.year} count=${x.tracks.size}/${y.tracks.size} matched_slots=$tracks"
                }
            }
        }
        val dir=File(System.getenv("ARIA_REFERENCE_GAP_REPORT")?:"build/reference-gap")
        check(dir.exists()||dir.mkdirs())
        File(dir,"gap.txt").writeText(lines.joinToString("\n")+"\n")
        assertTrue("No real source responses",responded>0)
    }
}
