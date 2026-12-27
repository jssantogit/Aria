package com.music.aria

import com.music.aria.data.catalog.metadata.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

class AriaIndexGatewayClientTest {
    private val base="https://aria-index-gateway.fixture.workers.dev"
    private val token="aria_s1."+"A".repeat(90)+"."+"B".repeat(43)
    private val refreshToken="aria_r1."+"C".repeat(90)+"."+"D".repeat(43)
    private val now=1_800_000_000L
    private class Connection(url:URL,private val code:Int,private val bytes:ByteArray,private val fields:Map<String,String> = emptyMap()):HttpURLConnection(url){
        val headers=mutableMapOf<String,String>();val posted=ByteArrayOutputStream()
        override fun disconnect(){}
        override fun usingProxy()=false
        override fun connect(){}
        override fun getResponseCode()=code
        override fun getContentLengthLong()=bytes.size.toLong()
        override fun getInputStream()=ByteArrayInputStream(bytes)
        override fun getOutputStream()=posted
        override fun getHeaderField(name:String)=fields[name]
        override fun setRequestProperty(key:String,value:String){headers[key]=value}
        override fun getRequestProperty(key:String)=headers[key]
    }
    @Test fun loginUsesExactOriginAndNeverFollowsRedirects(){
        val seen=mutableListOf<Connection>()
        val payload="""{"token":"$token","expires_at":${now+86400},"refresh_token":"$refreshToken","refresh_expires_at":${now+365L*86400}}""".toByteArray()
        val c=AriaIndexGatewayClient(base,{true},openConnection={u->Connection(u,200,payload).also{seen+=it}},epoch={now})
        val r=c.login("owner","independent-password") as AriaGatewayLoginResult.Success
        assertEquals(token,r.session.token)
        assertEquals(refreshToken,r.session.refreshToken)
        assertTrue(r.session.validAccount(now+2*86400))
        assertFalse(r.session.valid(now+2*86400))
        assertTrue(r.session.needsRefresh(now+2*86400))
        assertFalse(r.session.validAccount(now+366L*86400))
        assertEquals("$base/v1/login",seen.single().url.toString())
        assertNull(seen.single().headers["Authorization"])
        assertTrue(seen.single().posted.toString().contains("independent-password"))
        assertFalse(seen.single().instanceFollowRedirects)
        assertFalse(validAriaGatewaySession("github_pat_"+"X".repeat(70)))
        assertNull(checkedAriaGatewayOrigin("https://aria-index-gateway.fixture.workers.dev.evil.invalid"))
        assertNull(checkedAriaGatewayOrigin(base+"/path"))
        val redir=AriaIndexGatewayClient(base,{true},openConnection={u->Connection(u,302,byteArrayOf(),mapOf("Location" to "https://evil.invalid")).also{seen+=it}},epoch={now})
        assertEquals(AriaGatewayLoginResult.Unavailable,redir.login("owner","password"))
        assertEquals(2,seen.size)
        assertTrue(c.refresh(refreshToken) is AriaGatewayLoginResult.Success)
        assertEquals("$base/v1/refresh",seen.last().url.toString())
        assertEquals("Bearer $refreshToken",seen.last().headers["Authorization"])
        assertEquals(AriaGatewayLoginResult.Unavailable,c.refresh(token))
        assertNull(c.envelope(refreshToken))
        assertEquals(3,seen.size)
    }
    @Test fun framedRangeRequiresExactIdentityOffsetSizeAndSession(){
        var code=200;var offset=0;var total=8;var stale=false;var authorized=true;var encoded="AQID";var gzip=false
        val seen=mutableListOf<Connection>()
        val c=AriaIndexGatewayClient(base,{authorized},openConnection={u->
            val raw="""{"schema":1,"id":5,"offset":$offset,"length":3,"total":$total,"data":"$encoded"}""".toByteArray()
            val wire=if(gzip)ByteArrayOutputStream().also{out->java.util.zip.GZIPOutputStream(out).use{it.write(raw)}}.toByteArray()else raw
            Connection(u,code,wire,if(gzip)mapOf("Content-Encoding" to "gzip","Content-Length" to wire.size.toString())else emptyMap()).also{seen+=it}
        },channelChanged={stale=true},pause={})
        val r=c.ranges(token,mapOf("catalog-pack-00000.bin" to AriaPagedAssetPin(5,8)))
        assertArrayEquals(byteArrayOf(1,2,3),r.read("catalog-pack-00000.bin",0,3,8))
        assertEquals("$base/v1/frame/5/0/3",seen.single().url.toString())
        assertEquals("Bearer $token",seen.single().headers["Authorization"])
        assertNull(seen.single().headers["Range"])
        assertNull(r.read("catalog-pack-00000.bin",0,3,9))
        assertNull(r.read("unknown",0,3,8))
        offset=1;assertNull(r.read("catalog-pack-00000.bin",0,3,8));offset=0
        total=9;assertNull(r.read("catalog-pack-00000.bin",0,3,8));total=8
        encoded="AAAAAA==";assertNull(r.read("catalog-pack-00000.bin",0,3,8));encoded="AQID"
        gzip=true;assertArrayEquals(byteArrayOf(1,2,3),r.read("catalog-pack-00000.bin",0,3,8));gzip=false
        code=206;assertNull(r.read("catalog-pack-00000.bin",0,3,8))
        code=410;assertNull(r.read("catalog-pack-00000.bin",0,3,8));assertTrue(stale)
        val before=seen.size;authorized=false
        assertNull(r.read("catalog-pack-00000.bin",0,3,8));assertEquals(before,seen.size)
    }
    @Test fun transientGatewayEdgeStatusRetriesButDenialAndBadRangeNeverDo(){
        var calls=0;val waits=mutableListOf<Long>()
        val c=AriaIndexGatewayClient(base,{true},openConnection={u->
            calls++
            Connection(u,if(calls==1)404 else 200,if(calls==1)byteArrayOf() else byteArrayOf(1,2,3))
        },pause={waits+=it})
        assertArrayEquals(byteArrayOf(1,2,3),c.envelope(token))
        assertEquals(2,calls);assertEquals(listOf(500L),waits)
        var denied=0;val d=AriaIndexGatewayClient(base,{true},openConnection={u->denied++;Connection(u,401,byteArrayOf())},pause={fail("denial retried")})
        assertNull(d.envelope(token));assertEquals(1,denied)
    }
    @Test fun interruptedBodyRetriesAndNeverAcceptsWrongLength(){
        var calls=0
        val c=AriaIndexGatewayClient(base,{true},openConnection={u->
            calls++
            if(calls==1)Connection(u,200,byteArrayOf(1),mapOf("Content-Length" to "3"))
            else Connection(u,200,byteArrayOf(1,2,3),mapOf("Content-Length" to "3"))
        },pause={})
        assertArrayEquals(byteArrayOf(1,2,3),c.envelope(token));assertEquals(2,calls)
    }
}
