package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.ui.*
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import com.music.aria.data.model.ShelfItem
import java.util.Base64
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.Assert.*

/** Real private gateway admission using the actual Android catalog reader, not a JS replica.
 * The workflow injects credentials only for this test. No credential or payload is logged. */
class AriaSignedArtworkLiveTest {
    @Test fun signedEvidenceResolvesArtworkFromRealIndexAndAms():Unit=kotlinx.coroutines.runBlocking {
        val user=System.getenv("ARIA_INDEX_LIVE_USERNAME")
        val password=System.getenv("ARIA_INDEX_LIVE_PASSWORD")
        val key64=System.getenv("ARIA_INDEX_LIVE_PUBLIC_KEY")
        assumeTrue("dedicated live smoke only",!user.isNullOrBlank()&&!password.isNullOrBlank()&&!key64.isNullOrBlank())
        val origin=requireNotNull(ariaGatewayOrigin())
        val key=requireNotNull(decodeMusicBrainzIndexTrustKey(Base64.getDecoder().decode(key64)))
        val trace=mutableListOf<String>()
        val client=AriaIndexGatewayClient(origin,{true},observe={r,f->
            trace+=r+":"+f.entries.joinToString(","){it.key+"="+it.value}
        })
        val login=client.login(requireNotNull(user),requireNotNull(password))
        assertTrue("login did not succeed: "+trace.joinToString(";"),login is AriaGatewayLoginResult.Success)
        val token=(login as AriaGatewayLoginResult.Success).session.token
        val readers=mutableMapOf<String,AriaPagedCatalogReader>()
        val store=object:AriaStaticChannelStore{
            var saved:ByteArray?=null
            override fun read()=saved
            override fun commit(envelope:ByteArray):Boolean{saved=envelope;return true}
        }
        val channel=AriaStaticChannelUpdater(key,store).prepare(0,1,{true},{client.envelope(token)},{ch->
            ch.families.entries.all{(family,pin)->
                val root=client.asset(token,pin.root,AriaStaticChannel.MAX_ROOT)
                if(root==null){trace+="root_fetch:"+family;return@all false}
                val sig=client.asset(token,pin.signature,80)
                if(sig==null){trace+="signature_fetch:"+family;return@all false}
                val reader=AriaPagedCatalogReader.openV2(root,sig,key,ch.generation,family,pin,client.ranges(token,pin.packs)){true}
                if(reader==null){trace+="root_verify:"+family;return@all false}
                if(!reader.probeV2()){trace+="probe:"+family;return@all false}
                readers[family]=reader;trace+="ready:"+family;true
            }
        },observe={trace+=it})
        assertNotNull("channel admission failed: "+trace.joinToString(";"),channel)
        val active=requireNotNull(channel)
        assertEquals(setOf("catalog","entities","genre","lookup"),readers.keys)
        val index=AriaStaticMetadataSession(active.generation,readers.getValue("catalog").access(),
            readers.getValue("entities").access(),readers.getValue("lookup").access()){true}
        val reader=readers.getValue("genre")
        val ams=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps=setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(ams,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(ams,true,0))}))
        val native=AppleMusicWebNativeCatalogSession({gate}){owner->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
                admission=RateLimitedProviderTransport{owner})),owner)
        }
        var codeCount=0;var artCount=0;var editionCount=0;var editionArt=0
        for(genre in listOf("k-pop","progressive metal")){
            val prefix="genre/"+requireNotNull(active.genreRoutes[genre])+"/"
            fun cards(kind:String)=requireNotNull(reader.page(prefix+kind)).rows.mapNotNull{
                ariaPagedCatalogRow(kind,it)?.let(::ariaPagedShelfCard)
            }
            val tracks=cards("tracks").take(20)
            val evidence=tracks.mapNotNull{card->readAriaSignedArtworkEvidence(card,index)?.let{card to it}}.toMap()
            codeCount+=evidence.size
            val result=native.signedSongArtworkBatch(evidence,index::isCurrent)
            assertTrue("signed recording batch failed: "+genre,result is ProviderCallResult.Success)
            val artwork=(result as ProviderCallResult.Success).value
            assertTrue(artwork.keys.all{it in evidence})
            artCount+=artwork.size
            val albums=cards("albums").take(12)
            val editions=albums.mapNotNull{card->readAriaSignedArtworkEvidence(card,index,true)?.let{card to it}}.toMap()
            editionCount+=editions.size
            val rawTransport=AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{gate})
            val diagnostic=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport{cap,path,args->
                val raw=rawTransport.get(cap,path,args)
                if(args.containsKey("filter[upc]")){
                    val body=kotlinx.serialization.json.Json.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonObject
                    val data=body?.get("data") as? kotlinx.serialization.json.JsonArray
                    val meta=body?.get("meta") as? kotlinx.serialization.json.JsonObject
                    val filters=meta?.get("filters") as? kotlinx.serialization.json.JsonObject
                    val links=filters?.get("upc") as? kotlinx.serialization.json.JsonObject
                    println("ARIA_SIGNED_ARTWORK_UPC genre=$genre envelope_count=${data?.size} linkage_keys=${links?.size} linkage_arrays=${links?.values?.count{it is kotlinx.serialization.json.JsonArray}} has_next=${body?.containsKey("next")==true}")
                }
                raw
            }),gate)
            val canonical=editions.values.flatMap{it.barcodes}.distinct().take(8)
            if(canonical.isNotEmpty())for((width,single) in listOf(14 to false,13 to false,12 to false,8 to false,13 to true,12 to true)){
                val candidates=canonical.mapNotNull{code->
                    if(code.length!=14||code.take(14-width).any{it!='0'})null else
                        code.takeLast(width).takeIf{appleMusicWebGtin(it)==code}
                }
                val codes=if(single)candidates.take(1)else candidates
                if(codes.isEmpty())continue
                when(val response=diagnostic.filteredIdentityMetadata(AppleMusicWebKind.ALBUM,"upc",codes,"br")){
                    is ProviderCallResult.Success->{
                        val batch=(response.value.outcome as? AppleMusicWebOutcome.Complete)?.value
                        val rows=batch?.rows?.map{it.item}.orEmpty()
                        val linked=batch?.requestedLinks.orEmpty()
                        val matched=editions.values.count{proof->
                            val ids=linked.filterKeys{appleMusicWebGtin(it) in proof.barcodes}.values.flatten().toSet()
                            amsIdentityArtworkRows(proof,rows.filter{it.id in ids},AppleMusicWebKind.ALBUM).isNotEmpty()
                        }
                        println("ARIA_SIGNED_ARTWORK_UPC genre=$genre width=$width queries=${codes.size} rows=${rows.size} linked=${linked.values.flatten().distinct().size} matched=$matched truncated=${batch?.truncated}")
                    }
                    is ProviderCallResult.Failed->{
                        val status=(response.cause as? AppleMusicWebHttpException)?.status
                        println("ARIA_SIGNED_ARTWORK_UPC genre=$genre width=$width queries=${codes.size} status=${status?:response.cause.javaClass.simpleName} reason=${response.cause.message?.takeIf{it in setOf("Invalid filtered identity envelope","Missing filtered identity","Wrong filtered identity","Invalid filtered metadata","Missing requested filter linkage","Unexpected filter key","Invalid filter linkage","Conflicting equivalent GTIN linkages","Invalid filter link","Missing filtered link ID","Wrong filter link type or storefront","UPC mismatch in linked album","Duplicate filter link","Unlinked metadata returned")}?: "other"}")
                        if(status in setOf(401,403,429))error("UPC provider access stopped: "+status)
                    }
                    else->error("UPC provider access not current")
                }
            }
            // Positive-only artwork mode must salvage valid links, never accept mismatched UPC.
            val direct=native.signedAlbumArtworkBatch(editions,index::isCurrent)
            assertTrue("signed GTIN batch failed: "+genre,direct is ProviderCallResult.Success)
            val directArt=(direct as ProviderCallResult.Success).value
            var matched=directArt.size
            for((card,proof) in editions.entries.filter{it.key !in directArt}.take(6)){
                val out=native.supplementalShelfArtwork(card,proof,index::isCurrent)
                if(out is ProviderCallResult.Success&&out.value!=null)matched++
            }
            editionArt+=matched
            println("ARIA_SIGNED_ARTWORK genre=$genre tracks=${tracks.size} strong_isrc=${evidence.size} hydrated=${artwork.size} albums=${albums.size} verified_gtin=${editions.size} direct_upc=${directArt.size} album_hydrated=$matched")
        }
        assertTrue("No positive globally unique ISRC evidence from real rows",codeCount>0)
        assertTrue("No artwork resolved from signed ISRC",artCount>0)
        assertTrue("No validated edition GTIN evidence",editionCount>0)
        println("ARIA_SIGNED_ARTWORK sequence=${active.sequence} isrc=$codeCount resolved=$artCount gtin=$editionCount album_resolved=$editionArt")
    }
}
