package com.music.aria.data.catalog.metadata

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.security.PublicKey
import java.util.UUID
import kotlinx.serialization.json.*

private fun JsonObject.string(name:String)=(get(name) as? JsonPrimitive)?.takeIf{it.isString}?.content
private fun JsonObject.number(name:String)=(get(name) as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull
private fun sha256(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
private fun exactUuid(s:String)=try{UUID.fromString(s).toString()==s}catch(_:Exception){false}
internal data class AriaPagedAssetPin(val id:Long,val size:Long)
internal data class AriaPagedCandidatePin(
    val generation:String,val rootSha:String,
    val root:AriaPagedAssetPin,val signature:AriaPagedAssetPin,
    val packs:Map<String,AriaPagedAssetPin>,val genreRoutes:Map<String,String>,
){
    companion object {
        const val MAX_PIN=2*1024*1024
        fun parse(bytes:ByteArray):AriaPagedCandidatePin?{
            return try{
                if(bytes.size !in 1..MAX_PIN)return null
                val obj=Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject?:return null
                if(obj.number("schema")!=1L||obj.string("scope")!="private_paged_candidate_dev_only")return null
                val generation=obj.string("generation")?.takeIf(AriaPagedCatalogReader.HASH::matches)?:return null
                val sha=obj.string("root_sha256")?.takeIf(AriaPagedCatalogReader.HASH::matches)?:return null
                val arr=obj["assets"] as? JsonArray?:return null
                if(arr.size !in 3..999)return null
                val assets=mutableMapOf<String,AriaPagedAssetPin>();val ids=mutableSetOf<Long>()
                for(el in arr){
                    val row=el as? JsonObject?:return null
                    val name=row.string("name")?:return null
                    val id=row.number("id")?.takeIf{it>0&&ids.add(it)}?:return null
                    val size=row.number("size")?:return null
                    val cap=when(name){
                        "catalog-root.json"->AriaPagedCatalogReader.MAX_ROOT
                        "catalog-signature.der"->80
                        else->if(AriaPagedCatalogReader.PACK.matches(name))AriaPagedCatalogReader.MAX_PACK else return null
                    }
                    if(size !in 1..cap.toLong()||assets.put(name,AriaPagedAssetPin(id,size))!=null)return null
                }
                val root=assets.remove("catalog-root.json")?:return null
                val sig=assets.remove("catalog-signature.der")?:return null
                val routes=obj["genre_routes"] as? JsonObject?:return null
                if(routes.isEmpty()||routes.size>3000)return null
                val map=routes.mapValues{(label,value)->
                    val id=(value as? JsonPrimitive)?.takeIf{it.isString}?.content?:return null
                    if(label.isBlank()||label.length>200||!exactUuid(id))return null
                    id
                }
                AriaPagedCandidatePin(generation,sha,root,sig,assets,map)
            }catch(_:Exception){null}
        }
    }
}
internal interface AriaGenrePageSession {
    val editorialGenreV1:Boolean get()=false
    val discogsFormatV1:Boolean get()=false
    val homeHistoryWindow:AriaHomeHistoryWindow? get()=null
    fun isCurrent():Boolean
    fun route(nativeId:String?,exactLabel:String?,kind:String):String?
    fun page(route:String,cursor:AriaPagedCursor?=null):AriaPagedCatalogPage?
}
internal class AriaPagedCandidateSession(
    val reader:AriaPagedCatalogReader,
    val pin:AriaPagedCandidatePin,
    private val authorized:()->Boolean,
):AriaGenrePageSession{
    override fun isCurrent()=authorized()
    override fun route(nativeId:String?,exactLabel:String?,kind:String)=genreId(nativeId,exactLabel)?.let{"genre:$it:$kind"}
    override fun page(route:String,cursor:AriaPagedCursor?)=reader.page(route,cursor)
    fun genreId(nativeId:String?,exactLabel:String?):String? {
        if(!authorized())return null
        if(nativeId!=null&&exactUuid(nativeId))return nativeId
        return exactLabel?.let(pin.genreRoutes::get)
    }
}
/** Small signed documents only. Packs always go through exact HTTP206. */
internal class AriaPagedCandidateRelease(
    private val token:String,private val authorized:()->Boolean,
    private val connection:(URL)->HttpURLConnection={it.openConnection() as HttpURLConnection},
){
    fun open(pin:AriaPagedCandidatePin,key:PublicKey):AriaPagedCandidateSession?{
        if(!authorized()||!isValidAriaIndexReaderToken(token))return null
        val root=readSmall(pin.root,AriaPagedCatalogReader.MAX_ROOT)?:return null
        if(sha256(root)!=pin.rootSha||!authorized())return null
        val sig=readSmall(pin.signature,80)?:return null
        val rootObj=try{Json.parseToJsonElement(root.toString(Charsets.UTF_8)) as? JsonObject}catch(_:Exception){null}?:return null
        val signedAssets=rootObj["assets"] as? JsonObject?:return null
        if(signedAssets.keys!=pin.packs.keys||pin.packs.any{(name,asset)->
                (signedAssets[name] as? JsonObject)?.number("size")!=asset.size})return null
        val source=AriaPagedAssetTransport(token,authorized,pin.packs.mapValues{it.value.id},connection)
        val reader=AriaPagedCatalogReader.open(root,sig,key,pin.generation,source,authorized)?:return null
        return AriaPagedCandidateSession(reader,pin,authorized).takeIf{authorized()}
    }
    private fun readSmall(pin:AriaPagedAssetPin,cap:Int):ByteArray?{
        if(pin.size !in 1..cap.toLong())return null
        val started=System.nanoTime()
        fun active()=authorized()&&System.nanoTime()-started in 0L..45_000_000_000L
        var uri=URI.create("https://api.github.com/repos/jssantogit/Aria-Index/releases/assets/${pin.id}")
        for(hop in 0..3){
            if(!active()||!isAllowedAriaIndexUri(uri,hop==0))return null
            val c=try{connection(uri.toURL())}catch(_:Exception){return null}
            try{
                c.instanceFollowRedirects=false;c.requestMethod="GET";c.connectTimeout=5000;c.readTimeout=8000
                c.setRequestProperty("Accept","application/octet-stream");c.setRequestProperty("Accept-Encoding","identity");c.setRequestProperty("User-Agent","Aria-Index")
                if(hop==0){c.setRequestProperty("Authorization","Bearer $token");c.setRequestProperty("X-GitHub-Api-Version","2022-11-28")}
                if(!active())return null
                when(c.responseCode){
                    200->{
                        if(c.contentLengthLong>=0&&c.contentLengthLong!=pin.size)return null
                        val out=ByteArrayOutputStream(minOf(8192,pin.size.toInt()))
                        c.inputStream.use{input->
                            val buffer=ByteArray(8192)
                            while(active()){
                                val n=input.read(buffer)
                                if(n<0)return out.toByteArray().takeIf{active()&&it.size.toLong()==pin.size}
                                if(n==0||n>pin.size-out.size())return null
                                out.write(buffer,0,n)
                            }
                        }
                        return null
                    }
                    301,302,303,307,308->uri=URI.create(c.getHeaderField("Location")?:return null)
                    else->return null
                }
            }catch(_:Exception){return null}finally{c.disconnect()}
        }
        return null
    }
}
