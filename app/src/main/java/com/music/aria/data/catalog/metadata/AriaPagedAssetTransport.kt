package com.music.aria.data.catalog.metadata

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Only exact partial responses from the private release asset/CDN are
 * accepted. Never forward the repository credential on the redirect. */
internal class AriaPagedAssetTransport(
    private val token:String,private val isAuthorized:()->Boolean,
    private val assetIds:Map<String,Long>,
    private val openConnection:(URL)->HttpURLConnection={it.openConnection() as HttpURLConnection},
    private val nanoClock:()->Long=System::nanoTime,
    private val maxPackBytes:Long=AriaPagedCatalogReader.MAX_PACK.toLong(),
):AriaPagedRangeSource{
    override fun read(asset:String,offset:Long,length:Int,total:Long):ByteArray?{
        if(!isAuthorized()||!isValidAriaIndexReaderToken(token)||!AriaPagedCatalogReader.PACK.matches(asset)||
            length !in 1..AriaPagedCatalogReader.MAX_COMPRESSED||total !in 1..maxPackBytes||
            offset<0||offset>total-length)return null
        val id=assetIds[asset]?.takeIf{it>0}?:return null
        val start=nanoClock()
        fun active()=isAuthorized()&&nanoClock()-start in 0L..45_000_000_000L
        var uri=URI.create("https://api.github.com/repos/jssantogit/Aria-Index/releases/assets/$id")
        val end=offset+length-1
        for(hop in 0..3){
            if(!active()||!isAllowedAriaIndexUri(uri,hop==0))return null
            val conn=try{openConnection(uri.toURL())}catch(_:Exception){return null}
            try{
                conn.instanceFollowRedirects=false;conn.requestMethod="GET"
                conn.connectTimeout=5000;conn.readTimeout=8000
                conn.setRequestProperty("Accept","application/octet-stream")
                conn.setRequestProperty("Accept-Encoding","identity")
                conn.setRequestProperty("Range","bytes=$offset-$end")
                conn.setRequestProperty("User-Agent","Aria-Index")
                if(hop==0){
                    conn.setRequestProperty("Authorization","Bearer $token")
                    conn.setRequestProperty("X-GitHub-Api-Version","2022-11-28")
                }
                if(!active())return null
                when(conn.responseCode){
                    206->{
                        if(conn.getHeaderField("Content-Range")!="bytes $offset-$end/$total"||
                            (conn.contentLengthLong>=0&&conn.contentLengthLong!=length.toLong())||
                            conn.getHeaderField("Content-Encoding")?.let{!it.equals("identity",true)}==true)return null
                        val out=ByteArrayOutputStream(minOf(length,8192))
                        conn.inputStream.use{input->
                            val buffer=ByteArray(8192)
                            while(active()){
                                val n=input.read(buffer)
                                if(n<0)return out.toByteArray().takeIf{active()&&it.size==length}
                                if(n==0||n>length-out.size())return null
                                out.write(buffer,0,n)
                            }
                        }
                        return null
                    }
                    301,302,303,307,308->uri=URI.create(conn.getHeaderField("Location")?:return null)
                    // Reject HTTP 200; never download an entire pack as fallback.
                    else->return null
                }
            }catch(_:Exception){return null}finally{conn.disconnect()}
        }
        return null
    }
}
