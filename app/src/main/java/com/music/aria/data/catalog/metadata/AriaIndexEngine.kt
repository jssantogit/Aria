package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.*
import com.music.aria.ui.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import com.music.aria.data.spotify.SpotifyLibrary

// Static lookup keys follow title_key in aria_index_recording_aliases.py.
// Keep marks and symbols. A punctuation match may schedule reads only.
private val indexSeparators=Regex("""[^\p{L}\p{M}\p{N}\p{S}]+""")
internal fun indexArtistKey(value:String)=sourceNameKey(value)
    .replace("ß","ss").replace('ς','σ').replace(indexSeparators," ").trim()

/** Reciprocal lookup candidates, scoped to one immutable catalog revision.
 * The caller supplies a bounded page, never a name-to-identity assertion. */
internal data class AriaIndexArtist(val mbid:String,val name:String,val ids:Map<AriaReferenceCatalog,String>)

internal class AriaIndexEngine(
    private val lookup:(String)->List<AriaIndexArtist> = {emptyList()},
    private val current:()->Boolean = {true},
    private val now:()->Long = {System.currentTimeMillis()},
){
    private data class Entry(val owner:ProviderPolicyGate,val at:Long,val proof:AriaReferenceSearchProof,
        val identity:String,val tickets:List<ProviderRequestTicket?>,val auth:java.lang.ref.WeakReference<SpotifyLibrary.Auth>?)
    private val entries=LinkedHashMap<String,Entry>(32,.75f,true)
    private fun tickets(g:ProviderPolicyGate)=listOf(BuiltInProviderKeys.APPLE_MUSIC_WEB,
        BuiltInProviderKeys.SPOTIFY,BuiltInProviderKeys.YOUTUBE_MUSIC).flatMap{p->
        listOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY,
            ProviderCapability.ARTIST_ARTWORK,ProviderCapability.RELEASE_ARTWORK).map{g.open(it,p)}
    }
    private data class Loaded(val artists:List<AriaIndexArtist>,val session:AriaStaticMetadataSession,val valid:()->Boolean)
    private val loaded=LinkedHashMap<String,Loaded>()
    @Synchronized fun install(query:String,artists:List<AriaIndexArtist>,session:AriaStaticMetadataSession,valid:()->Boolean){
        if(!valid())return
        loaded[sourceNameKey(query)]=Loaded(artists.toList(),session,valid)
        while(loaded.size>32)loaded.remove(loaded.keys.first())
    }
    /** Only follow children present on the parent page. Root-bound cursors
     * prevent cross-artist pagination. Preserve native track occurrences. */
    suspend fun discography(query:String,g:ProviderPolicyGate):AriaIndexDiscography?{
        val uid=confirmedMbid(query,g)?:return null
        val page=synchronized(this){loaded[sourceNameKey(query)]}?:return null
        if(page.artists.none{it.mbid==uid})return null
        return AriaIndexDiscography(page.session,uid){
            synchronized(this){loaded[sourceNameKey(query)]===page}&&page.valid()&&confirmedMbid(query,g)==uid
        }
    }
    // Keep all claimants until the native graph can disambiguate them.
    // A complete page may include namesakes with no eligible links.
    @Synchronized private fun candidates(query:String):List<AriaIndexArtist>{
        if(!current())return emptyList()
        val rows=lookup(query).ifEmpty{
            loaded[sourceNameKey(query)]?.takeIf{it.valid()}?.artists.orEmpty()
        }
        if(rows.size !in 1..8||rows.distinctBy{it.mbid}.size!=rows.size)return emptyList()
        return rows.takeIf{page->page.all{a->
            runCatching{UUID.fromString(a.mbid).toString()==a.mbid}.getOrDefault(false)&&
                a.name.isNotBlank()&&a.ids.values.all{it.isNotBlank()}
        }}.orEmpty()
    }
    /** Schedule only observed IDs. A match here neither admits a result nor
     * removes competing names from the definitive verification pass. */
    fun previewIds(query:String,observed:List<AriaDirectReferenceReader.Seed>):Map<AriaReferenceCatalog,String>{
        val name=indexArtistKey(query)
        if(name.isBlank())return emptyMap()
        val page=candidates(query)
        val literal=observed.filter{directReferenceArtistTitle(it.title)==directReferenceArtistTitle(query)}
            .groupBy({it.catalog},{it.nativeId})
        val match=page.singleOrNull{candidate->
            indexArtistKey(candidate.name)==name &&
                candidate.ids.count{(c,id)->id in literal[c].orEmpty()}>=2
        }?:return emptyMap()
        if(page.any{other->other!==match && other.ids.any{(c,id)->
            match.ids[c]==id || id in literal[c].orEmpty()
        }})return emptyMap()
        val shared=match.ids.filterKeys{it in literal}
        return if(shared.all{(c,id)->id in literal[c].orEmpty()})shared else emptyMap()
    }

    fun seeds(query:String,observed:List<AriaDirectReferenceReader.Seed>):List<AriaDirectReferenceReader.Seed>{
        if(indexArtistKey(query).isEmpty())return emptyList()
        val page=candidates(query)
        val literal=observed.filter{directReferenceArtistTitle(it.title)==directReferenceArtistTitle(query)}
        val a=page.singleOrNull{row->
            row.ids.size>=2&&indexArtistKey(row.name)==indexArtistKey(query)&&
                literal.any{row.ids[it.catalog]==it.nativeId}&&
                literal.none{it.catalog in row.ids&&row.ids[it.catalog]!=it.nativeId}
        }?:return emptyList()
        if(page.any{other->other!==a&&other.ids.any{(c,id)->a.ids[c]==id}})return emptyList()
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
        entries[key]=Entry(g,now(),proof,group.identity,tickets(g),SpotifyLibrary.auth?.let{java.lang.ref.WeakReference(it)})
        while(entries.size>32)entries.remove(entries.keys.first())
    }
    @Synchronized fun forget(query:String){entries.remove(sourceNameKey(query))}
    @Synchronized private fun valid(key:String,e:Entry,g:ProviderPolicyGate)=
        entries[key]===e&&(if(e.auth==null)SpotifyLibrary.auth==null else e.auth.get()?.let{it===SpotifyLibrary.auth}==true)&&current()&&e.owner===g&&now()-e.at in 0..300_000L&&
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
            val page=candidates(query)
            val group=exact(query,proof)?:return null
            val links=page.associate{a->a.mbid to a.ids.map{ReferenceArtistLink(it.key,it.value)}}
            val id=verifiedReferenceArtistMbid(group,query,page.associate{it.mbid to it.name},links)?:return null
            val a=page.single{it.mbid==id}
            if(indexArtistKey(query).isEmpty()||indexArtistKey(a.name)!=indexArtistKey(query)||
                group.keys.any{it.catalog in a.ids&&a.ids[it.catalog]!=it.id}||
                page.any{other->other!==a&&other.ids.any{(c,n)->a.ids[c]==n}})return null
            id
        }
}

internal class AriaIndexDiscography(
    private val session:AriaStaticMetadataSession,private val artist:String,private val valid:()->Boolean,
){
    internal class Page internal constructor(internal val owner:AriaIndexDiscography,
        internal val ns:String,internal val id:String,internal val section:String,
        private val data:AriaPagedCatalogPage){
        fun rows()=if(owner.current())data.rows else emptyList()
        fun total()=if(owner.current())data.total else 0
        suspend fun more()=data.next?.let{owner.load(ns,id,section,it)}
        suspend fun open(row:JsonObject):Page?{
            if(row !in rows())return null
            val child=when(section){
                "artist_release_groups"->"musicbrainz_release_group" to "group_editions"
                "group_editions"->"musicbrainz_release" to "edition_tracks"
                else->return null
            }
            val identity=row["identity"] as? JsonObject?:return null
            if((identity["namespace"] as? JsonPrimitive)?.content!=child.first)return null
            return owner.load(child.first,(identity["id"] as? JsonPrimitive)?.content?:return null,child.second)
        }
    }
    private fun current()=session.isCurrent()&&valid()
    suspend fun first():Page?=load("musicbrainz_artist",artist,"artist_release_groups")
    private suspend fun load(ns:String,id:String,section:String,cursor:AriaPagedCursor?=null):Page?=withContext(Dispatchers.IO){
        if(!current())return@withContext null
        val data=session.entity(ns,id,section,cursor)?:return@withContext null
        if(!current())return@withContext null
        Page(this@AriaIndexDiscography,ns,id,section,data)
    }
}
