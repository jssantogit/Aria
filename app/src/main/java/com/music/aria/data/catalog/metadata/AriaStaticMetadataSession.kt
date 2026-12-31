package com.music.aria.data.catalog.metadata

import java.util.UUID
import kotlinx.serialization.json.*

/** Wire lexicographic ordering agrees with Python Unicode code-point ordering,
 * unlike Java UTF-16 comparison for supplementary characters. */
internal fun ariaCompareUtf8(a:String,b:String):Int {
    val x=a.toByteArray(Charsets.UTF_8);val y=b.toByteArray(Charsets.UTF_8)
    for(i in 0 until minOf(x.size,y.size)){
        val c=(x[i].toInt() and 255).compareTo(y[i].toInt() and 255)
        if(c!=0)return c
    }
    return x.size.compareTo(y.size)
}
internal fun ariaLookupRoute(kind:String,key:String):String? {
    if(kind !in setOf("name","title","musicbrainz_recording","musicbrainz_artist","musicbrainz_release_group","musicbrainz_release")||
        key.isEmpty()||key.length>4096)return null
    val prefix=key.toByteArray(Charsets.UTF_8).take(2).joinToString(""){"%02x".format(it.toInt() and 255)}
    return "lookup/$kind/$prefix"
}
internal data class AriaLookupCursor(val generationRoot:String,val kind:String,val key:String,val page:Int,val offset:Int)
internal data class AriaLookupPage(val rows:List<JsonObject>,val next:AriaLookupCursor?)
internal interface AriaStaticPageAccess {
    val binding:String
    fun page(route:String,cursor:AriaPagedCursor?=null):AriaPagedCatalogPage?
    fun pageAt(route:String,page:Int):AriaPagedCatalogPage?
}
internal fun AriaPagedCatalogReader.access()=object:AriaStaticPageAccess{
    override val binding=cursorBinding()
    override fun page(route:String,cursor:AriaPagedCursor?)=this@access.page(route,cursor)
    override fun pageAt(route:String,page:Int)=this@access.pageAt(route,page)
}
private fun JsonObject.stringValue(k:String)=(get(k) as? JsonPrimitive)?.takeIf{it.isString}?.content
private fun JsonObject.intValue(k:String)=(get(k) as? JsonPrimitive)?.takeUnless{it.isString}?.intOrNull
private fun JsonObject.objectValue(k:String)=get(k) as? JsonObject
private fun ariaValidUuid(v:String)=try{UUID.fromString(v).toString()==v}catch(_:Exception){false}

/** One session pins ALL four family roots to the same verified channel.
 * It exposes metadata only, never a provider identity or playback grant. */
internal class AriaStaticMetadataSession(
    val generation:String,private val catalog:AriaStaticPageAccess,
    private val entities:AriaStaticPageAccess,private val lookup:AriaStaticPageAccess,
    private val authorized:()->Boolean,
) {
    fun isCurrent()=authorized()
    fun catalog(section:String,cursor:AriaPagedCursor?=null):AriaPagedCatalogPage? {
        if(!authorized()||section !in setOf("recordings","videos","artists","release_groups","discogs_artists","discogs_releases","discogs_titles","official_editions"))return null
        return catalog.page("catalog/$section",cursor)?.takeIf{authorized()}
    }
    fun entity(namespace:String,id:String,section:String,cursor:AriaPagedCursor?=null):AriaPagedCatalogPage? {
        val allowed=when(namespace){
            "musicbrainz_artist"->setOf("artist_recordings","artist_release_groups")
            "musicbrainz_release_group"->setOf("group_editions")
            "musicbrainz_release"->setOf("edition_tracks")
            "musicbrainz_recording"->setOf("recording_aliases","recording_edition_titles","recording_isrcs")
            else->emptySet()
        }
        if(!authorized()||!ariaValidUuid(id)||section !in allowed)return null
        return entities.page("entity/$namespace/$id/$section",cursor)?.takeIf{authorized()}
    }
    /** The normalized key is computed by the caller using the shared NFKC/casefold contract.
     * Binary search lands on the first matching page, then walks only pages containing this key. */
    fun exact(kind:String,key:String,cursor:AriaLookupCursor?=null):AriaLookupPage? {
        if(!authorized())return null
        val route=ariaLookupRoute(kind,key)?:return null
        if(cursor!=null&&(cursor.generationRoot!=lookup.binding||cursor.kind!=kind||cursor.key!=key||cursor.page<0||cursor.offset !in 0 until AriaPagedCatalogReader.PAGE))return null
        val first=lookup.pageAt(route,0)?:return null
        if(first.total==0)return if(cursor==null)AriaLookupPage(emptyList(),null)else null
        val totalPages=((first.total.toLong()+AriaPagedCatalogReader.PAGE-1)/AriaPagedCatalogReader.PAGE).toInt()
        fun page(n:Int)=if(n==0)first else lookup.pageAt(route,n)
        var n=cursor?.page?:run {
            var lo=0;var hi=totalPages
            while(lo<hi){
                val mid=lo+(hi-lo)/2;val last=page(mid)?.rows?.lastOrNull()?.stringValue("key")?:return null
                if(ariaCompareUtf8(last,key)<0)lo=mid+1 else hi=mid
            }
            lo
        }
        if(n>=totalPages)return if(cursor==null)AriaLookupPage(emptyList(),null)else null
        var offset=cursor?.offset?:0
        val out=mutableListOf<JsonObject>()
        while(n<totalPages&&authorized()){
            val p=page(n)?:return null
            if(p.total!=first.total||offset>=p.rows.size)return null
            for(i in offset until p.rows.size){
                val r=p.rows[i];val k=r.stringValue("key")?:return null
                val c=ariaCompareUtf8(k,key)
                if(c>0)return AriaLookupPage(out,null).takeIf{authorized()}
                if(c<0){if(cursor!=null&&out.isEmpty())return null;continue}
                if(out.size==AriaPagedCatalogReader.PAGE)return AriaLookupPage(out,AriaLookupCursor(lookup.binding,kind,key,n,i)).takeIf{authorized()}
                out+=r
            }
            n++;offset=0
        }
        return AriaLookupPage(out,null).takeIf{authorized()}
    }
    /** Dereference the pointer against the pinned global catalog and check UUID again. */
    fun byUuid(namespace:String,id:String):JsonObject? {
        if(!authorized()||!ariaValidUuid(id)||namespace !in setOf("musicbrainz_recording","musicbrainz_artist","musicbrainz_release_group","musicbrainz_release"))return null
        val p=exact(namespace,id)?:return null
        if(p.next!=null||p.rows.size!=1)return null
        val pointer=p.rows.single()
        val expected=buildJsonObject{put("namespace",namespace);put("id",id)}
        if(pointer.objectValue("identity")!=expected)return null
        val route=pointer.stringValue("catalog_route")?:return null
        val allowed=when(namespace){
            "musicbrainz_recording"->setOf("catalog/recordings","catalog/videos")
            "musicbrainz_artist"->setOf("catalog/artists")
            "musicbrainz_release_group"->setOf("catalog/release_groups")
            else->setOf("catalog/official_editions")
        }
        val page=pointer.intValue("catalog_page")?.takeIf{it>=0}?:return null
        val row=pointer.intValue("catalog_row")?.takeIf{it in 0 until AriaPagedCatalogReader.PAGE}?:return null
        if(route !in allowed)return null
        return catalog.pageAt(route,page)?.rows?.getOrNull(row)?.takeIf{it.objectValue("identity")==expected&&authorized()}
    }
}
