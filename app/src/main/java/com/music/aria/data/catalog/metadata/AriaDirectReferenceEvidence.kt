package com.music.aria.data.catalog.metadata

import com.music.aria.ui.*
import kotlin.math.abs

/** Current provider-owned metadata, not an inferred MusicBrainz title match.
 * An edition is eligible only after exact native artist membership and a
 * complete official audio-only tracklist have been verified by its adapter. */
internal data class DirectReferenceTrack(
    val nativeId:String,val title:String,val durationMs:Long,val position:Int,
    val artistNativeIds:Set<String>,val contextualCredit:Boolean=false,val explicitAudio:Boolean=true,
)
internal data class DirectReferenceEdition(
    val catalog:AriaReferenceCatalog,val nativeId:String,val artistNativeId:String,
    val title:String,val year:Int?,val completeOfficialAudio:Boolean,
    val creditedArtistIds:Set<String>,val tracks:List<DirectReferenceTrack>,
    val officialArtistAlbumContext:Boolean=completeOfficialAudio,
)
internal data class DirectReferenceArtist(
    val catalog:AriaReferenceCatalog,val nativeId:String,val title:String,
    val editions:List<DirectReferenceEdition>,
)
internal data class DirectReferenceEditionPair(
    val left:DirectReferenceEdition,val right:DirectReferenceEdition,
)
internal data class DirectReferenceTrackPair(val left:DirectReferenceTrack,val right:DirectReferenceTrack)
internal data class DirectReferencePartialEditionPair(
    val left:DirectReferenceEdition,val right:DirectReferenceEdition,val tracks:List<DirectReferenceTrackPair>,
)
internal data class DirectReferenceArtistPair(
    val left:DirectReferenceArtist,val right:DirectReferenceArtist,
    val editions:List<DirectReferenceEditionPair>,val partialAnchors:List<DirectReferencePartialEditionPair> = emptyList(),
){
    val identity:String get()="direct-artist:${left.catalog.name}:${left.nativeId}|${right.catalog.name}:${right.nativeId}"
    val claims:List<AriaReferenceClaim> get()=listOf(left,right).map{
        AriaReferenceClaim(it.catalog,it.nativeId,identity,AriaIdentityProof.CONCORDANT_OFFICIAL_DISCOGRAPHY)
    }
}
/** Format-only suffixes are not version names. Never remove live, remix,
 * remaster, acoustic or exclusive edition qualifiers. */
internal fun directReferenceEditionTitle(s:String)=ariaSearchFold(s.replace(
    Regex("""(?i)\s+-\s+(single|ep)$"""),""))
private fun acceptedEdition(e:DirectReferenceEdition,a:DirectReferenceArtist):Boolean{
    if(e.catalog!=a.catalog||e.artistNativeId!=a.nativeId||e.nativeId.isBlank()||
        !e.completeOfficialAudio||e.year==null||e.year !in 1900..2100||directReferenceEditionTitle(e.title).isBlank()||
        a.nativeId !in e.creditedArtistIds||e.tracks.isEmpty()||e.tracks.size>60)return false
    return e.tracks.map{it.position}==(1..e.tracks.size).toList()&&
        e.tracks.map{it.nativeId}.distinct().size==e.tracks.size&&
        e.tracks.all{it.nativeId.isNotBlank()&&ariaSearchFold(it.title).isNotBlank()&&
            it.durationMs in 15_000L..7_200_000L&&a.nativeId in it.artistNativeIds&&it.explicitAudio}
}
private fun editionMatches(a:DirectReferenceEdition,b:DirectReferenceEdition):Boolean=
    a.catalog!=b.catalog&&a.year==b.year&&directReferenceEditionTitle(a.title)==directReferenceEditionTitle(b.title)&&
        a.tracks.size==b.tracks.size&&a.tracks.zip(b.tracks).all{(x,y)->
            x.position==y.position&&ariaSearchFold(x.title)==ariaSearchFold(y.title)&&abs(x.durationMs-y.durationMs)<=2_000L&&(!x.contextualCredit||!y.contextualCredit)
        }
/** A source may omit videos from a catalog page. Such a page is not a
 * complete edition, but its explicitly audio-only occurrences can be
 * affirmative artist evidence. The other catalog must substantiate the
 * recording at the same edition position, with an explicit artist credit
 * on at least one side. Missing slots are never synthesized. */
private fun partialContext(e:DirectReferenceEdition,a:DirectReferenceArtist):Boolean=
    e.catalog==a.catalog&&e.artistNativeId==a.nativeId&&e.nativeId.isNotBlank()&&
        e.officialArtistAlbumContext&&e.year!=null&&e.year in 1900..2100&&
        directReferenceEditionTitle(e.title).isNotBlank()&&a.nativeId in e.creditedArtistIds&&
        e.tracks.isNotEmpty()&&e.tracks.size<=60&&e.tracks.map{it.position}.distinct().size==e.tracks.size

private fun matchPositiveAudio(a:DirectReferenceEdition,b:DirectReferenceEdition):List<DirectReferenceTrackPair>{
    if(a.catalog==b.catalog||a.year!=b.year||directReferenceEditionTitle(a.title)!=directReferenceEditionTitle(b.title))return emptyList()
    if(a.completeOfficialAudio&&b.completeOfficialAudio)return emptyList() // no repair of conflicting complete editions
    fun valid(t:DirectReferenceTrack,id:String)=t.explicitAudio&&t.nativeId.isNotBlank()&&t.position in 1..100&&
        t.durationMs in 15_000L..7_200_000L&&ariaSearchFold(t.title).isNotBlank()&&id in t.artistNativeIds
    val left=a.tracks.filter{valid(it,a.artistNativeId)}
    val right=b.tracks.filter{valid(it,b.artistNativeId)}
    val byPosition=right.associateBy{it.position}
    val matches=mutableListOf<DirectReferenceTrackPair>()
    for(x in left){
        val y=byPosition[x.position]?:continue
        // Overlapping affirmative slots must agree; never use only the
        // convenient matching subset of a contradictory edition.
        if(ariaSearchFold(x.title)!=ariaSearchFold(y.title)||abs(x.durationMs-y.durationMs)>2_000L)return emptyList()
        if(x.contextualCredit&&y.contextualCredit)continue
        if(left.count{it.nativeId==x.nativeId}!=1||right.count{it.nativeId==y.nativeId}!=1)continue
        matches+=DirectReferenceTrackPair(x,y)
    }
    return matches
}

internal fun matchDirectReferenceArtists(artists:List<DirectReferenceArtist>):List<DirectReferenceArtistPair>{
    val candidates=artists.distinct().groupBy{it.catalog to it.nativeId}.values.mapNotNull{it.singleOrNull()}.sortedWith(compareBy({it.catalog.ordinal},{it.nativeId}))
    val matches=mutableListOf<DirectReferenceArtistPair>()
    for((index,a) in candidates.withIndex())for(b in candidates.drop(index+1)){
        if(a.catalog==b.catalog||a.nativeId.isBlank()||b.nativeId.isBlank()||
            ariaSearchFold(a.title).isBlank()||ariaSearchFold(a.title)!=ariaSearchFold(b.title))continue
        val left=a.editions.filter{acceptedEdition(it,a)}
        val right=b.editions.filter{acceptedEdition(it,b)}
        val edges=left.flatMap{x->right.filter{editionMatches(x,it)}.map{DirectReferenceEditionPair(x,it)}}
        // An edition with multiple possible counterparts remains ambiguous.
        val exact=edges.filter{e->edges.count{it.left.nativeId==e.left.nativeId}==1&&
            edges.count{it.right.nativeId==e.right.nativeId}==1}
            .distinctBy{directReferenceEditionTitle(it.left.title)}
        val partialEdges=a.editions.filter{partialContext(it,a)}.flatMap{x->
            b.editions.filter{partialContext(it,b)}.mapNotNull{y->
                matchPositiveAudio(x,y).takeIf{it.isNotEmpty()}?.let{DirectReferencePartialEditionPair(x,y,it)}
            }
        }
        // Any ambiguous edition counterpart remains unproven, including
        // a partial candidate competing against an already complete match.
        val partial=partialEdges.filter{e->
            partialEdges.count{it.left.nativeId==e.left.nativeId}==1&&partialEdges.count{it.right.nativeId==e.right.nativeId}==1&&
                exact.none{it.left.nativeId==e.left.nativeId||it.right.nativeId==e.right.nativeId||
                    directReferenceEditionTitle(it.left.title)==directReferenceEditionTitle(e.left.title)}
        }.distinctBy{directReferenceEditionTitle(it.left.title)}
        val songs=(exact.flatMap{it.left.tracks}.map{ariaSearchFold(it.title)}+
            partial.flatMap{it.tracks}.map{ariaSearchFold(it.left.title)}).distinct()
        // Two distinct official album contexts and >2 independently
        // concordant audio recordings corroborate artist identity. Only
        // full exact editions can be advertised as complete albums.
        if(exact.size+partial.size>=2&&songs.size>=3)matches+=DirectReferenceArtistPair(a,b,exact,partial)
    }
    // Do not pick arbitrary homonyms or merge several native profiles from
    // the same catalog. Independent third-catalog pairs may coexist.
    fun competitor(a:DirectReferenceArtist,b:DirectReferenceArtist)=matches.count{
        (it.left.catalog==a.catalog&&it.left.nativeId==a.nativeId&&it.right.catalog==b.catalog)||
        (it.right.catalog==a.catalog&&it.right.nativeId==a.nativeId&&it.left.catalog==b.catalog)
    }
    return matches.filter{competitor(it.left,it.right)==1&&competitor(it.right,it.left)==1}
}
