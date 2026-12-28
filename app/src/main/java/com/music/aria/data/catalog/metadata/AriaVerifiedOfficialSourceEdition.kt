package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.CatalogSearchItem
import com.music.aria.ui.*

/** Single-source exceptions are NOT ordinary one-provider matches. They
 * depend on a previously cross-confirmed artist and an affirmative exact
 * source-owned complete official edition. A provider-specific version
 * name is only a candidate selector; never the proof. */
internal data class AriaVerifiedOfficialSourceEdition(
    val artist:ReferenceNativeKey,val candidate:ReferenceNativeKey,
    val title:String,val edition:DirectReferenceEdition,val explicitlyCredited:Boolean,
)
internal fun officialSourceEditionLabel(source:AriaReferenceCatalog,title:String):Boolean{
    val folded=" "+ariaSearchFold(title)+" "
    val labels=when(source){
        AriaReferenceCatalog.AMS->listOf("apple music version","apple music sessions","apple music live","apple music edition","apple music exclusive")
        AriaReferenceCatalog.SPOTIFY->listOf("spotify singles","spotify session","spotify version","spotify edition","spotify exclusive")
        AriaReferenceCatalog.YOUTUBE_MUSIC->listOf("youtube music version","youtube music sessions","youtube music edition","youtube music exclusive")
    }
    return labels.any{" $it " in folded}
}
internal fun officialSourceEditionEvidence(row:CatalogSearchItem,artist:ReferenceNativeKey,edition:DirectReferenceEdition):AriaVerifiedOfficialSourceEdition?{
    val key=referenceSearchKey(row)?:return null
    if(key.catalog!=artist.catalog||artist.type!=AriaSearchType.ARTIST||
        key.type !in setOf(AriaSearchType.ALBUM,AriaSearchType.TRACK)||
        (row.artistNativeId!=null&&row.artistNativeId!=artist.id)||edition.catalog!=artist.catalog||
        edition.artistNativeId!=artist.id||artist.id !in edition.creditedArtistIds||
        !edition.completeOfficialAudio||!edition.officialArtistAlbumContext||edition.year==null||
        !officialSourceEditionLabel(key.catalog,row.title))return null
    val exact=if(key.type==AriaSearchType.ALBUM){
        key.id==edition.nativeId&&directReferenceEditionTitle(row.title)==directReferenceEditionTitle(edition.title)
    }else{
        val track=edition.tracks.singleOrNull{it.nativeId==key.id}?:return null
        row.albumNativeId==edition.nativeId&&track.explicitAudio&&artist.id in track.artistNativeIds&&
            (!track.contextualCredit||row.artistNativeId==artist.id)&&
            ariaSearchFold(track.title)==ariaSearchFold(row.title)&&track.position>0&&track.durationMs>0&&
            (row.durationMs==null||kotlin.math.abs(row.durationMs-track.durationMs)<=2_000L)
    }
    return if(exact)AriaVerifiedOfficialSourceEdition(artist,key,row.title,edition,true)else null
}
internal fun appendVerifiedOfficialSourceEditions(
    graph:AriaVerifiedReferenceGraph,exceptions:List<AriaVerifiedOfficialSourceEdition>,
):AriaVerifiedReferenceGraph{
    val extra=mutableListOf<VerifiedReferenceGroup>()
    for((key,rows) in exceptions.groupBy{it.candidate}){
        if(graph.find(key)!=null)continue // independent consensus takes precedence
        val proof=rows.distinct().singleOrNull()?:continue
        val artist=graph.find(proof.artist)?:continue
        val e=proof.edition
        if(artist.type!=AriaSearchType.ARTIST||artist.keys.size<2||proof.artist.catalog!=key.catalog||
            !proof.explicitlyCredited||e.catalog!=key.catalog||e.artistNativeId!=proof.artist.id||
            proof.artist.id !in e.creditedArtistIds||!e.completeOfficialAudio||!e.officialArtistAlbumContext||e.year==null||e.year !in 1900..2100||
            !officialSourceEditionLabel(key.catalog,proof.title))continue
        val exact=when(key.type){
            AriaSearchType.ALBUM->e.nativeId==key.id&&directReferenceEditionTitle(e.title)==directReferenceEditionTitle(proof.title)
            AriaSearchType.TRACK->e.tracks.singleOrNull{it.nativeId==key.id}?.let{
                it.explicitAudio&&proof.artist.id in it.artistNativeIds&&ariaSearchFold(it.title)==ariaSearchFold(proof.title)
            }==true
            else->false
        }
        if(!exact)continue
        extra+=VerifiedReferenceGroup(key.type,setOf(key),setOf(artist.identity),mapOf(key to proof.title),singleOfficial=true)
    }
    return AriaVerifiedReferenceGraph(graph.groups+extra)
}
