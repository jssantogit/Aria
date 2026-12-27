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
class AriaHintComplementLiveTest {
    private fun <T> data(result:ProviderCallResult<AppleMusicWebEditorialResult<T>>):T? =
        when(val outcome=(result as? ProviderCallResult.Success)?.value?.outcome){
            is AppleMusicWebOutcome.Complete->outcome.value
            is AppleMusicWebOutcome.Partial->outcome.value
            else->null
        }

    private fun sample(url:String):ByteArray? = runCatching {
        val uri=URI(safeAppleArtwork(url) ?: return null)
        if(uri.scheme!="https" || uri.host?.endsWith(".mzstatic.com")!=true || uri.userInfo!=null)return null
        val conn=uri.toURL().openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects=false
            conn.connectTimeout=8000
            conn.readTimeout=8000
            if(conn.responseCode!=200 || !conn.contentType.orEmpty().startsWith("image/"))return null
            conn.inputStream.use { it.readNBytes(4_194_305) }.takeIf{it.size in 16..4_194_304}
        } finally { conn.disconnect() }
    }.getOrNull()

    private fun compare(a:String,b:String):String {
        val first=sample(a)?:return "not_loaded"
        val second=sample(b)?:return "not_loaded"
        if(first.contentEquals(second))return "same_bytes"
        return runCatching {
            // ImageIO belongs to the host JDK and is absent from Android's compile classpath.
            val reader=Class.forName("javax.imageio.ImageIO").getMethod("read",java.io.InputStream::class.java)
            fun rgb(bytes:ByteArray):IntArray? {
                val picture=reader.invoke(null,bytes.inputStream())?:return null
                val type=picture.javaClass
                val width=type.getMethod("getWidth").invoke(picture) as Int
                val height=type.getMethod("getHeight").invoke(picture) as Int
                val pixel=type.getMethod("getRGB",Integer.TYPE,Integer.TYPE)
                return IntArray(4096){p->pixel.invoke(picture, (2*(p%64)+1)*width/128,(2*(p/64)+1)*height/128) as Int}
            }
            val one=rgb(first)?:return "not_decoded"
            val two=rgb(second)?:return "not_decoded"
            var error=0L
            for(i in one.indices){
                val l=one[i]
                val r=two[i]
                for(shift in listOf(0,8,16)) error+=kotlin.math.abs(((l ushr shift) and 255)-((r ushr shift) and 255))
            }
            "different_bytes_mae_x100_"+(100L*error/(64*64*3))
        }.getOrDefault("not_decoded")
    }
    @Test fun complementStudy():Unit=kotlinx.coroutines.runBlocking {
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
            val different=eArt.keys.intersect(pArt.keys).filter{eArt[it]!=pArt[it]}
            for(card in different.take(3)){
                println("ARIA_DIFF genre=$label sameGtinSet="+(proofs[card]?.barcodes==embedded[card]?.barcodes)+
                    " image="+compare(eArt.getValue(card),pArt.getValue(card)))
            }
            val candidates=proofs.filterKeys{it !in embedded}
            val start=times.size
            val extra=if(candidates.isEmpty()) emptyMap() else requireNotNull(checked(native.signedAlbumArtworkBatch(candidates,index::isCurrent)))
            val hybrid=eArt+extra
            check(extra.keys.all{it in candidates} && hybrid.keys.containsAll(eArt.keys))
            println("ARIA_HYBRID genre=$label n="+cards.size+" hinted="+eArt.size+" deep="+pArt.size+
                " incomplete="+fallbackCards.size+" validFallback="+candidates.size+" recovered="+extra.size+
                " hybrid="+hybrid.size+" unseenDeep="+(pArt.keys-hybrid.keys).size+
                " extraCalls="+(times.size-start)+" msAll="+ms.values.sum()+" msMiss="+fallbackCards.sumOf{ms.getValue(it)}+
                " msRecovered="+extra.keys.sumOf{ms.getValue(it)})
        }
        check(nProof>0 && errors.get()==0 && index.isCurrent())
    }
}
