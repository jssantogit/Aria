package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.*
import com.music.aria.ui.*

/** A proof snapshot exposes only still-authorized direct pairs. It may
 * lose a source after loading; the public projection must re-evaluate it. */
internal fun interface AriaReferenceSearchProof{
    fun currentPairs():List<DirectReferenceArtistPair>
    fun currentOfficialEditions():List<AriaVerifiedOfficialSourceEdition> = emptyList()
}
internal fun interface AriaReferenceSearchEvidence{
    suspend fun verify(query:String,rows:List<CatalogSearchItem>):AriaReferenceSearchProof
}
internal fun referenceArtistSeeds(rows:List<CatalogSearchItem>,query:String):List<AriaDirectReferenceReader.Seed>{
    val folded=ariaSearchFold(query)
    return rows.sortedBy{row->
        val title=ariaSearchFold(row.title);val credit=ariaSearchFold(row.subtitle.orEmpty())
        when{
            row.identity.kind==CatalogSearchKind.ARTIST&&title==folded->0
            title==folded||"$title $credit"==folded||"$credit $title"==folded->1
            credit==folded->2
            row.identity.kind==CatalogSearchKind.ARTIST->3
            else->4
        }
    }.mapNotNull{row->
        val key=referenceSearchKey(row)?:return@mapNotNull null
        val id=if(key.type==AriaSearchType.ARTIST)key.id else row.artistNativeId?:return@mapNotNull null
        val name=if(key.type==AriaSearchType.ARTIST)row.title else row.subtitle?.takeIf{it.isNotBlank()}?:return@mapNotNull null
        if(id.isBlank()||name.isBlank())return@mapNotNull null
        AriaDirectReferenceReader.Seed(key.catalog,id,name)
    }.distinct()
}
internal fun preferredReferenceEditions(rows:List<CatalogSearchItem>,query:String):Set<Pair<AriaReferenceCatalog,String>>{
    val q=ariaSearchFold(query)
    return rows.filter{r->
        val title=ariaSearchFold(r.title);val credit=ariaSearchFold(r.subtitle.orEmpty())
        title==q||"$title $credit"==q||"$credit $title"==q
    }.mapNotNull{r->
        val key=referenceSearchKey(r)?:return@mapNotNull null
        val id=when(key.type){AriaSearchType.ALBUM->key.id;AriaSearchType.TRACK->r.albumNativeId;else->null}
        id?.takeIf{it.isNotBlank()}?.let{key.catalog to it}
    }.toSet()
}
internal class DirectAriaReferenceSearchEvidence(
    gate:ProviderPolicyGate,currentGate:()->ProviderPolicyGate?,
):AriaReferenceSearchEvidence{
    private val reader=AriaDirectReferenceReader(gate,currentGate)
    override suspend fun verify(query:String,rows:List<CatalogSearchItem>):AriaReferenceSearchProof{
        val resolution=reader.resolve(referenceArtistSeeds(rows,query),query,preferredReferenceEditions(rows,query))
        val graph=buildVerifiedReferenceGraph(resolution.currentPairs())
        val unique=mutableListOf<Pair<AriaDirectReferenceReader.Anchor,AriaVerifiedOfficialSourceEdition>>()
        val candidates=rows.filter{row->
            val key=referenceSearchKey(row)
            key!=null&&key.type in setOf(AriaSearchType.ALBUM,AriaSearchType.TRACK)&&
                graph.find(key)==null&&officialSourceEditionLabel(key.catalog,row.title)
        }.distinctBy{it.identity}.take(3)
        for(row in candidates){
            val key=referenceSearchKey(row)?:continue
            val albumId=if(key.type==AriaSearchType.ALBUM)key.id else row.albumNativeId
            val anchor=resolution.anchors.filter{a->
                a.seed.catalog==key.catalog&&a.current()&&
                    (row.artistNativeId?.let{it==a.seed.nativeId}?:a.refs.any{it.id==albumId})&&
                    graph.find(ReferenceNativeKey(AriaSearchType.ARTIST,a.seed.catalog,a.seed.nativeId))!=null
            }.singleOrNull()?:continue
            val edition=reader.candidateEdition(anchor,row).edition?:continue
            val artist=ReferenceNativeKey(AriaSearchType.ARTIST,anchor.seed.catalog,anchor.seed.nativeId)
            officialSourceEditionEvidence(row,artist,edition)?.let{unique+=anchor to it}
        }
        return object:AriaReferenceSearchProof{
            override fun currentPairs()=resolution.currentPairs()
            override fun currentOfficialEditions()=unique.filter{it.first.current()}.map{it.second}
        }
    }
}
/** Merge only facts still backed by available pair proofs. Pagination may
 * add an edition for a known artist; it cannot overwrite contradictory
 * native metadata or manufacture an additional source. */
internal fun mergeSearchProofs(proofs:List<AriaReferenceSearchProof>):AriaVerifiedReferenceGraph{
    val pairs=proofs.flatMap{it.currentPairs()}
    val artists=pairs.flatMap{listOf(it.left,it.right)}.groupBy{it.catalog to it.nativeId}.values.mapNotNull{rows->
        val first=rows.first()
        if(rows.map{ariaSearchFold(it.title)}.distinct().size!=1)return@mapNotNull null
        val editions=rows.flatMap{it.editions}.groupBy{it.nativeId}.values.mapNotNull{values->
            values.distinct().singleOrNull()
        }
        first.copy(editions=editions)
    }
    val graph=buildVerifiedReferenceGraph(matchDirectReferenceArtists(artists))
    return appendVerifiedOfficialSourceEditions(graph,proofs.flatMap{it.currentOfficialEditions()})
}
