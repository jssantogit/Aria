package com.music.aria.data.catalog.provider.spotify

import com.music.aria.data.spotify.SpotifyLibrary
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class SpotifyDiscoveryTransportTest {
    private val id = "z".repeat(22)
    @Test fun domainAndResponseContracts() = runBlocking {
        val original = SpotifyLibrary.auth
        val login = SpotifyLibrary.Auth { SpotifyLibrary.Tokens("test",null) }
        val observed = mutableListOf<Request>()
        var status = 200
        var json = """{"data":{"trackUnion":{"uri":"spotify:track:$id","name":"Title"}}}"""
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            observed.add(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message("fixture").body(json.toResponseBody()).build()
        }.build()
        try {
            SpotifyLibrary.auth = login
            val client = Discovery(SpotifyMetadataHttp({true},login,http))
            val q = Query(Operation.TRACK,id)
            assertTrue(client.load(q) is Outcome.Ready)
            assertEquals("api-partner.spotify.com",observed.single().url.host)
            assertEquals("POST",observed.single().method)
            assertNull(observed.single().header("Cookie"))
            status = 403
            assertEquals(Outcome.Failed(Problem.DENIED),client.load(Query(Operation.CREDITS,id)))
            assertEquals("spclient.wg.spotify.com",observed.last().url.host)
            assertEquals(2,observed.size)
            status = 401
            assertEquals(Outcome.Failed(Problem.SESSION),client.load(q))
            status = 404
            assertEquals(Outcome.Failed(Problem.MISSING),client.load(q))
            status = 200
            json = """{"errors":[{"message":"bad"}]}"""
            assertEquals(Outcome.Failed(Problem.SCHEMA),client.load(q))
            SpotifyLibrary.auth = null
            assertEquals(Outcome.Failed(Problem.SESSION),client.load(q))
            assertEquals(5,observed.size)
        } finally {
            SpotifyLibrary.auth = original
            http.dispatcher.executorService.shutdown()
        }
    }
    @Test fun palette() {
        val q = Query(Operation.COLORS,"spotify:image:"+"0".repeat(40))
        val data = """{"data":{"extractedColors":[{"colorRaw":{"hex":"#000000"},"colorLight":{"hex":"#ffffff"},"colorDark":{"hex":"#121212"}}]}}"""
        assertEquals(listOf("#000000","#121212","#ffffff"),decode(q,Json.parseToJsonElement(data).jsonObject).notes)
    }
}