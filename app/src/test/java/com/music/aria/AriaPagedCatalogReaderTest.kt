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
    @Test fun authorialOverlayRoutesAreDisjointFromCanonicalRoutes(){
        assertTrue(ariaAuthorialOverlayRoute("catalog/aria_editorial_playlists"))
        assertTrue(ariaAuthorialOverlayRoute("genre/YWJj/aria_station_recipes"))
        assertTrue(ariaAuthorialOverlayRoute("entity/aria_editorial_playlist/00000000-0000-0000-0000-000000000001/members"))
        assertFalse(ariaAuthorialOverlayRoute("genre/YWJj/tracks"))
        assertFalse(ariaAuthorialOverlayRoute("entity/musicbrainz_recording/00000000-0000-0000-0000-000000000001/members"))
        assertFalse(ariaAuthorialOverlayRoute("lookup/aria_editorial_playlists"))
    }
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


    @Test fun schemaTwoTypedRowsAndDeepTreeCursor(){
        val routeV2="genre/cHJvZ3Jlc3NpdmUgbWV0YWw/tracks"
        val bytes=ByteArrayOutputStream()
        fun putBlock(json:JsonObject):JsonObject {
            val raw=json.toString().toByteArray()
            val compressed=ByteArrayOutputStream().also{out->GZIPOutputStream(out).use{it.write(raw)}}.toByteArray()
            val offset=bytes.size();bytes.write(compressed)
            return buildJsonObject{put("asset",asset);put("offset",offset);put("length",compressed.size);put("raw_length",raw.size);put("sha256",hash(compressed))}
        }
        fun span(k:JsonPrimitive,ref:JsonObject)=buildJsonObject{put("first",k);put("last",k);put("ref",ref)}
        fun page(n:Int,count:Int)=span(JsonPrimitive(n),putBlock(buildJsonObject{
            put("kind","page");put("generation",generation);put("route",routeV2);put("page",n)
            put("rows",JsonArray((0 until count).map{i->buildJsonObject{
                put("identity",buildJsonObject{put("namespace","musicbrainz_recording");put("id","11111111-1111-1111-1111-"+(n*50+i+1).toString().padStart(12,'0'))})
                put("title","Track $n/$i");put("evidence","direct_recording_membership")
            }}))
        }))
        val pages=listOf(page(0,50),page(1,1))
        val node=putBlock(buildJsonObject{put("kind","index");put("tree","pages");put("generation",generation);put("children",JsonArray(pages))})
        val header=putBlock(buildJsonObject{put("kind","route");put("generation",generation);put("route",routeV2);put("rows",51);put("page_size",50);put("page_count",2);put("pages",buildJsonObject{put("first",0);put("last",1);put("ref",node)})})
        val overlayRoute="genre/cHJvZ3Jlc3NpdmUgbWV0YWw/aria_editorial_playlists"
        val overlayPage=putBlock(buildJsonObject{
            put("kind","page");put("generation",generation);put("route",overlayRoute);put("page",0)
            put("rows",JsonArray(listOf(buildJsonObject{
                put("identity",buildJsonObject{put("namespace","aria_editorial_playlist");put("id","00000000-0000-0000-0000-000000000001")});put("title","Own playlist")
            })))
        })
        val overlayHeader=putBlock(buildJsonObject{
            put("kind","route");put("generation",generation);put("route",overlayRoute);put("rows",1);put("page_size",50);put("page_count",1)
            put("pages",span(JsonPrimitive(0),overlayPage))
        })
        val packed=bytes.toByteArray()
        val root=buildJsonObject{
            put("schema",2);put("scope","github_static_typed_catalog_candidate_not_production");put("generation",generation);put("page_size",50)
            put("assets",buildJsonObject{put(asset,buildJsonObject{put("size",packed.size);put("sha256",hash(packed))})})
            put("directory",span(JsonPrimitive(routeV2),header))
            put("provenance",buildJsonObject{put("family","genre")})
        }.toString().toByteArray()
        val pair=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        val sig=Signature.getInstance("SHA256withECDSA").run{initSign(pair.private);update(root);sign()}
        val pin=AriaStaticFamilyPin(AriaPagedAssetPin(1,root.size.toLong()),hash(root),AriaPagedAssetPin(2,sig.size.toLong()),mapOf(asset to AriaPagedAssetPin(3,packed.size.toLong())))
        var calls=0;var allowed=true
        val transport=AriaPagedRangeSource{_,offset,length,_->calls++;packed.copyOfRange(offset.toInt(),offset.toInt()+length)}
        val reader=AriaPagedCatalogReader.openV2(root,sig,pair.public,generation,"genre",pin,transport){allowed}!!
        assertFalse(reader.editorialGenreV1)
        assertTrue(reader.page(overlayRoute)!!.rows.isEmpty())
        val marked=Json.parseToJsonElement(root.toString(Charsets.UTF_8)) as JsonObject
        val provenance=buildJsonObject{put("family","genre");put("genre_revision",buildJsonObject{put("editorial_policy","aria_genre_editorial_v1")})}
        val markedRoot=JsonObject(marked+("provenance" to provenance)).toString().toByteArray()
        val markedSig=Signature.getInstance("SHA256withECDSA").run{initSign(pair.private);update(markedRoot);sign()}
        val markedPin=pin.copy(root=AriaPagedAssetPin(1,markedRoot.size.toLong()),rootSha=hash(markedRoot),signature=AriaPagedAssetPin(2,markedSig.size.toLong()))
        val legacyEditorial=AriaPagedCatalogReader.openV2(markedRoot,markedSig,pair.public,generation,"genre",markedPin,transport){true}!!
        assertTrue(legacyEditorial.editorialGenreV1);assertFalse(legacyEditorial.discogsFormatV1)
        val nativeProvenance=buildJsonObject{put("family","genre");put("genre_revision",buildJsonObject{
            put("editorial_policy","aria_genre_editorial_v1");put("discogs_format_policy","discogs_native_explicit_v1")
        })}
        val nativeRoot=JsonObject(marked+("provenance" to nativeProvenance)).toString().toByteArray()
        val nativeSig=Signature.getInstance("SHA256withECDSA").run{initSign(pair.private);update(nativeRoot);sign()}
        val nativePin=pin.copy(root=AriaPagedAssetPin(1,nativeRoot.size.toLong()),rootSha=hash(nativeRoot),signature=AriaPagedAssetPin(2,nativeSig.size.toLong()))
        assertTrue(AriaPagedCatalogReader.openV2(nativeRoot,nativeSig,pair.public,generation,"genre",nativePin,transport){true}!!.discogsFormatV1)
        assertNull(AriaPagedCatalogReader.openV2(markedRoot,sig,pair.public,generation,"genre",markedPin,transport){true})
        val revision="b".repeat(64)
        val compositeProvenance=buildJsonObject{
            put("family","genre")
            put("authorial_revision",buildJsonObject{put("policy","aria-authorial-bank-v1");put("sha256",revision)
                put("base_root_sha256","c".repeat(64));put("overlay_root_sha256","d".repeat(64));put("route_count",1)})
        }
        fun openComposite(obj:JsonObject):AriaPagedCatalogReader? {
            val data=obj.toString().toByteArray()
            val signed=Signature.getInstance("SHA256withECDSA").run{initSign(pair.private);update(data);sign()}
            val p=pin.copy(root=AriaPagedAssetPin(1,data.size.toLong()),rootSha=hash(data),signature=AriaPagedAssetPin(2,signed.size.toLong()))
            return AriaPagedCatalogReader.openV2(data,signed,pair.public,generation,"genre",p,transport){allowed}
        }
        val compositeMap=marked+("provenance" to compositeProvenance)
        assertNull(openComposite(JsonObject(compositeMap)))
        val composite=openComposite(JsonObject(compositeMap+("authorial_directory" to span(JsonPrimitive(overlayRoute),overlayHeader))))!!
        assertEquals(revision,composite.authorialRevision)
        assertTrue(composite.probeV2())
        assertEquals("Own playlist",composite.page(overlayRoute)!!.rows.single()["title"]!!.jsonPrimitive.content)
        assertEquals(51,composite.page(routeV2)!!.total)
        assertNull(composite.page(routeV2,reader.page(routeV2)!!.next))
        assertTrue(reader.probeV2())
        val first=reader.page(routeV2)!!;assertEquals(50,first.rows.size);assertEquals(51,first.total)
        val second=reader.page(routeV2,first.next)!!;assertEquals(1,second.rows.size);assertNull(second.next)
        assertNull(reader.page(routeV2,AriaPagedCursor(generation,routeV2,1)))
        assertNull(reader.page(routeV2,first.next!!.copy(route="catalog/recordings")))
        assertTrue(reader.page("genre/unknown/tracks")!!.rows.isEmpty())
        assertNull(AriaPagedCatalogReader.openV2(root,sig,pair.public,generation,"catalog",pin,transport){true})
        allowed=false;val before=calls;assertNull(reader.page(routeV2));assertEquals(before,calls)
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
