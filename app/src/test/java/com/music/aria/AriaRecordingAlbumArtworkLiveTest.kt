package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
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
        }
        assertEquals(40,count)
        println("ARIA_INHERITED_ARTWORK total_candidates=$count resolved=$resolved")
        assertTrue("No positive exact edition artwork",resolved>0)
    }
}
