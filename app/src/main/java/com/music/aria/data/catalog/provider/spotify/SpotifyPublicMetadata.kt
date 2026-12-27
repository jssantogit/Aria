package com.music.aria.data.catalog.provider.spotify

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

// Read the public entity only. This transport has no account, cookies or access to the player.
internal class PublicMetadata(private val observe: (String) -> Unit = {}) : MetadataSource {
    private companion object {
        val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(15,TimeUnit.SECONDS).build()
        val script = Regex("""<script\b[^>]*\bid\s*=\s*["']__NEXT_DATA__["'][^>]*>""", RegexOption.IGNORE_CASE)
    }
    override suspend fun read(query: Query): Obj = withContext(Dispatchers.IO) {
        val key = requireNotNull(query.key)
        require(query.op == key.kind.op && query.offset == 0 && key.kind != Kind.USER)
        val request = Request.Builder().url("https://open.spotify.com/embed/${key.kind.wire}/${key.id}").build()
        val call = client.newCall(request)
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) {
                    observe("transport=${e.javaClass.simpleName}")
                    continuation.resumeWith(Result.failure(Failure(Problem.NETWORK)))
                }
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    val result = runCatching {
                        response.use {
                            observe("http=${it.code}")
                            when (it.code) {
                                200 -> Unit
                                401,403 -> throw Failure(Problem.DENIED)
                                404 -> throw Failure(Problem.MISSING)
                                429 -> throw Failure(Problem.RATE,it.header("Retry-After")?.toLongOrNull())
                                else -> throw Failure(Problem.NETWORK)
                            }
                            val source = requireNotNull(it.body).source()
                            require(!source.request(2_097_153))
                            val html = source.readUtf8()
                            observe("entityScript=${script.containsMatchIn(html)}")
                            val begin = requireNotNull(script.find(html)).range.last + 1
                            val end = html.indexOf("</script>",begin,ignoreCase=true)
                            require(end > begin)
                            val root = Json.parseToJsonElement(html.substring(begin,end)).jsonObject
                            requireNotNull(root.child("props")?.child("pageProps")?.child("state")
                                ?.child("data")?.child("entity"))
                        }
                    }
                    result.exceptionOrNull()?.let { observe("parse=${it.javaClass.simpleName}") }
                    continuation.resumeWith(result)
                }
            })
        }
    }
}
