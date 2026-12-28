package com.music.aria.data.catalog.metadata

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.util.UUID
import java.util.zip.GZIPInputStream
import kotlinx.serialization.json.*

/** Version-bound range reader for the new offline candidate projection.
 * A signed root authenticates all subsequent descriptors and the compressed
 * bytes they nominate. No provider playback or genre authority is granted. */
internal fun interface AriaPagedRangeSource {
    fun read(asset: String, offset: Long, length: Int, total: Long): ByteArray?
}
internal data class AriaPagedCursor(val generation: String,val route: String,val page: Int)
internal data class AriaPagedCatalogPage(
    val rows: List<JsonObject>, val total: Int, val next: AriaPagedCursor?,
)

private fun JsonObject.txt(name:String):String?=(get(name) as? JsonPrimitive)?.takeIf{it.isString}?.content
private fun JsonObject.num(name:String):Long?=(get(name) as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull
private fun JsonObject.obj(name:String)=get(name) as? JsonObject
private fun JsonObject.arr(name:String)=get(name) as? JsonArray
private fun hexSha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){ "%02x".format(it.toInt() and 255) }
private fun canonicalUuid(s:String)=try{UUID.fromString(s).toString()==s}catch(_:Exception){false}
private fun routeBucket(route:String):String?{
    val p=route.split(':')
    if(p.size!=3||p[0] !in setOf("genre","artist","group")||!canonicalUuid(p[1])||
        p[2] !in setOf("tracks","artists","albums","singles_eps","other_releases","group_recordings"))return null
    return p[0]+"/"+p[1].take(2)
}

private val overlayUuid="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
private val overlayGenre=Regex("genre/[A-Za-z0-9_-]{1,200}/(?:aria_editorial_playlists|aria_station_recipes)")
private val overlayEntity=Regex("entity/(?:aria_editorial_playlist/"+overlayUuid+"/members|aria_station_recipe/"+overlayUuid+"/descriptor|musicbrainz_artist/"+overlayUuid+"/(?:aria_authorial_profile|aria_related_station_seed))")
internal fun ariaAuthorialOverlayRoute(route:String)=route in setOf("catalog/aria_editorial_playlists","catalog/aria_station_recipes","catalog/aria_global_editorial_playlists")||
    overlayGenre.matches(route)||overlayEntity.matches(route)
internal data class AriaHomeHistoryWindow(val first:java.time.LocalDate,val endExclusive:java.time.LocalDate){
    fun route(day:java.time.LocalDate):String?{
        val monday=day.minusDays((day.dayOfWeek.value-1).toLong())
        return if(monday>=first&&monday<endExclusive)"home/anniversary/"+monday.toString() else null
    }
}
/** Only an authenticated editorial root may advertise the exact calendar
 * window. An old root remains compatible without speculative requests. */
internal fun ariaHomeHistoryWindow(value:JsonObject?):AriaHomeHistoryWindow?{
    if(value?.txt("policy")!="home_original_album_anniversary_v1"||value.num("weeks")!=54L||
        value.num("rows")?.let{it>=0}!=true)return null
    val first=runCatching{java.time.LocalDate.parse(value.txt("first_week"))}.getOrNull()?:return null
    val end=runCatching{java.time.LocalDate.parse(value.txt("end_exclusive"))}.getOrNull()?:return null
    if(first.dayOfWeek!=java.time.DayOfWeek.MONDAY||runCatching{first.plusWeeks(54)}.getOrNull()!=end)return null
    return AriaHomeHistoryWindow(first,end)
}

internal class AriaPagedCatalogReader private constructor(
    val generation:String,private val assets:Map<String,Long>,
    private val directory:JsonObject,private val source:AriaPagedRangeSource,
    private val authorized:()->Boolean,
    private val schema:Int=1,
    private val cursorGeneration:String=generation,
    val editorialGenreV1:Boolean=false,
    val discogsFormatV1:Boolean=false,
    val homeHistoryWindow:AriaHomeHistoryWindow?=null,
    /** All additive collection families must advertise the same authenticated revision. */
    val authorialRevision:String?=null,
    private val authorialDirectory:JsonObject?=null,
){
    private val cache=object:LinkedHashMap<String,JsonObject>(16,.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,JsonObject>?)=size>16
    }
    @Synchronized private fun read(ref:JsonObject):JsonObject?{
        if(!authorized())return null
        val name=ref.txt("asset")?:return null
        val total=assets[name]?:return null
        val offset=ref.num("offset")?:return null
        val length=ref.num("length")?:return null
        val raw=ref.num("raw_length")?:return null
        val hash=ref.txt("sha256")?.takeIf{HASH.matches(it)}?:return null
        if(offset<0||length !in 1..MAX_COMPRESSED.toLong()||raw !in 1..MAX_RAW.toLong()||offset>total-length)return null
        val key="$name:$offset:$length:$raw:$hash"
        cache[key]?.let{return it.takeIf{authorized()}}
        val bytes=source.read(name,offset,length.toInt(),total)?:return null
        if(!authorized()||bytes.size.toLong()!=length||hexSha(bytes)!=hash)return null
        return try{
            val out=ByteArrayOutputStream(minOf(raw.toInt(),8192))
            GZIPInputStream(ByteArrayInputStream(bytes)).use{input->
                val buffer=ByteArray(8192)
                while(authorized()){
                    val n=input.read(buffer)
                    if(n<0)break
                    if(n==0||n>raw-out.size())return null
                    out.write(buffer,0,n)
                }
            }
            if(!authorized()||out.size().toLong()!=raw)return null
            (Json.parseToJsonElement(out.toString(Charsets.UTF_8.name())) as? JsonObject)?.also{cache[key]=it}
                ?.takeIf{authorized()}
        }catch(_:Exception){null}
    }
    /** Random access is bound to this verified root, never a caller-provided generation. */
    fun pageAt(route:String,number:Int):AriaPagedCatalogPage? =
        if(schema!=2||number<0)null else if(number==0)page(route) else page(route,AriaPagedCursor(cursorGeneration,route,number))
    fun cursorBinding():String=cursorGeneration
    /** Missing route is an empty page; malformed/unavailable data is null. */
    fun page(route:String,cursor:AriaPagedCursor?=null):AriaPagedCatalogPage? {
      return try{
        if(!authorized())return null
        if(schema==2)return pageV2(route,cursor)
        val bucket=routeBucket(route)?:return null
        if(cursor!=null&&(cursor.route!=route||cursor.generation!=generation||cursor.page<0))return null
        val number=cursor?.page?:0
        val spans=directory[bucket] as? JsonArray?:return if(number==0)AriaPagedCatalogPage(emptyList(),0,null) else null
        val matches=spans.map{it as? JsonObject?:return null}.filter{
            val first=it.txt("first")?:return null;val last=it.txt("last")?:return null
            first<=route&&route<=last
        }
        if(matches.isEmpty())return if(number==0)AriaPagedCatalogPage(emptyList(),0,null) else null
        if(matches.size!=1)return null
        val dir=read(matches.single().obj("ref")?:return null)?:return null
        if(dir.txt("generation")!=generation||dir.txt("bucket")!=bucket)return null
        val routes=dir.arr("routes")?:return null
        val entries=routes.map{it as? JsonObject?:return null}.filter{it.txt("route")==route}
        if(entries.isEmpty())return if(number==0)AriaPagedCatalogPage(emptyList(),0,null) else null
        if(entries.size!=1)return null
        val entry=entries.single()
        val total=entry.num("rows")?.takeIf{it in 1..Int.MAX_VALUE.toLong()}?.toInt()?:return null
        val count=(total.toLong()+PAGE-1)/PAGE
        if(entry.num("pages")!=count||number.toLong()>=count)return null
        val header=read(entry.obj("ref")?:return null)?:return null
        if(header.txt("generation")!=generation||header.txt("route")!=route||header.num("total")!=total.toLong()||
            header.num("page_size")!=PAGE.toLong()||header.num("page_count")!=count)return null
        val blocks=header.arr("blocks")?:return null
        val blockMatches=blocks.map{it as? JsonObject?:return null}.filter{
            val start=it.num("first_page")?:return null;val length=it.num("count")?:return null
            start>=0&&length in 1..128&&start<=number.toLong()&&number.toLong()-start<length
        }
        if(blockMatches.size!=1)return null
        val blockRef=blockMatches.single()
        val first=blockRef.num("first_page")?:return null
        val block=read(blockRef.obj("ref")?:return null)?:return null
        val pageRefs=block.arr("pages")?:return null
        if(block.txt("generation")!=generation||block.txt("route")!=route||block.num("first_page")!=first||
            pageRefs.size.toLong()!=blockRef.num("count"))return null
        val payload=read(pageRefs.getOrNull((number.toLong()-first).toInt()) as? JsonObject?:return null)?:return null
        if(payload.txt("generation")!=generation||payload.txt("route")!=route||payload.num("page")!=number.toLong()||payload.num("schema")!=1L)return null
        val rows=payload.arr("rows")?.map{it as? JsonObject?:return null}?:return null
        val expected=minOf(PAGE.toLong(),total.toLong()-number.toLong()*PAGE).toInt()
        if(rows.size!=expected)return null
        val ids=rows.map{it.txt("id")?.takeIf(::canonicalUuid)?:return null}
        if(ids.distinct().size!=ids.size||rows.any{it.txt("title").isNullOrBlank()||it.txt("evidence").isNullOrBlank()})return null
        if(!authorized())return null
        AriaPagedCatalogPage(rows,total,if(number+1L<count)AriaPagedCursor(generation,route,number+1)else null)
      }catch(_:Exception){null}
    }
    /** Follow a signed bounded tree. An absent range is distinct from corrupt/unavailable bytes. */
    private fun findV2(initial:JsonObject?,tree:String,stringKey:String?=null,numberKey:Long?=null):JsonObject? {
        var span=initial?:return null
        fun compare(a:JsonPrimitive,b:JsonPrimitive):Int {
            if(stringKey!=null){require(a.isString&&b.isString);return a.content.compareTo(b.content)}
            require(!a.isString&&!b.isString)
            return requireNotNull(a.longOrNull).compareTo(requireNotNull(b.longOrNull))
        }
        val key=if(stringKey!=null)JsonPrimitive(stringKey) else JsonPrimitive(requireNotNull(numberKey))
        fun bound(s:JsonObject,name:String)=s[name] as? JsonPrimitive?:throw IllegalArgumentException("tree bound")
        repeat(16){
            val first=bound(span,"first");val last=bound(span,"last")
            require(compare(first,last)<=0)
            if(compare(first,key)>0||compare(last,key)<0)return null
            val node=requireNotNull(read(requireNotNull(span.obj("ref"))))
            require(node.txt("generation")==generation)
            if(node.txt("kind")!="index"){require(compare(first,key)==0&&compare(last,key)==0);return node}
            require(node.txt("tree")==tree)
            val children=requireNotNull(node.arr("children")).map{it as? JsonObject?:throw IllegalArgumentException("tree child")}
            require(children.size in 1..64)
            var previous:JsonPrimitive?=null
            for(child in children){
                val a=bound(child,"first");val b=bound(child,"last");require(compare(a,b)<=0)
                previous?.let{require(compare(it,a)<0)};previous=b
            }
            require(compare(bound(children.first(),"first"),first)==0&&compare(bound(children.last(),"last"),last)==0)
            span=children.firstOrNull{compare(bound(it,"first"),key)<=0&&compare(bound(it,"last"),key)>=0}?:return null
        }
        throw IllegalArgumentException("tree depth")
    }
    fun probeV2():Boolean = try {
        if(schema!=2||!authorized())false else {
            val node=read(requireNotNull(directory.obj("ref")))
            val overlay=authorialDirectory?.let{read(requireNotNull(it.obj("ref")))}
            node!=null&&node.txt("generation")==generation&&node.txt("kind") in setOf("index","route")&&
                (authorialDirectory==null||overlay!=null&&overlay.txt("generation")==generation&&overlay.txt("kind") in setOf("index","route"))
        }
    }catch(_:Exception){false}

    private fun pageV2(route:String,cursor:AriaPagedCursor?):AriaPagedCatalogPage? {
        if(!ROUTE_V2.matches(route)||!authorized())return null
        if(cursor!=null&&(cursor.generation!=cursorGeneration||cursor.route!=route||cursor.page<0))return null
        val n=cursor?.page?:0
        val selected=if(authorialDirectory!=null&&ariaAuthorialOverlayRoute(route))authorialDirectory else directory
        val header=findV2(selected,"routes",stringKey=route)?:return if(cursor==null)AriaPagedCatalogPage(emptyList(),0,null)else null
        if(header.txt("kind")!="route"||header.txt("route")!=route||header.num("page_size")!=PAGE.toLong())return null
        val total=header.num("rows")?.takeIf{it in 1..Int.MAX_VALUE.toLong()}?.toInt()?:return null
        val count=(total.toLong()+PAGE-1)/PAGE
        if(header.num("page_count")!=count||n.toLong()>=count)return null
        val payload=findV2(requireNotNull(header.obj("pages")),"pages",numberKey=n.toLong())?:return null
        if(payload.txt("kind")!="page"||payload.txt("route")!=route||payload.num("page")!=n.toLong())return null
        val rows=payload.arr("rows")?.map{it as? JsonObject?:return null}?:return null
        if(rows.size!=minOf(PAGE.toLong(),total.toLong()-n.toLong()*PAGE).toInt())return null
        val identities=rows.map{it.obj("identity")?:return null}
        if(identities.any{it.txt("namespace").isNullOrBlank()}||!authorized())return null
        if(route.startsWith("lookup/")){
            // One source identity may appear under multiple normalized titles.
            // Duplicates within the same normalized key remain invalid.
            val keys=rows.map{it.txt("key")?.takeIf{v->v.isNotEmpty()}?:return null}
            if(keys.zipWithNext().any{(a,b)->ariaCompareUtf8(a,b)>0}||
                keys.zip(identities).distinct().size!=rows.size)return null
        }else if(identities.distinct().size!=rows.size)return null
        return AriaPagedCatalogPage(rows,total,if(n+1L<count)AriaPagedCursor(cursorGeneration,route,n+1)else null)
    }

    companion object{
        const val PAGE=50
        const val MAX_ROOT=8*1024*1024
        const val MAX_PACK=32*1024*1024
        const val MAX_RAW=512*1024
        const val MAX_COMPRESSED=1024*1024
        val HASH=Regex("[a-f0-9]{64}")
        val PACK=Regex("catalog-pack-[0-9]{5}\\.bin")
        private val ROUTE_V2=Regex("[A-Za-z0-9_./:-]{1,256}")
        /** Open a static family only when its independently signed root matches the signed channel. */
        fun openV2(root:ByteArray,signature:ByteArray,key:PublicKey,generation:String,family:String,pin:AriaStaticFamilyPin,
                   source:AriaPagedRangeSource,authorized:()->Boolean):AriaPagedCatalogReader? {
            return try {
                if(!authorized()||!HASH.matches(generation)||root.size.toLong()!=pin.root.size||
                    root.size !in 1..AriaStaticChannel.MAX_ROOT||signature.size.toLong()!=pin.signature.size||
                    signature.size !in 1..80||hexSha(root)!=pin.rootSha)return null
                if(!Signature.getInstance("SHA256withECDSA").run{initVerify(key);update(root);verify(signature)})return null
                val json=Json.parseToJsonElement(root.toString(Charsets.UTF_8)) as? JsonObject?:return null
                if(json.num("schema")!=2L||json.txt("scope")!="github_static_typed_catalog_candidate_not_production"||
                    json.txt("generation")!=generation||json.num("page_size")!=PAGE.toLong()||
                    json.obj("provenance")?.txt("family")!=family)return null
                val rows=json.obj("assets")?:return null
                if(rows.keys!=pin.packs.keys||rows.size !in 1..995)return null
                val assets=rows.mapValues{(name,element)->
                    val a=element as? JsonObject?:return null
                    val size=a.num("size")?:return null
                    if(!PACK.matches(name)||size !in 1..AriaStaticChannel.MAX_PACK||
                        pin.packs[name]?.size!=size||a.txt("sha256")?.let(HASH::matches)!=true)return null
                    size
                }
                val directory=json.obj("directory")?:return null
                val marker=json.obj("provenance")?.obj("authorial_revision")
                val overlay=json.obj("authorial_directory")
                if((marker==null)!=(overlay==null))return null
                val revision=if(marker==null)null else {
                    if(family !in setOf("catalog","genre","entities")||marker.txt("policy")!="aria-authorial-bank-v1"||
                        marker.txt("base_root_sha256")?.let(HASH::matches)!=true||marker.txt("overlay_root_sha256")?.let(HASH::matches)!=true||
                        marker.num("route_count")?.let{it>0}!=true)return null
                    marker.txt("sha256")?.takeIf(HASH::matches)?:return null
                }
                AriaPagedCatalogReader(generation,assets,directory,source,authorized,schema=2,cursorGeneration="$generation:${pin.rootSha}",
                    editorialGenreV1=family=="genre"&&json.obj("provenance")?.obj("genre_revision")?.txt("editorial_policy")=="aria_genre_editorial_v1",
                    discogsFormatV1=family=="genre"&&json.obj("provenance")?.obj("genre_revision")?.txt("editorial_policy")=="aria_genre_editorial_v1"&&json.obj("provenance")?.obj("genre_revision")?.txt("discogs_format_policy")=="discogs_native_explicit_v1",
                    homeHistoryWindow=if(family=="genre"&&json.obj("provenance")?.obj("genre_revision")?.txt("editorial_policy")=="aria_genre_editorial_v1")
                        ariaHomeHistoryWindow(json.obj("provenance")?.obj("genre_revision")?.obj("home_history"))else null,
                    authorialRevision=revision,authorialDirectory=overlay)
                    .takeIf{authorized()}
            }catch(_:Exception){null}
        }

        /** Development candidate must have an exact expected generation pinned
         * by its caller; no implicit latest or rollback to a different root. */
        fun open(root:ByteArray,signature:ByteArray,key:PublicKey,expectedGeneration:String,
                 source:AriaPagedRangeSource,authorized:()->Boolean):AriaPagedCatalogReader? {
          return try{
            if(!authorized()||root.size !in 1..MAX_ROOT||signature.size !in 1..80||!HASH.matches(expectedGeneration))return null
            val ok=Signature.getInstance("SHA256withECDSA").run{initVerify(key);update(root);verify(signature)}
            if(!ok||!authorized())return null
            val json=Json.parseToJsonElement(root.toString(Charsets.UTF_8)) as? JsonObject?:return null
            if(json.num("schema")!=1L||json.txt("scope")!="paged_catalog_offline_candidate_not_production"||
                json.txt("generation")!=expectedGeneration||json.num("page_size")!=PAGE.toLong())return null
            val assetRows=json.obj("assets")?:return null
            if(assetRows.size !in 1..997)return null
            val assets=assetRows.mapValues{(name,element)->
                val a=element as? JsonObject?:return null
                val size=a.num("size")?:return null
                if(!PACK.matches(name)||size !in 1..MAX_PACK.toLong()||a.txt("sha256")?.let(HASH::matches)!=true)return null
                size
            }
            val dir=json.obj("directory")?:return null
            if(dir.isEmpty()||dir.size>768)return null
            AriaPagedCatalogReader(expectedGeneration,assets,dir,source,authorized).takeIf{authorized()}
          }catch(_:Exception){null}
        }
    }
}
