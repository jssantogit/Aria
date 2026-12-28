package com.music.aria.data.catalog.provider.spotify

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class SpotifyAnonymousCatalogHttpTest{
    private val visitorFixture="synthetic-public-visitor-fixture"
    private fun html(anonymous:Boolean=true)="""<html><script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"settings":{"session":{"isAnonymous":$anonymous,"accessToken":"$visitorFixture","accessTokenExpirationTimestampMs":5000000}}}}}}</script></html>"""
    @Test fun onlyPublicCatalogOperationsAndExplicitVisitorSession()=runBlocking{
        var now=1000L;val requests=mutableListOf<Request>()
        val source=SpotifyAnonymousCatalogHttp({true},{now+=1000;now}){request->
            requests+=request
            if(request.url.host=="open.spotify.com")AnonymousCatalogResponse(200,"text/html",html())
            else AnonymousCatalogResponse(200,"application/json","""{"data":{"searchV2":{}}}""")
        }
        source.read(Query(Operation.SEARCH,"Artist"))
        source.read(Query(Operation.SEARCH,"Another",offset=20))
        assertEquals(3,requests.size)
        assertNull(requests.first().header("Authorization"))
        assertTrue(requests.all{it.header("Cookie")==null&&it.method=="GET"})
        assertEquals("Bearer $visitorFixture",requests[1].header("Authorization"))
        assertEquals("searchDesktop",requests[1].url.queryParameter("operationName"))
        assertTrue(requests[2].url.queryParameter("variables")!!.contains("\"offset\":20"))
        val rejected=runCatching{source.read(Query(Operation.CREDITS,"a".repeat(22)))}.exceptionOrNull()
        assertEquals(Problem.DENIED,(rejected as Failure).problem)
        assertEquals(3,requests.size)
    }
    @Test fun personalSessionAndServiceDenialNeverBecomePublicProof()=runBlocking{
        var now=1000L;var n=0
        val personal=SpotifyAnonymousCatalogHttp({true},{now+=1000;now}){
            n++;AnonymousCatalogResponse(200,"text/html",html(false))}
        assertEquals(Problem.DENIED,(runCatching{personal.read(Query(Operation.SEARCH,"Artist"))}.exceptionOrNull() as Failure).problem)
        assertEquals(1,n)
        var allowed=true;n=0
        val denied=SpotifyAnonymousCatalogHttp({allowed},{now+=1000;now}){request->
            n++;if(request.url.host=="open.spotify.com")AnonymousCatalogResponse(200,"text/html",html())
            else AnonymousCatalogResponse(403,"application/json","")
        }
        repeat(2){assertEquals(Problem.DENIED,(runCatching{denied.read(Query(Operation.SEARCH,"Artist"))}.exceptionOrNull() as Failure).problem)}
        assertEquals(2,n)
        allowed=false
        assertEquals(Problem.DENIED,(runCatching{denied.read(Query(Operation.SEARCH,"Artist"))}.exceptionOrNull() as Failure).problem)
        assertEquals(2,n)
    }
}
