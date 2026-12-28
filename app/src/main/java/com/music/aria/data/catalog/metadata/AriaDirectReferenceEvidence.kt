package com.music.aria.data.catalog.metadata

import com.music.aria.ui.*
import kotlin.math.abs

/** Current provider-owned metadata, not an inferred MusicBrainz title match.
 * An edition is eligible only after exact native artist membership and a
 * complete official audio-only tracklist have been verified by its adapter. */
internal data class DirectReferenceTrack(
    val nativeId:String,val title:String,val durationMs:Long,val position:Int,
    val artistNativeIds:Set<String>,
)
internal data class DirectReferenceEdition(
    val catalog:AriaReferenceCatalog,val nativeId:String,val artistNativeId:String,
    val title:String,val year:Int?,val completeOfficialAudio:Boolean,
    val creditedArtistIds:Set<String>,val tracks:List<DirectReferenceTrack>,
)
internal data class DirectReferenceArtist(
    val catalog:AriaReferenceCatalog,val nativeId:String,val title:String,
    val editions:List<DirectReferenceEdition>,
)
internal data class DirectReferenceEditionPair(
    val left:DirectReferenceEdition,val right:DirectReferenceEdition,
)
internal data class DirectReferenceArtistPair(
    val left:DirectReferenceArtist,val right:DirectReferenceArtist,
    val editions:List<DirectReferenceEditionPair>,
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
            it.durationMs in 15_000L..7_200_000L&&a.nativeId in it.artistNativeIds}
}
private fun editionMatches(a:DirectReferenceEdition,b:DirectReferenceEdition):Boolean=
    a.catalog!=b.catalog&&a.year==b.year&&directReferenceEditionTitle(a.title)==directReferenceEditionTitle(b.title)&&
        a.tracks.size==b.tracks.size&&a.tracks.zip(b.tracks).all{(x,y)->
            x.position==y.position&&ariaSearchFold(x.title)==ariaSearchFold(y.title)&&abs(x.durationMs-y.durationMs)<=2_000L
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
        val songs=exact.flatMap{it.left.tracks}.map{ariaSearchFold(it.title)}.distinct()
        // Two separate complete editions plus at least 3 distinct tracks
        // corroborate the same credited artist, not merely its name.
        if(exact.size>=2&&songs.size>=3)matches+=DirectReferenceArtistPair(a,b,exact)
    }
    // Do not pick arbitrary homonyms or merge several native profiles from
    // the same catalog. Independent third-catalog pairs may coexist.
    fun competitor(a:DirectReferenceArtist,b:DirectReferenceArtist)=matches.count{
        (it.left.catalog==a.catalog&&it.left.nativeId==a.nativeId&&it.right.catalog==b.catalog)||
        (it.right.catalog==a.catalog&&it.right.nativeId==a.nativeId&&it.left.catalog==b.catalog)
    }
    return matches.filter{competitor(it.left,it.right)==1&&competitor(it.right,it.left)==1}
}
