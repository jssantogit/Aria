package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.*
import com.music.aria.ui.*
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.*
import kotlinx.serialization.json.Json

/** Temporary public metadata only. Neither raw candidates nor account state
 * nor provider responses are persisted. Rebuild all evidence before use. */
internal class AriaArtistProofCache(private val dir:File){
    @Serializable private data class Card(val source:String,val kind:String,val id:String,
        val title:String,val credit:String?,val artist:String?,val album:String?,val duration:Long?,val art:String?)
    @Serializable private data class Snapshot(val at:Long,val artists:List<DirectReferenceArtist>,val cards:List<Card>)
    companion object{
        private val lock=Any()
        private const val MAX=524288
        private const val TTL=300000L
    }
    private fun file(q:String):File{
        val bytes=MessageDigest.getInstance("SHA-256").digest(sourceNameKey(q).toByteArray())
        return File(dir,bytes.joinToString(""){"%02x".format(it.toInt() and 255)}+".json")
    }
    private fun artwork(value:String?)=value?.takeIf{it.startsWith("https://")&&
        it.length<=2048&&!it.contains('?')&&!it.contains('#')&&!it.contains('@')}
    fun save(q:String,proof:AriaReferenceSearchProof?,at:Long){
        val target=file(q)
        synchronized(lock){
            if(target.lastModified()>at)return
            target.delete()
            if(proof==null)return
            val pairs=proof.currentPairs()
            val graph=buildVerifiedReferenceGraph(pairs)
            val artist=graph.groups.singleOrNull{it.type==AriaSearchType.ARTIST&&it.titles.isNotEmpty()&&
                it.titles.values.all{name->sourceNameKey(name)==sourceNameKey(q)}}?:return
            val facts=pairs.flatMap{listOf(it.left,it.right)}.distinct().filter{a->
                artist.keys.any{it.catalog==a.catalog&&it.id==a.nativeId}}
            if(facts.size!=artist.keys.size)return
            val cards=proof.currentRows().mapNotNull{row->
                val key=referenceSearchKey(row)?:return@mapNotNull null
                val group=graph.find(key)?:return@mapNotNull null
                if(group.identity!=artist.identity&&artist.identity !in group.artists)return@mapNotNull null
                Card(key.catalog.name,row.identity.kind.name,key.id,row.title,row.subtitle,row.artistNativeId,
                    row.albumNativeId,row.durationMs,artwork(row.artworkUrl))
            }.distinctBy{Triple(it.source,it.kind,it.id)}.sortedBy{it.kind!="ARTIST"}.take(120)
            if(cards.none{it.kind=="ARTIST"})return
            val bytes=Json.encodeToString(Snapshot(at,facts,cards)).toByteArray()
            if(bytes.size>MAX)return
            dir.mkdirs()
            val tmp=File.createTempFile("pending",".tmp",dir)
            try{
                tmp.writeBytes(bytes)
                if(!tmp.renameTo(target))return
                target.setLastModified(at)
            }finally{tmp.delete()}
            dir.listFiles()?.filter{it.extension=="json"}?.sortedByDescending{it.lastModified()}
                ?.forEachIndexed{i,f->if(i>=32||at-f.lastModified()>TTL)f.delete()}
        }
    }
    fun read(q:String,g:ProviderPolicyGate,now:()->Long):AriaReferenceSearchProof?{
        val snapshot=try{
            synchronized(lock){
                val file=file(q)
                if(!file.isFile)return null
                if(file.length() !in 1L..MAX.toLong()||now()-file.lastModified() !in 0L..TTL){file.delete();return null}
                Json.decodeFromString<Snapshot>(file.readText())
            }
        }catch(_:Exception){return null}
        if(now()-snapshot.at !in 0L..TTL)return null
        fun provider(c:AriaReferenceCatalog)=when(c){
            AriaReferenceCatalog.AMS->BuiltInProviderKeys.APPLE_MUSIC_WEB
            AriaReferenceCatalog.SPOTIFY->BuiltInProviderKeys.SPOTIFY
            AriaReferenceCatalog.YOUTUBE_MUSIC->BuiltInProviderKeys.YOUTUBE_MUSIC
        }
        val required=snapshot.artists.flatMap{a->listOf(ProviderCapability.CATALOG_SEARCH to provider(a.catalog),
            ProviderCapability.EDITORIAL_DISCOGRAPHY to provider(a.catalog))}
        val lease=ProviderReadLease.acquire(g,required)?:return null
        val pairs=matchDirectReferenceArtists(snapshot.artists)
        if(pairs.isEmpty()||snapshot.artists.any{sourceNameKey(it.title)!=sourceNameKey(q)})return null
        val rows=snapshot.cards.map{card->
            val c=AriaReferenceCatalog.valueOf(card.source)
            val kind=CatalogSearchKind.valueOf(card.kind)
            val key=provider(c)
            val cap=if(kind==CatalogSearchKind.ARTIST)ProviderCapability.ARTIST_ARTWORK else ProviderCapability.RELEASE_ARTWORK
            CatalogSearchItem(CatalogNativeIdentity(key,kind,card.id,if(c==AriaReferenceCatalog.SPOTIFY)null else "br"),
                card.title,card.credit,artistNativeId=card.artist,albumNativeId=card.album,durationMs=card.duration,
                artworkUrl=artwork(card.art)?.takeIf{g.open(cap,key)!=null})
        }
        return object:AriaReferenceSearchProof{
            private fun current()=lease.isCurrent()&&now()-snapshot.at in 0L..TTL
            override fun currentPairs()=if(current())pairs else emptyList()
            override fun currentRows()=if(current())rows else emptyList()
        }
    }
}
