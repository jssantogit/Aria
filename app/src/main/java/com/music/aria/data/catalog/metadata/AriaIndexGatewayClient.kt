package com.music.aria.data.catalog.metadata

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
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
            path=="/v1/channel"->"channel";range!=null->"block";else->"small_asset" }
        val attempts=if(method=="GET")3 else 1
        repeat(attempts){attempt->
            if(!allowed()||nano()-start !in 0L..45_000_000_000L)return null
            val reply=requestOnce(path,method,token,payload,cap,exactLength,range,contentRange,start)
            if(reply?.bytes!=null)return reply
            val status=reply?.status
            observe("gateway_response",mapOf("requestKind" to kind,"httpStatus" to (status?.toString()?:"none"),"attempt" to (attempt+1).toString()))
            // Retry only temporary transport/edge responses; never retry declined credentials,
            // invalid byte contracts, channel changes, or POST login/refresh.
            if(status !in setOf(404,502,503,504)||attempt+1==attempts)return reply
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
            if(conn.getHeaderField("Content-Encoding")?.let{!it.equals("identity",true)}==true)return null
            if(contentRange!=null&&conn.getHeaderField("Content-Range")!=contentRange)return null
            val declared=conn.contentLengthLong
            if(declared>cap||declared==0L||(declared>=0&&exactLength!=null&&declared!=exactLength.toLong()))return null
            val out=ByteArrayOutputStream(minOf(cap,8192))
            conn.inputStream.use{input->
                val buffer=ByteArray(8192)
                while(active()){
                    val n=input.read(buffer)
                    if(n<0)return out.toByteArray().takeIf{active()&&it.isNotEmpty()&&(exactLength==null||it.size==exactLength)&&(declared<0||declared==it.size.toLong())}?.let{Reply(code,it)}
                    if(n==0||n>cap-out.size())return null
                    out.write(buffer,0,n)
                }
            }
            return null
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
    fun asset(token:String,pin:AriaPagedAssetPin,cap:Int):ByteArray?{
        if(pin.id<=0||pin.size !in 1..cap.toLong())return null
        return request("/v1/assets/${pin.id}","GET",token,null,pin.size.toInt(),exactLength=pin.size.toInt())?.bytes
    }
    fun ranges(token:String,assets:Map<String,AriaPagedAssetPin>):AriaPagedRangeSource=object:AriaPagedRangeSource{
        override fun read(asset:String,offset:Long,length:Int,total:Long):ByteArray?{
            if(!AriaPagedCatalogReader.PACK.matches(asset)||length !in 1..AriaPagedCatalogReader.MAX_COMPRESSED||
                total !in 1..AriaStaticChannel.MAX_PACK||offset<0||offset>total-length)return null
            val pin=assets[asset]?.takeIf{it.id>0&&it.size==total}?:return null
            val end=offset+length-1
            return request("/v1/assets/${pin.id}","GET",token,null,length,exactLength=length,
                range="bytes=$offset-$end",contentRange="bytes $offset-$end/$total")?.bytes
        }
    }
}
