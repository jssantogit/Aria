package com.music.aria.data.catalog.metadata

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Base64
import java.util.zip.GZIPInputStream
import kotlinx.serialization.json.*

/** Only the deployed owner gateway is configured. Its origin is public, not a credential. */
internal const val ARIA_INDEX_GATEWAY_ORIGIN = "https://aria-index-gateway.joaoprs2007.workers.dev"
internal fun checkedAriaGatewayOrigin(value:String):String? = try{
    val u=URI.create(value)
    u.takeIf{it.scheme=="https"&&it.host?.matches(Regex("aria-index-gateway\\.[a-z0-9-]+\\.workers\\.dev"))==true&&
        it.userInfo==null&&it.port==-1&&it.rawQuery==null&&it.fragment==null&&it.path.orEmpty().isEmpty()}?.toString()
}catch(_:Exception){null}
internal fun ariaGatewayOrigin()=checkedAriaGatewayOrigin(ARIA_INDEX_GATEWAY_ORIGIN)
internal fun validAriaGatewaySession(token:String)=token.length in 60..400&&
    Regex("aria_s1\\.[A-Za-z0-9_-]{1,300}\\.[A-Za-z0-9_-]{43}").matches(token)
internal fun validAriaGatewayRefreshToken(token:String)=token.length in 60..400&&
    Regex("aria_r1\\.[A-Za-z0-9_-]{1,300}\\.[A-Za-z0-9_-]{43}").matches(token)
internal class AriaGatewaySession(val token:String,val expiresAt:Long,val refreshToken:String,val refreshExpiresAt:Long){
    fun validAccount(now:Long)=validAriaGatewaySession(token)&&validAriaGatewayRefreshToken(refreshToken)&&
        refreshExpiresAt>now&&refreshExpiresAt-now<=365L*86400+60
    fun valid(now:Long)=validAccount(now)&&expiresAt>now&&expiresAt-now<=7L*86400+60
    fun needsRefresh(now:Long)=expiresAt-now<86400
}
internal sealed interface AriaGatewayLoginResult {
    class Success(val session:AriaGatewaySession):AriaGatewayLoginResult
    data object Invalid:AriaGatewayLoginResult
    data object RateLimited:AriaGatewayLoginResult
    data object Unavailable:AriaGatewayLoginResult
}

/** No GitHub PAT in this transport. All requests use an exact HTTPS origin,
 * never follow redirects, and require the same strict byte bounds as the old reader. */
internal class AriaIndexGatewayClient(
    origin:String,private val allowed:()->Boolean,
    private val openConnection:(URL)->HttpURLConnection={it.openConnection() as HttpURLConnection},
    private val epoch:()->Long={System.currentTimeMillis()/1000},
    private val nano:()->Long=System::nanoTime,
    private val channelChanged:()->Unit={},
    private val sessionRejected:()->Unit={},
    private val observe:(String,Map<String,String>)->Unit={_,_->},
    private val pause:(Long)->Unit={Thread.sleep(it)},
){
    private val base=checkedAriaGatewayOrigin(origin)
    private class Reply(val status:Int,val bytes:ByteArray?)
    private fun request(path:String,method:String,token:String?,payload:ByteArray?,cap:Int,
        exactLength:Int?=null,range:String?=null,contentRange:String?=null):Reply?{
        val start=nano()
        val kind=when { path=="/v1/login"->"login";path=="/v1/refresh"->"refresh"
            path=="/v1/channel"->"channel";path.startsWith("/v1/frame/")->"framed_asset";range!=null->"block";else->"small_asset" }
        val attempts=if(method=="GET")3 else 1
        repeat(attempts){attempt->
            if(!allowed()||nano()-start !in 0L..45_000_000_000L)return null
            val reply=requestOnce(path,method,token,payload,cap,exactLength,range,contentRange,start)
            if(reply?.bytes!=null)return reply
            val status=reply?.status
            observe("gateway_response",mapOf("requestKind" to kind,"httpStatus" to (status?.toString()?:"none"),"attempt" to (attempt+1).toString()))
            // An interrupted/truncated response is not a permanent denial. Re-read
            // only bounded authenticated GETs; no malformed bytes are ever admitted.
            if(!allowed()||(status!=null&&status !in setOf(404,502,503,504))||attempt+1==attempts)return reply
            try{pause(500L*(attempt+1))}catch(_:InterruptedException){Thread.currentThread().interrupt();return null}
        }
        return null
    }
    private fun requestOnce(path:String,method:String,token:String?,payload:ByteArray?,cap:Int,
        exactLength:Int?,range:String?,contentRange:String?,start:Long):Reply?{
        if(base==null||!allowed()||token?.let{if(path=="/v1/refresh")!validAriaGatewayRefreshToken(it)else !validAriaGatewaySession(it)}==true||cap<=0)return null
        fun active()=allowed()&&nano()-start in 0L..45_000_000_000L
        val uri=URI.create(base+path)
        if(uri.host!=URI.create(base).host||uri.rawQuery!=null)return null
        val conn=try{openConnection(uri.toURL())}catch(_:Exception){return null}
        try{
            conn.instanceFollowRedirects=false;conn.requestMethod=method;conn.connectTimeout=5000;conn.readTimeout=12000
            conn.useCaches=false
            conn.setRequestProperty("Cache-Control","no-cache, no-store")
            conn.setRequestProperty("Accept-Encoding","identity")
            conn.setRequestProperty("User-Agent","Aria-Index")
            if(token!=null)conn.setRequestProperty("Authorization","Bearer $token")
            if(range!=null)conn.setRequestProperty("Range",range)
            if(payload!=null){
                conn.doOutput=true;conn.setRequestProperty("Content-Type","application/json")
                conn.setFixedLengthStreamingMode(payload.size)
                if(!active())return null
                conn.outputStream.use{it.write(payload)}
            }
            if(!active())return null
            val code=conn.responseCode
            if(code==410){channelChanged();return Reply(code,null)}
            if(code==401&&token!=null)sessionRejected()
            if(code!=(if(range==null)200 else 206))return Reply(code,null)
            val kind=when{path.startsWith("/v1/frame/")->"framed_asset";path=="/v1/channel"->"channel";else->"other"}
            fun rejected(reason:String):Reply?{
                observe("gateway_contract_rejected",mapOf("requestKind" to kind,"httpStatus" to code.toString(),"failureKind" to reason))
                return null
            }
            val encoding=conn.getHeaderField("Content-Encoding")?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
            // All new data endpoints return a bounded JSON envelope. Decode gzip if
            // an intermediary applied it despite identity; the signed original bytes
            // inside it are still checked by the reader. The legacy raw Range
            // response remains strict and is never accepted when compressed.
            val gzip=encoding=="gzip"&&range==null
            if(encoding.isNotEmpty()&&encoding!="identity"&&!gzip)return rejected("content_encoding")
            if(contentRange!=null&&conn.getHeaderField("Content-Range")!=contentRange)return rejected("content_range")
            val declared=conn.getHeaderField("Content-Length")?.let{it.toLongOrNull()?:return rejected("content_length_header")}?:-1L
            if(declared>cap||declared==0L||declared< -1L||(!gzip&&declared>=0&&exactLength!=null&&declared!=exactLength.toLong()))return rejected("content_length_bound")
            val out=ByteArrayOutputStream(minOf(cap,8192))
            conn.inputStream.use{raw->
                val input=if(gzip)GZIPInputStream(raw) else raw
                input.use{
                    val buffer=ByteArray(8192)
                    while(active()){
                        val n=input.read(buffer)
                        if(n<0){
                            val bytes=out.toByteArray()
                            if(!active())return rejected("revoked_or_deadline")
                            if(bytes.isEmpty()||(exactLength!=null&&bytes.size!=exactLength)||(!gzip&&declared>=0&&declared!=bytes.size.toLong()))return rejected("body_length")
                            return Reply(code,bytes)
                        }
                        if(n==0||n>cap-out.size())return rejected("body_bound")
                        out.write(buffer,0,n)
                    }
                }
            }
            return rejected("revoked_or_deadline")
        }catch(_:Exception){observe("gateway_transport_exception",mapOf("requestKind" to if(range!=null)"block" else if(path=="/v1/channel")"channel" else "other"));return null}finally{conn.disconnect()}
    }
    private fun session(reply:Reply?):AriaGatewayLoginResult{
        if(reply?.status==401)return AriaGatewayLoginResult.Invalid
        if(reply?.status==429)return AriaGatewayLoginResult.RateLimited
        val bytes=reply?.bytes?:return AriaGatewayLoginResult.Unavailable
        return try{
            val o=Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject?:return AriaGatewayLoginResult.Unavailable
            val token=(o["token"] as? JsonPrimitive)?.takeIf{it.isString}?.content?:return AriaGatewayLoginResult.Unavailable
            val expires=(o["expires_at"] as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull?:return AriaGatewayLoginResult.Unavailable
            val refresh=(o["refresh_token"] as? JsonPrimitive)?.takeIf{it.isString}?.content?:return AriaGatewayLoginResult.Unavailable
            val refreshExpires=(o["refresh_expires_at"] as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull?:return AriaGatewayLoginResult.Unavailable
            val session=AriaGatewaySession(token,expires,refresh,refreshExpires)
            if(session.valid(epoch()))AriaGatewayLoginResult.Success(session)else AriaGatewayLoginResult.Unavailable
        }catch(_:Exception){AriaGatewayLoginResult.Unavailable}
    }
    fun login(username:String,password:String):AriaGatewayLoginResult{
        if(username.length !in 1..128||password.length !in 1..512||'\u0000' in username||'\u0000' in password)return AriaGatewayLoginResult.Invalid
        val payload=buildJsonObject{put("username",username);put("password",password)}.toString().toByteArray(Charsets.UTF_8)
        if(payload.size>4096)return AriaGatewayLoginResult.Invalid
        return session(request("/v1/login","POST",null,payload,4096))
    }
    fun refresh(refreshToken:String)=session(request("/v1/refresh","POST",refreshToken,byteArrayOf(),4096))
    fun envelope(token:String)=request("/v1/channel","GET",token,null,AriaStaticChannel.MAX_ENVELOPE)?.bytes
    /**
     * The gateway reads the exact whitelisted upstream bytes (range for packs)
     * and sends a bounded JSON frame. This avoids binary response header
     * quirks on mobile connections without relaxing the signed root/block checks.
     */
    private fun frame(token:String,pin:AriaPagedAssetPin,offset:Long,length:Int):ByteArray?{
        if(pin.id<=0||length !in 1..AriaStaticChannel.MAX_ROOT||offset<0||offset>pin.size-length)return null
        val encodedSize=((length.toLong()+2)/3*4).toInt()
        val reply=request("/v1/frame/${pin.id}/$offset/$length","GET",token,null,encodedSize+512)?.bytes?:return null
        fun malformed():ByteArray?{observe("gateway_frame_rejected",mapOf("requestKind" to "framed_asset"));return null}
        return try{
            val o=Json.parseToJsonElement(reply.toString(Charsets.UTF_8)) as? JsonObject?:return malformed()
            fun number(k:String)=(o[k] as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull
            if(o.keys!=setOf("schema","id","offset","length","total","data")||number("schema")!=1L||
                number("id")!=pin.id||number("offset")!=offset||number("length")!=length.toLong()||number("total")!=pin.size)return malformed()
            val encoded=(o["data"] as? JsonPrimitive)?.takeIf{it.isString}?.content?:return malformed()
            if(encoded.length!=encodedSize)return malformed()
            val bytes=Base64.getDecoder().decode(encoded)
            if(bytes.size!=length||Base64.getEncoder().encodeToString(bytes)!=encoded||!allowed())return malformed()
            bytes
        }catch(_:Exception){malformed()}
    }
    fun asset(token:String,pin:AriaPagedAssetPin,cap:Int):ByteArray?{
        if(pin.id<=0||pin.size !in 1..cap.toLong())return null
        return frame(token,pin,0,pin.size.toInt())
    }
    fun ranges(token:String,assets:Map<String,AriaPagedAssetPin>):AriaPagedRangeSource=object:AriaPagedRangeSource{
        override fun read(asset:String,offset:Long,length:Int,total:Long):ByteArray?{
            if(!AriaPagedCatalogReader.PACK.matches(asset)||length !in 1..AriaPagedCatalogReader.MAX_COMPRESSED||
                total !in 1..AriaStaticChannel.MAX_PACK||offset<0||offset>total-length)return null
            val pin=assets[asset]?.takeIf{it.id>0&&it.size==total}?:return null
            return frame(token,pin,offset,length)
        }
    }
}
