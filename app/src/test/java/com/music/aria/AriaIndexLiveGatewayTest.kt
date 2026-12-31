package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.ui.AriaPagedGenreModule
import com.music.aria.ui.appendAriaPagedModule
import com.music.aria.ui.ariaPagedGenreShelves
import java.util.Base64
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.Assert.*

/** Real private gateway admission using the actual Android catalog reader, not a JS replica.
 * The workflow injects credentials only for this test. No credential or payload is logged. */
class AriaIndexLiveGatewayTest {
    @Test fun authenticatedSignedGenerationAllFamiliesAndGenrePages(){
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
        val reader=requireNotNull(readers["genre"])
        for(genre in listOf("k-pop","progressive metal")){
            val segment=requireNotNull(active.genreRoutes[genre])
            val modules=mutableListOf<AriaPagedGenreModule>()
            for(kind in listOf("artists","albums","singles_eps","tracks")){
                val route="genre/$segment/$kind"
                val first=reader.page(route)
                assertNotNull("$genre/$kind first: "+trace.joinToString(";"),first)
                val page=requireNotNull(first)
                assertTrue("$genre/$kind too few rows",page.total>20&&page.rows.size==50)
                val second=reader.page(route,page.next)
                assertNotNull("$genre/$kind second: "+trace.joinToString(";"),second)
                assertTrue("$genre/$kind repeated",page.rows!=requireNotNull(second).rows)
                val module=appendAriaPagedModule(null,route,kind,page)
                assertNotNull("$genre/$kind UI conversion",module)
                val combined=appendAriaPagedModule(requireNotNull(module),route,kind,requireNotNull(second))
                assertNotNull("$genre/$kind UI continuation",combined)
                modules+=requireNotNull(combined)
                println("ARIA_ANDROID_LIVE_PAGE genre=$genre section=$kind total=${page.total}")
            }
            val shelves=ariaPagedGenreShelves(emptyList(),modules)
            for(title in listOf("Artistas","Álbuns","Singles e EPs","Faixas")){
                val shelf=shelves.singleOrNull{it.title==title}
                assertNotNull("$genre missing visible shelf: $title",shelf)
                assertEquals("$genre $title initial visible page",20,requireNotNull(shelf).items.size)
            }
            println("ARIA_ANDROID_LIVE_UI genre=$genre shelves=${shelves.size} visible=20")
        }
        println("ARIA_ANDROID_LIVE_CHANNEL sequence=${active.sequence} families=${readers.size}")
    }
}
