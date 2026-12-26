package com.music.aria

import com.music.aria.data.catalog.metadata.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AriaPagedCatalogReaderTest {
    private val generation="a".repeat(64)
    private val route="genre:11111111-1111-1111-1111-111111111111:tracks"
    private val asset="catalog-pack-00000.bin"
    private fun hash(b:ByteArray)=MessageDigest.getInstance("SHA-256").digest(b).joinToString(""){"%02x".format(it.toInt() and 255)}
    @Test fun signedDirectoryCursorAndRevocation(){
        val bytes=ByteArrayOutputStream()
        fun putBlock(json:JsonObject):JsonObject{
            val raw=json.toString().toByteArray()
            val compressed=ByteArrayOutputStream().also{out->GZIPOutputStream(out).use{it.write(raw)}}.toByteArray()
            val offset=bytes.size();bytes.write(compressed)
            return buildJsonObject{put("asset",asset);put("offset",offset);put("length",compressed.size);put("raw_length",raw.size);put("sha256",hash(compressed))}
        }
        fun page(n:Int,num:Int)=putBlock(buildJsonObject{
            put("schema",1);put("generation",generation);put("route",route);put("page",n)
            put("rows",JsonArray((0 until num).map{i->buildJsonObject{put("id","11111111-1111-1111-1111-"+(n*50+i+1).toString().padStart(12,'0'));put("title","Track $n/$i");put("evidence","joint_snapshot_candidate")}}))
        })
        val p0=page(0,50);val p1=page(1,1)
        val block=putBlock(buildJsonObject{put("generation",generation);put("route",route);put("first_page",0);put("pages",JsonArray(listOf(p0,p1)))})
        val header=putBlock(buildJsonObject{put("generation",generation);put("route",route);put("total",51);put("page_size",50);put("page_count",2);put("blocks",JsonArray(listOf(buildJsonObject{put("first_page",0);put("count",2);put("ref",block)})))})
        val dir=putBlock(buildJsonObject{put("generation",generation);put("bucket","genre/11");put("routes",JsonArray(listOf(buildJsonObject{put("route",route);put("rows",51);put("pages",2);put("ref",header)})))})
        val packed=bytes.toByteArray()
        val root=buildJsonObject{
            put("schema",1);put("scope","paged_catalog_offline_candidate_not_production");put("generation",generation);put("page_size",50)
            put("assets",buildJsonObject{put(asset,buildJsonObject{put("size",packed.size);put("sha256",hash(packed))})})
            put("directory",buildJsonObject{put("genre/11",JsonArray(listOf(buildJsonObject{put("first",route);put("last",route);put("ref",dir)})))})
        }.toString().toByteArray()
        val pair=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        val signature=Signature.getInstance("SHA256withECDSA").apply{initSign(pair.private);update(root)}.sign()
        var allowed=true;var calls=0;var corrupt=false
        val fetch=AriaPagedRangeSource{name,offset,length,total->
            assertEquals(asset,name);assertEquals(packed.size.toLong(),total);calls++
            packed.copyOfRange(offset.toInt(),offset.toInt()+length).also{if(corrupt)it[0]=(it[0].toInt() xor 1).toByte()}
        }
        val reader=AriaPagedCatalogReader.open(root,signature,pair.public,generation,fetch){allowed}!!
        val first=reader.page(route)!!;assertEquals(50,first.rows.size);assertEquals(51,first.total)
        val next=reader.page(route,first.next)!!;assertEquals(1,next.rows.size);assertNull(next.next)
        assertNull(reader.page(route,AriaPagedCursor("b".repeat(64),route,1)))
        assertNull(reader.page(route,AriaPagedCursor(generation,route.replace("tracks","albums"),1)))
        val before=calls;allowed=false;assertNull(reader.page(route));assertEquals(before,calls)
        allowed=true;corrupt=true
        val bad=AriaPagedCatalogReader.open(root,signature,pair.public,generation,fetch){allowed}!!
        assertNull(bad.page(route))
        assertNull(AriaPagedCatalogReader.open(root.copyOf().also{it[0]=0},signature,pair.public,generation,fetch){true})
    }

    private class Connection(url:URL,val code:Int,val bytes:ByteArray,val headersIn:Map<String,String>):HttpURLConnection(url){
        val headersOut=mutableMapOf<String,String>()
        override fun setRequestProperty(key:String,value:String){headersOut[key]=value}
        override fun getResponseCode()=code
        override fun getContentLengthLong()=bytes.size.toLong()
        override fun getHeaderField(name:String)=headersIn[name]
        override fun getInputStream()=ByteArrayInputStream(bytes)
        override fun disconnect(){}
        override fun usingProxy()=false
        override fun connect(){}
    }
    @Test fun rejectsWholePackAndStripsCredentialOnRangeRedirect(){
        val token="github_pat_"+"a".repeat(82)
        val seen=mutableListOf<Connection>()
        var secondCode=206
        val client=AriaPagedAssetTransport(token,{true},mapOf(asset to 123L),{url->
            val conn=if(url.host=="api.github.com")Connection(url,302,byteArrayOf(),mapOf("Location" to "https://release-assets.githubusercontent.com/a"))
            else Connection(url,secondCode,byteArrayOf(1,2,3),mapOf("Content-Range" to "bytes 7-9/100"))
            seen+=conn;conn
        })
        assertArrayEquals(byteArrayOf(1,2,3),client.read(asset,7,3,100))
        assertEquals("Bearer $token",seen[0].headersOut["Authorization"])
        assertFalse(seen[1].headersOut.containsKey("Authorization"))
        assertEquals("bytes=7-9",seen[1].headersOut["Range"])
        seen.clear();secondCode=200;assertNull(client.read(asset,7,3,100))
    }
}
