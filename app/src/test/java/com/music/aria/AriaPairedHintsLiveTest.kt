package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.ui.*
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import com.music.aria.data.model.ShelfItem
import java.util.Base64
import java.time.LocalDate
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.Assert.*

/** Real private gateway admission using the actual Android catalog reader, not a JS replica.
 * The workflow injects credentials only for this test. No credential or payload is logged. */
class AriaPairedHintsLiveTest {
    private fun <T> data(result:ProviderCallResult<AppleMusicWebEditorialResult<T>>):T? =
        when(val outcome=(result as? ProviderCallResult.Success)?.value?.outcome){
            is AppleMusicWebOutcome.Complete->outcome.value
            is AppleMusicWebOutcome.Partial->outcome.value
            else->null
        }

    private fun image(url:String):Boolean=runCatching {
        val uri=URI(safeAppleArtwork(url) ?: return false)
        val host=uri.host ?: return false
        if(uri.scheme!="https" || !host.endsWith(".mzstatic.com") || uri.userInfo!=null)return false
        val conn=uri.toURL().openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects=false
            conn.connectTimeout=6000
            conn.readTimeout=6000
            conn.responseCode==200 && conn.contentType.orEmpty().startsWith("image/") &&
                conn.inputStream.use { it.readNBytes(16).size==16 }
        } finally { conn.disconnect() }
    }.getOrDefault(false)

    @Test fun pairedHintStudy():Unit=kotlinx.coroutines.runBlocking {
        val user=System.getenv("ARIA_INDEX_LIVE_USERNAME")
        val password=System.getenv("ARIA_INDEX_LIVE_PASSWORD")
        val key64=System.getenv("ARIA_INDEX_LIVE_PUBLIC_KEY")
        assumeTrue("dedicated live smoke only",System.getenv("ARIA_PROVIDER_STUDY")=="1"&&!user.isNullOrBlank()&&!password.isNullOrBlank()&&!key64.isNullOrBlank())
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
        val candidates=mutableListOf<String>()
        var staleChecked=false
        val ams=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps=setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(ams,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(ams,true,0))}))

        val input=Json.parseToJsonElement(java.io.File(requireNotNull(System.getenv("ARIA_SAMPLE"))).readText()).jsonObject
        require(input["generation"]?.jsonPrimitive?.content==active.generation)
        require(input["sequence"]?.jsonPrimitive?.long==active.sequence.toLong())
        val today=LocalDate.parse(input.getValue("as_of").jsonPrimitive.content)
        val raw=AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{gate})
        val times=java.util.Collections.synchronizedList(mutableListOf<Long>())
        val bytes=java.util.concurrent.atomic.AtomicLong()
        val errors=java.util.concurrent.atomic.AtomicInteger()
        val measured=AppleMusicWebTransport { cap,path,args ->
            val started=System.nanoTime()
            try { raw.get(cap,path,args).also { bytes.addAndGet(it.toByteArray().size.toLong()) } }
            catch(e:Exception){errors.incrementAndGet();throw e}
            finally { times.add((System.nanoTime()-started)/1000000) }
        }
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(measured),gate)
        val native=AppleMusicWebNativeCatalogSession({gate}) { gateway }
        fun recent(value:String?)=runCatching { LocalDate.parse(value) }.getOrNull()?.let {
            !it.isAfter(today)&&!it.isBefore(today.minusDays(180))
        }==true
        fun <T> checked(result:ProviderCallResult<T>):T? {
            if(result is ProviderCallResult.Failed) {
                val http=(result.cause as? AppleMusicWebHttpException)?.status
                check(http !in listOf(401,403,429)){"Stop on HTTP $http"}
            }
            check(result !is ProviderCallResult.Denied && result !is ProviderCallResult.Stale)
            return (result as? ProviderCallResult.Success)?.value
        }
        val tags=listOf("k-pop","progressive metal","technical death metal","rock","v-pop","t-pop")
        var nProof=0
        var nSearch=0
        for(tag in tags) {
            val label=tag.replace(' ','_')
            val section=input.getValue("sections").jsonObject.getValue(tag).jsonObject
            val proposed=section.getValue("proposed_preview").jsonObject.getValue("launches").jsonArray
            val parseStart=System.nanoTime()
            val cards=proposed.map { ariaPagedShelfCard(requireNotNull(ariaPagedCatalogRow("release_groups",it.jsonObject))) }
            require(cards.size in 1..20 && cards.all{recent(it.catalogReleaseDate)} && cards.distinctBy{it.browseId}.size==cards.size)
            val embedded=cards.mapNotNull { card-> readAriaEmbeddedArtworkEvidence(card)?.let{card to it} }.toMap()
            val parseUs=(System.nanoTime()-parseStart)/1000
            val fallbackCards=cards.filter{it !in embedded}
            val before=times.size
            val eStart=System.nanoTime()
            val eArt=requireNotNull(checked(native.signedAlbumArtworkBatch(embedded,index::isCurrent)))
            val eTime=(System.nanoTime()-eStart)/1000000
            val eCalls=times.size-before
            val ms=mutableMapOf<ShelfItem,Long>()
            val proofs=cards.mapNotNull { card->
                val t=System.nanoTime()
                val value=readAriaSignedArtworkEvidence(card,index,true)
                ms[card]=(System.nanoTime()-t)/1000000
                value?.let{card to it}
            }.toMap()
            nProof+=proofs.size
            val pStart=times.size
            // The same ordered request can reuse its live result, avoiding repeat traffic.
            val identical=embedded.entries.toList()==proofs.entries.toList()
            val pArt=if(identical)eArt else requireNotNull(checked(native.signedAlbumArtworkBatch(proofs,index::isCurrent)))
            val pCalls=if(identical)eCalls else times.size-pStart
            require(eArt.keys.all{it in embedded} && pArt.keys.all{it in proofs})
            val missing=eArt.keys.let{pArt.keys-it}
            val divergent=eArt.keys.intersect(pArt.keys).count{eArt[it]!=pArt[it]}
            val changed=proofs.keys.intersect(embedded.keys).count{proofs[it]?.barcodes!=embedded[it]?.barcodes}
            val probes=eArt.values.distinct().take(3)
            val ok=probes.count(::image)
            println("ARIA_PAIR genre=$label n="+cards.size+" embedded="+embedded.size+" deep="+proofs.size+
                " hintedOnly="+(embedded.keys-proofs.keys).size+" deepOnly="+(proofs.keys-embedded.keys).size+
                " differingCodes=$changed parseUs=$parseUs deepMs="+ms.values.sum()+
                " residualMs="+fallbackCards.sumOf{ms.getValue(it)}+" hintedArt="+eArt.size+" deepArt="+pArt.size+
                " lost="+missing.size+" gained="+(eArt.keys-pArt.keys).size+" differingArt=$divergent"+
                " directMs=$eTime hintedCalls=$eCalls deepCalls=$pCalls reused=$identical cdn=$ok probes="+probes.size)
            if(!staleChecked && embedded.isNotEmpty()){
                var current=true
                var attempts=0
                val fake=AppleMusicWebTransport { _,_,_ ->
                    attempts++
                    current=false
                    """{"data":[]}"""
                }
                val mock=AppleMusicWebNativeCatalogSession({gate}){owner->
                    AppleMusicWebEditorialGateway(AppleMusicWebCatalog(fake),owner)
                }
                check(mock.signedAlbumArtworkBatch(embedded){false} is ProviderCallResult.Stale && attempts==0)
                check(mock.signedAlbumArtworkBatch(embedded){current} is ProviderCallResult.Stale && attempts==1)
                val closed=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(ams,caps,ProviderReadiness.READY)),
                    caps.associateWith{listOf(ProviderChoice(ams,false,0))}))
                val disabled=AppleMusicWebNativeCatalogSession({closed}){owner->
                    AppleMusicWebEditorialGateway(AppleMusicWebCatalog(fake),owner)
                }
                check(disabled.signedAlbumArtworkBatch(embedded){true} is ProviderCallResult.Denied && attempts==1)
                staleChecked=true
                println("ARIA_GUARD disabledCalls=0 staleBeforeCalls=0 invalidatedDuringCalls=1 published=0")
            }
            for(market in listOf("br","us")){
                val begin=times.size
                val failed=errors.get()
                val curator=if(tag in listOf("k-pop","rock"))gateway.curatedGenreLanding(tag,market,true) else null
                if(curator!=null)checked(curator)
                val landing=curator?.let{data(it)}
                val search=gateway.search(AppleMusicWebKind.ALBUM,tag,market,limit=25)
                checked(search)
                val page=data(search)
                if(page!=null)nSearch++
                val primary=landing?.albums.orEmpty().map{it.item}.filter{it.storefront==market && recent(it.releaseDate)}.distinctBy{it.id}
                val exact=page?.items.orEmpty().filter{it.kind==AppleMusicWebKind.ALBUM && it.storefront==market &&
                    it.genreNames.any{g->appleMusicWebGenreNameMatches(g,tag)} && recent(it.releaseDate)}.distinctBy{it.id}
                val merged=(primary+exact).distinctBy{it.id}
                merged.forEach{item->
                    val gtin=appleMusicWebGtin(item.upc)
                    if(gtin!=null)candidates.add(listOf(tag,market,gtin).joinToString("\t"))
                }
                val linked=merged.count{item->
                    val gtin=appleMusicWebGtin(item.upc)
                    gtin!=null && proofs.values.count{gtin in it.barcodes}==1
                }
                val roomState=when{curator==null->"not_planned";landing==null->"unavailable";else->"returned"}
                println("ARIA_MARKET genre=$label market=$market room=$roomState roomRecent="+primary.size+
                    " searchOk="+(page!=null)+" searchRecent="+exact.size+" overlap="+(primary.size+exact.size-merged.size)+
                    " union="+merged.size+" gtin="+merged.count{appleMusicWebGtin(it.upc)!=null}+" pairedGtin=$linked calls="+
                    (times.size-begin)+" errors="+(errors.get()-failed))
            }
        }
        check(staleChecked && candidates.isNotEmpty())
        java.io.File(requireNotNull(System.getenv("ARIA_CANDIDATES"))).writeText(candidates.joinToString("\n"))
        val sorted=times.sorted()
        fun percentile(p:Int)=sorted[(sorted.size*p+99)/100-1]
        check(nProof>0 && nSearch>0 && sorted.isNotEmpty() && index.isCurrent())
        println("ARIA_METRIC sequence="+active.sequence+" calls="+sorted.size+" failures="+errors.get()+
            " p50ms="+percentile(50)+" p95ms="+percentile(95)+" bodyBytes="+bytes.get())
    }
}
