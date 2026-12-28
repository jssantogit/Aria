package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.*
import com.music.aria.ui.*
import java.util.UUID

/** Reciprocal lookup candidates, scoped to one immutable catalog revision.
 * The caller supplies a bounded page, never a name-to-identity assertion. */
internal data class AriaIndexArtist(val mbid:String,val name:String,val ids:Map<AriaReferenceCatalog,String>)

internal class AriaIndexEngine(
    private val lookup:(String)->List<AriaIndexArtist> = {emptyList()},
    private val current:()->Boolean = {true},
    private val now:()->Long = {System.currentTimeMillis()},
){
    private data class Entry(val owner:ProviderPolicyGate,val at:Long,val proof:AriaReferenceSearchProof,
        val identity:String,val tickets:List<ProviderRequestTicket?>)
    private val entries=LinkedHashMap<String,Entry>(32,.75f,true)
    private fun tickets(g:ProviderPolicyGate)=listOf(BuiltInProviderKeys.APPLE_MUSIC_WEB,
        BuiltInProviderKeys.SPOTIFY,BuiltInProviderKeys.YOUTUBE_MUSIC).flatMap{p->
        listOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY,
            ProviderCapability.ARTIST_ARTWORK,ProviderCapability.RELEASE_ARTWORK).map{g.open(it,p)}
    }
    private data class Loaded(val artist:AriaIndexArtist,val valid:()->Boolean)
    private val loaded=LinkedHashMap<String,Loaded>()
    @Synchronized fun install(query:String,artist:AriaIndexArtist,valid:()->Boolean){
        if(!valid())return
        loaded[sourceNameKey(query)]=Loaded(artist,valid)
        while(loaded.size>32)loaded.remove(loaded.keys.first())
    }
    @Synchronized private fun candidate(query:String):AriaIndexArtist?{
        if(!current())return null
        val page=lookup(query)
        val a=if(page.isEmpty())loaded[sourceNameKey(query)]?.takeIf{it.valid()}?.artist?:return null
            else page.singleOrNull()?:return null
        return a.takeIf{ariaSearchFold(a.name)==ariaSearchFold(query)&&
            runCatching{UUID.fromString(a.mbid).toString()==a.mbid}.getOrDefault(false)&&
            a.ids.size>=2&&a.ids.values.all{it.isNotBlank()}}
    }
    fun seeds(query:String,observed:List<AriaDirectReferenceReader.Seed>):List<AriaDirectReferenceReader.Seed>{
        val a=candidate(query)?:return emptyList()
        val literal=observed.filter{directReferenceArtistTitle(it.title)==directReferenceArtistTitle(query)}
        if(literal.none{a.ids[it.catalog]==it.nativeId}||
            literal.any{it.catalog in a.ids&&a.ids[it.catalog]!=it.nativeId})return emptyList()
        return a.ids.map{(c,id)->AriaDirectReferenceReader.Seed(c,id,a.name)}
            .filter{seed->literal.none{it.catalog==seed.catalog}}
    }
    private fun exact(query:String,p:AriaReferenceSearchProof)=mergeSearchProofs(listOf(p)).groups.singleOrNull{
        it.type==AriaSearchType.ARTIST&&it.titles.isNotEmpty()&&
            it.titles.values.all{t->directReferenceArtistTitle(t)==directReferenceArtistTitle(query)}
    }
    @Synchronized fun commit(query:String,g:ProviderPolicyGate,proof:AriaReferenceSearchProof?){
        val key=sourceNameKey(query)
        entries.remove(key)
        if(!current()||proof==null||key.isBlank())return
        val group=exact(query,proof)?:return
        entries[key]=Entry(g,now(),proof,group.identity,tickets(g))
        while(entries.size>32)entries.remove(entries.keys.first())
    }
    @Synchronized fun forget(query:String){entries.remove(sourceNameKey(query))}
    @Synchronized private fun valid(key:String,e:Entry,g:ProviderPolicyGate)=
        entries[key]===e&&current()&&e.owner===g&&now()-e.at in 0..300_000L&&
            e.tickets==tickets(g)&&e.tickets.all{it==null||g.accept(it)}
    @Synchronized fun read(query:String,g:ProviderPolicyGate):AriaReferenceSearchProof?{
        val key=sourceNameKey(query)
        val e=entries[key]?:return null
        if(!valid(key,e,g)||exact(query,e.proof)?.identity!=e.identity){entries.remove(key);return null}
        return object:AriaReferenceSearchProof{
            override fun currentPairs()=if(valid(key,e,g))e.proof.currentPairs()else emptyList()
            override fun currentRows()=if(valid(key,e,g))e.proof.currentRows()else emptyList()
            override fun currentOfficialEditions()=if(valid(key,e,g))e.proof.currentOfficialEditions()else emptyList()
        }
    }
    @Synchronized fun confirmedMbid(query:String,g:ProviderPolicyGate):String?=
        read(query,g)?.let{proof->
            val a=candidate(query)?:return null
            val group=exact(query,proof)?:return null
            if(group.keys.any{it.catalog in a.ids&&a.ids[it.catalog]!=it.id})return null
            verifiedReferenceArtistMbid(group,query,mapOf(a.mbid to a.name),
                mapOf(a.mbid to a.ids.map{ReferenceArtistLink(it.key,it.value)}))
        }
}
