package com.music.aria.data.catalog.provider.spotify

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.*

/** Public catalog operations only, separate from Spotify's linked account.
 * Uses the visitor session issued by an explicitly public embed document.
 * No personal cookies or session credentials are read, persisted or logged.
 * A denied public request is terminal for this reader, never a login bypass. */
internal class SpotifyAnonymousCatalogHttp(
    private val allowed:(Operation)->Boolean,
    private val clock:()->Long={System.currentTimeMillis()},
    private val exchange:suspend (Request)->AnonymousCatalogResponse = ::anonymousCatalogExchange,
):MetadataSource {
    private class Visitor(val credential:String,val expiresAt:Long)
    private val mutex=Mutex()
    private val rate=Mutex()
    private var lastRequest:Long=0
    private var visitor:Visitor?=null
    @Volatile private var denied=false
    @Volatile private var cooldownUntil=0L

    private fun verify(op:Operation){
        if(op !in anonymousCatalogOperations||!allowed(op)||denied)throw Failure(Problem.DENIED)
        if(clock()<cooldownUntil)throw Failure(Problem.RATE,(cooldownUntil-clock()+999L)/1000L)
    }
    private suspend fun send(op:Operation,request:Request):AnonymousCatalogResponse{
        verify(op)
        rate.withLock{
            val wait=(lastRequest+500L-clock()).coerceAtLeast(0)
            if(wait>0)delay(wait)
            verify(op);lastRequest=clock()
        }
        val response=exchange(request)
        verify(op)
        when(response.status){
            200->Unit
            401,403->{denied=true;throw Failure(Problem.DENIED)}
            429->{
                val wait=response.retryAfter?.coerceIn(1,3600)?:60L
                cooldownUntil=clock()+wait*1000L
                throw Failure(Problem.RATE,wait)
            }
            404->throw Failure(Problem.MISSING)
            else->throw Failure(Problem.NETWORK)
        }
        return response
    }
    private suspend fun visitor(op:Operation):Visitor=mutex.withLock{
        verify(op)
        visitor?.takeIf{it.expiresAt>clock()+20_000L}?.let{return@withLock it}
        val request=Request.Builder().url("https://open.spotify.com/embed/track/4uLU6hMCjMI75M1A2tKUQC")
            .header("Accept","text/html").header("User-Agent","AriaCatalogMetadata/1.0").build()
        val body=send(op,request)
        if(!body.contentType.startsWith("text/html",true))throw Failure(Problem.SCHEMA)
        val root=extractPublicEmbedState(body.text)
        val session=root.child("settings")?.child("session")?:throw Failure(Problem.SCHEMA)
        // Explicitly anonymous, not merely a bearer found somewhere in HTML.
        if((session["isAnonymous"] as? JsonPrimitive)?.booleanOrNull!=true)throw Failure(Problem.DENIED)
        val credential=(session["accessToken"] as? JsonPrimitive)?.takeIf{it.isString}?.contentOrNull
            ?.takeIf{it.length in 16..8192&&it.none{c->c.isWhitespace()||c.isISOControl()}}?:throw Failure(Problem.SCHEMA)
        val expires=(session["accessTokenExpirationTimestampMs"] as? JsonPrimitive)?.longOrNull?:throw Failure(Problem.SCHEMA)
        if(expires !in (clock()+5_000L)..(clock()+86_400_000L))throw Failure(Problem.SCHEMA)
        verify(op)
        Visitor(credential,expires).also{visitor=it}
    }
    override suspend fun read(query:Query):Obj{
        verify(query.op)
        val public=visitor(query.op)
        val body=query.body()
        val url=HttpUrl.Builder().scheme("https").host("api-partner.spotify.com")
            .addPathSegments("pathfinder/v1/query")
            .addQueryParameter("operationName",query.op.wire)
            .addQueryParameter("variables",requireNotNull(body["variables"]).toString())
            .addQueryParameter("extensions",requireNotNull(body["extensions"]).toString()).build()
        val r=send(query.op,Request.Builder().url(url).header("Accept","application/json")
            .header("User-Agent","AriaCatalogMetadata/1.0").header("Accept-Language","pt-BR")
            .header("app-platform","WebPlayer").header("Authorization","Bearer "+public.credential).build())
        if(!r.contentType.contains("json",true))throw Failure(Problem.SCHEMA)
        val root=runCatching{Json.parseToJsonElement(r.text) as? JsonObject}.getOrNull()?:throw Failure(Problem.SCHEMA)
        verify(query.op)
        return root
    }
}
internal val anonymousCatalogOperations=setOf(Operation.SEARCH,Operation.ARTIST,Operation.ALBUM,Operation.TRACK,
    Operation.ARTIST_DISCOGRAPHY,Operation.ARTIST_RELATED,Operation.SIMILAR_ALBUMS,Operation.PLAYLIST)
internal data class AnonymousCatalogResponse(val status:Int,val contentType:String,val text:String,val retryAfter:Long?=null)
private val embedScript=Regex("""<script\b[^>]*\bid\s*=\s*["']__NEXT_DATA__["'][^>]*>""",RegexOption.IGNORE_CASE)
internal fun extractPublicEmbedState(html:String):JsonObject{
    if(html.length>2_097_152)throw Failure(Problem.SCHEMA)
    val start=embedScript.find(html)?.range?.last?.plus(1)?:throw Failure(Problem.SCHEMA)
    val end=html.indexOf("</script>",start,ignoreCase=true)
    if(end<=start)throw Failure(Problem.SCHEMA)
    val root=runCatching{Json.parseToJsonElement(html.substring(start,end)) as? JsonObject}.getOrNull()?:throw Failure(Problem.SCHEMA)
    return root.child("props")?.child("pageProps")?.child("state")?:throw Failure(Problem.SCHEMA)
}
private val anonymousHttp=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
    .retryOnConnectionFailure(false).callTimeout(15,TimeUnit.SECONDS).build()
private suspend fun anonymousCatalogExchange(request:Request):AnonymousCatalogResponse=suspendCancellableCoroutine{continuation->
    val call=anonymousHttp.newCall(request)
    continuation.invokeOnCancellation{call.cancel()}
    call.enqueue(object:Callback{
        override fun onFailure(call:Call,e:IOException){continuation.resumeWith(Result.failure(Failure(Problem.NETWORK)))}
        override fun onResponse(call:Call,response:Response){
            val result=runCatching{response.use{
                val contentType=it.header("Content-Type").orEmpty()
                val text=if(it.code==200){
                    if(!contentType.contains("json",true)&&!contentType.startsWith("text/html",true))throw Failure(Problem.SCHEMA)
                    val source=it.body?.source()?:throw Failure(Problem.SCHEMA)
                    if(source.request(2_097_153L))throw Failure(Problem.SCHEMA)
                    source.readUtf8()
                }else ""
                AnonymousCatalogResponse(it.code,contentType,text,it.header("Retry-After")?.toLongOrNull())
            }}
            continuation.resumeWith(result)
        }
    })
}
