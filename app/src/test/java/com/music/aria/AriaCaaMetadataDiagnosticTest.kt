package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Diagnose the previous no-response result using eight exact official
 * edition references from the already pinned source sample. JSON only. */
class AriaCaaMetadataDiagnosticTest{
    @Test fun distinguishTimeoutFromConfirmedMissingFront():Unit=runBlocking {
        val sample=System.getenv("ARIA_CAA_DIAG_SAMPLE")
        assumeTrue(!sample.isNullOrBlank())
        val source=Json.parseToJsonElement(java.io.File(requireNotNull(sample)).readText()).jsonObject
        assertEquals("pinned_official_occurrence_artwork_sample",source["scope"]!!.jsonPrimitive.content)
        val provider=BuiltInProviderKeys.COVER_ART_ARCHIVE
        val cap=ProviderCapability.RELEASE_ARTWORK
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(provider,setOf(cap),ProviderReadiness.READY)),
            mapOf(cap to listOf(ProviderChoice(provider,true,0)))))
        val ticket=requireNotNull(gate.open(cap,provider))
        var terminal=false;var attempts=0
        val statuses=mutableMapOf<Int,Int>();val failures=mutableMapOf<String,Int>()
        val delegate=KtorCoverArtArchiveTransport()
        val transport=PolicyGuardedCoverArtArchiveTransport(object:CoverArtArchiveTransport{
            override suspend fun get(path:String):CoverArtArchiveResponse {
                attempts++
                val start=System.nanoTime()
                try{
                    val response=delegate.get(path)
                    statuses[response.status]=(statuses[response.status]?:0)+1
                    if(response.status in setOf(401,403,429))terminal=true
                    println("ARIA_CAA_DIAG request_ms=${(System.nanoTime()-start)/1_000_000} status=${response.status}")
                    return response
                }catch(t:Exception){
                    val name=t.javaClass.simpleName
                    failures[name]=(failures[name]?:0)+1
                    println("ARIA_CAA_DIAG request_ms=${(System.nanoTime()-start)/1_000_000} exception=$name")
                    throw t
                }
            }
        },{gate})
        val archive=CoverArtArchive(transport,requestTimeoutMs=20_000L)
        val ids=source["genres"]!!.jsonObject.values.flatMap{rows->
            rows.jsonArray.map{ariaPagedShelfCard(requireNotNull(ariaPagedCatalogRow("tracks",it.jsonObject)))}
                .mapNotNull{it.recordingArtworkReleaseMbid}.distinct().take(4)
        }.distinct()
        var resolved=0
        for(id in ids){
            if(terminal)break
            val result=archive.findPublicReleaseFront(id){gate.accept(ticket)&&!terminal}
            if(result!=null&&isTrustedArchiveImageUrl(result))resolved++
            delay(1000)
        }
        assertTrue(attempts>0)
        println("ARIA_CAA_DIAG sample_editions=${ids.size} attempted=$attempts positive=$resolved statuses=$statuses exceptions=$failures terminal=$terminal")
    }
}
