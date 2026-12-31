package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.Assert.*

/** Proof for independently authenticated source occurrence candidates.
 * This is not a replacement for the signed-root reader/physical UI smoke. */
class AriaRecordingAlbumArtworkLiveTest {
    @Test fun inheritedSleeveUsesOnlyExactEditionMetadata():Unit=kotlinx.coroutines.runBlocking {
        val sample=System.getenv("ARIA_RECORDING_ALBUM_SAMPLE")
        assumeTrue("dedicated live proof",!sample.isNullOrBlank())
        val source=Json.parseToJsonElement(java.io.File(requireNotNull(sample)).readText()).jsonObject
        assertEquals("pinned_official_occurrence_artwork_sample",source["scope"]!!.jsonPrimitive.content)
        val ams=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps=setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(ams,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(ams,true,0))}))
        val native=AppleMusicWebNativeCatalogSession({gate}){owner->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
                admission=RateLimitedProviderTransport{owner})),owner)
        }
        val measureCaa=System.getenv("ARIA_RECORDING_ALBUM_CAA")=="1"
        val caaKey=BuiltInProviderKeys.COVER_ART_ARCHIVE
        val cap=ProviderCapability.RELEASE_ARTWORK
        val caaGate=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(caaKey,setOf(cap),ProviderReadiness.READY)),
            mapOf(cap to listOf(ProviderChoice(caaKey,true,0)))))
        val statuses=mutableMapOf<Int,Int>();var terminal=false
        val caaTransport=KtorCoverArtArchiveTransport()
        val guarded=PolicyGuardedCoverArtArchiveTransport(object:CoverArtArchiveTransport{
            override suspend fun get(path:String):CoverArtArchiveResponse {
                if(terminal)return CoverArtArchiveResponse(429,null)
                kotlinx.coroutines.delay(1000L)
                val response=caaTransport.get(path)
                statuses[response.status]=(statuses[response.status]?:0)+1
                if(response.status in setOf(401,403,429))terminal=true
                return response
            }
        },{caaGate})
        val archive=CoverArtArchive(guarded)
        val caaCache=mutableMapOf<String,String?>();var caaResolved=0;var combinedResolved=0
        var count=0;var resolved=0
        for((genre,rows) in source["genres"]!!.jsonObject){
            val cards=rows.jsonArray.map{ariaPagedShelfCard(requireNotNull(ariaPagedCatalogRow("tracks",it.jsonObject)))}
            assertEquals("20 unique eligible recordings per genre",20,cards.map{it.browseId}.distinct().size)
            val proofs=cards.associateWith{card->
                assertNull(readAriaEmbeddedArtworkEvidence(card))
                assertNotNull(card.recordingArtworkReleaseMbid)
                requireNotNull(readAriaEmbeddedRecordingAlbumEvidence(card))
            }
            assertTrue(proofs.values.all{it.signedStrong&&it.isrcs.isEmpty()&&it.barcodes.size==1})
            val result=native.signedAlbumArtworkBatch(proofs,{true})
            assertTrue("positive exact album batch failed: "+genre,result is ProviderCallResult.Success)
            val art=(result as ProviderCallResult.Success).value
            assertTrue(art.keys.all{it in proofs})
            count+=proofs.size;resolved+=art.size
            println("ARIA_INHERITED_ARTWORK genre=$genre candidate_recordings=${proofs.size} distinct_gtins=${proofs.values.flatMap{it.barcodes}.distinct().size} resolved=${art.size}")
            if(measureCaa){
                val missing=cards.filter{it !in art}
                for(edition in missing.mapNotNull{it.recordingArtworkReleaseMbid}.distinct()){
                    if(terminal)break
                    if(edition !in caaCache)caaCache[edition]=archive.findPublicReleaseFront(edition){!terminal}
                }
                val extra=missing.count{card->card.recordingArtworkReleaseMbid?.let(caaCache::get)?.let(::isTrustedArchiveImageUrl)==true}
                caaResolved+=extra;combinedResolved+=art.size+extra
                println("ARIA_CAA_INHERITED genre=$genre ams_resolved=${art.size} caa_additional=$extra combined=${art.size+extra} terminal=$terminal")
            }
        }
        assertEquals(40,count)
        println("ARIA_INHERITED_ARTWORK total_candidates=$count resolved=$resolved")
        if(measureCaa)println("ARIA_CAA_INHERITED total_candidates=$count ams_resolved=$resolved caa_additional=$caaResolved combined=$combinedResolved attempted_editions=${caaCache.size} statuses=$statuses terminal=$terminal")
        else assertTrue("No positive exact edition artwork",resolved>0)
    }
}
