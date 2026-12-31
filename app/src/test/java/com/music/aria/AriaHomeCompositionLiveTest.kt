package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.model.*
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.Assert.*

/** Real Home metadata composition and source-bound paging, never playback. */
class AriaHomeCompositionLiveTest{
    @Test fun productionHomePublishesAndPagesActualAudioRooms():Unit=runBlocking {
        assumeTrue(System.getenv("ARIA_HOME_COMPOSITION_LIVE")=="1")
        val ams=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps=setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(ams,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(ams,true,0))}))
        val requests=java.util.concurrent.atomic.AtomicInteger()
        val native=AppleMusicWebNativeCatalogSession({gate}){owner->
            val transport=AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{owner})
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport{cap,path,args->
                requests.incrementAndGet();transport.get(cap,path,args)
            }),owner)
        }
        val session=AppleMusicWebEditorialUiSession(this,{gate},native::home,native::genre,
            readNext=native::nextEditorial,readHomeProgressive=native::homeProgressive)
        val start=System.nanoTime()
        session.loadHome()
        val first=withTimeout(240000){session.state.first{(it.home as? UiState.Success)?.data.orEmpty().isNotEmpty()}}
        val firstMs=(System.nanoTime()-start)/1_000_000
        println("ARIA_HOME_COMPOSE first_shelves=${(first.home as UiState.Success).data.size} first_ms=$firstMs loading=${first.paging[null]?.loading}")
        val finish=withTimeout(240000){session.state.first{it.home is UiState.Success&&it.paging[null]?.loading==false}}
        val initial=(finish.home as UiState.Success).data
        val paging=requireNotNull(finish.paging[null])
        val visible=amsHomeWithTrendingContinuation(initial,paging)
        val all=initial.flatMap{it.items}
        assertTrue(initial.size>=6)
        assertEquals(initial.mapNotNull{it.catalogRole}.distinct().size,initial.mapNotNull{it.catalogRole}.size)
        assertEquals(all.mapNotNull{it.browseId}.distinct().size,all.size)
        assertTrue(all.none{it.videoId!=null||amsExplicitVideoPlaylist(it)})
        assertTrue(visible.all{it.items.size<=AMS_HOME_VISIBLE_PAGE})
        for(shelf in initial){
            if(shelf.catalogRole!=CatalogShelfRole.HOME_MEMBER_ARTISTS)
                assertTrue("wrong kind in ${shelf.catalogRole}",shelf.items.all{amsHomeContinuationCardAdmitted(shelf.title,shelf.catalogRole,it)})
            else assertTrue(shelf.items.all{AppleMusicWebNativeRoute.parse(it.browseId)?.kind==AppleMusicWebKind.ARTIST})
            println("ARIA_HOME_COMPOSE role=${shelf.catalogRole} raw=${shelf.items.size} visible=${visible.singleOrNull{it.catalogRole==shelf.catalogRole}?.items?.size?:0} next=${shelf.catalogRole in paging.homeModuleRoles}")
        }
        val stations=visible.singleOrNull{it.catalogRole==CatalogShelfRole.HOME_STATIONS}
        stations?.items?.forEach{assertTrue(session.containsCard(null,it))}
        val dj=visible.singleOrNull{it.catalogRole==CatalogShelfRole.HOME_DJ_MIXES}
        if(dj!=null&&CatalogShelfRole.HOME_DJ_MIXES in paging.homeModuleRoles){
            val before=dj.items
            session.loadHomeModuleNext(CatalogShelfRole.HOME_DJ_MIXES)
            val next=withTimeout(180000){session.state.first{
                val p=it.paging[null]?:return@first false
                !p.loading&&amsHomeWithTrendingContinuation((it.home as? UiState.Success)?.data.orEmpty(),p)
                    .singleOrNull{s->s.catalogRole==CatalogShelfRole.HOME_DJ_MIXES}?.items?.size?.let{n->n>before.size}==true
            }}
            val items=amsHomeWithTrendingContinuation((next.home as UiState.Success).data,next.paging[null])
                .single{it.catalogRole==CatalogShelfRole.HOME_DJ_MIXES}.items
            assertEquals(before,items.take(before.size));assertTrue(items.size<=before.size+20)
            println("ARIA_HOME_COMPOSE dj_paging_previous=${before.size} dj_paging_visible=${items.size} stable_prefix=true")
        }
        println("ARIA_HOME_COMPOSE final_native_shelves=${initial.size} final_items=${all.size} requests=${requests.get()} first_ms=$firstMs elapsed_ms=${(System.nanoTime()-start)/1_000_000}")
    }

    /** Reuse the current signed active channel only. The new history and
     * live-format routes are not activated by this read-only test. */
    @Test fun currentSignedGenreFocusHasDirectEvidence():Unit=runBlocking {
        assumeTrue(System.getenv("ARIA_HOME_COMPOSITION_LIVE")=="1")
        val user=System.getenv("ARIA_INDEX_LIVE_USERNAME")
        val password=System.getenv("ARIA_INDEX_LIVE_PASSWORD")
        val key64=System.getenv("ARIA_INDEX_LIVE_PUBLIC_KEY")
        assumeTrue(!user.isNullOrBlank()&&!password.isNullOrBlank()&&!key64.isNullOrBlank())
        val key=requireNotNull(decodeMusicBrainzIndexTrustKey(Base64.getDecoder().decode(key64)))
        val client=AriaIndexGatewayClient(requireNotNull(ariaGatewayOrigin()),{true})
        val login=client.login(requireNotNull(user),requireNotNull(password))
        assertTrue(login is AriaGatewayLoginResult.Success)
        val token=(login as AriaGatewayLoginResult.Success).session.token
        val readers=mutableMapOf<String,AriaPagedCatalogReader>()
        val store=object:AriaStaticChannelStore{
            var saved:ByteArray?=null
            override fun read()=saved
            override fun commit(envelope:ByteArray):Boolean{saved=envelope;return true}
        }
        val channel=AriaStaticChannelUpdater(key,store).prepare(0,1,{true},{client.envelope(token)},{ch->
            ch.families.all{(family,pin)->
                val root=client.asset(token,pin.root,AriaStaticChannel.MAX_ROOT)?:return@all false
                val sig=client.asset(token,pin.signature,80)?:return@all false
                val reader=AriaPagedCatalogReader.openV2(root,sig,key,ch.generation,family,pin,client.ranges(token,pin.packs)){true}?:return@all false
                if(!reader.probeV2())return@all false
                readers[family]=reader;true
            }
        })?:error("private signed channel not admitted")
        val reader=readers.getValue("genre")
        val style=ariaHomeFocusStyle(java.time.LocalDate.now())
        val routeId=musicBrainzNativeGenreId(style.tag)?.let(channel.genreRoutes::get)
            ?:canonicalMusicBrainzGenreLabel(style.tag)?.let(channel.genreRoutes::get)
            ?:channel.genreRoutes[style.tag]?:error("Current focus route missing")
        val route="genre/$routeId/tracks"
        val page=requireNotNull(reader.page(route))
        val module=requireNotNull(appendAriaHomeFocusModule(null,route,"tracks",page))
        assertTrue(module.allowed.size>=6)
        assertTrue(module.allowed.size<=page.rows.size)
        println("ARIA_HOME_FOCUS sequence=${channel.sequence} style=${style.tag} source_rows=${page.rows.size} direct_eligible=${module.allowed.size} total_route=${page.total} history_marker=${reader.homeHistoryWindow!=null} live_marker=${reader.editorialGenreV1}")
    }
}
