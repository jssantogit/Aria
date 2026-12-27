package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.LocalDate

/** Verify unused curator room metadata from the same three live markets.
 * No clips, previews, streams, user library, or account payloads are fetched. */
class AriaUnusedAmsEditorialLiveStudyTest {
    private fun <T> data(result:ProviderCallResult<AppleMusicWebEditorialResult<T>>):T? =
        when(val outcome=(result as? ProviderCallResult.Success)?.value?.outcome){
            is AppleMusicWebOutcome.Complete->outcome.value
            is AppleMusicWebOutcome.Partial->outcome.value
            else->null
        }
    @Test fun auditUnmappedRooms():Unit=runBlocking {
        assumeTrue(System.getenv("ARIA_UNUSED_AMS_LIVE_STUDY")=="1")
        val key=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps=setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(key,true,0))}))
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission=RateLimitedProviderTransport { gate })),gate)
        val today=LocalDate.now()
        var observed=0
        for(tag in listOf("k-pop","rock","metal")){
            val landing=withTimeout(180000){data(gateway.curatedGenreLanding(tag,"br",true))}?:continue
            val rooms=landing.curator.rooms
            for(room in rooms){
                val title=room.title.trim().lowercase()
                val kinds=when(title){
                    "vídeos","videos","music videos" -> listOf(AppleMusicWebKind.MUSIC_VIDEO)
                    "faixas em destaque","melhores músicas novas","músicas que amamos" -> listOf(AppleMusicWebKind.SONG)
                    "em breve" -> listOf(AppleMusicWebKind.ALBUM)
                    "sucessos por ano","sucessos por década","set lists","setlists","playlists de artistas","se aprofunde mais","rock do mundo","na curadoria" -> listOf(AppleMusicWebKind.PLAYLIST)
                    "álbuns essenciais","os 100 melhores álbuns: destaques","música ao vivo" -> listOf(AppleMusicWebKind.ALBUM)
                    "artistas que amamos" -> listOf(AppleMusicWebKind.ARTIST)
                    "k-pop em áudio espacial","metal em áudio espacial","rock in spatial audio" -> listOf(AppleMusicWebKind.ALBUM,AppleMusicWebKind.PLAYLIST)
                    else -> emptyList()
                }
                for(kind in kinds){
                    val page=withTimeout(90000){data(gateway.roomContents(room,kind,limit=20))}
                    if(page==null){println("ARIA_AMS_UNUSED|genre=$tag|room=${room.title}|kind=$kind|unavailable=true");continue}
                    val rows=page.items
                    assertTrue(rows.all{it.kind==kind&&it.storefront=="br"&&!it.playable})
                    observed+=rows.size
                    val future=rows.count{it.releaseDate?.let{d->runCatching{LocalDate.parse(d)}.getOrNull()}?.isAfter(today)==true}
                    val exact=rows.count{it.genreNames.any{label->appleMusicWebGenreNameMatches(label,tag)}}
                    println("ARIA_AMS_UNUSED|genre=$tag|room=${room.title}|kind=$kind|source=${page.sourceRows}|typed=${rows.size}|exactGenre=$exact|unresolved=${page.unresolvedReferences}|artwork=${rows.count{!it.artworkUrl.isNullOrBlank()}}|storeUrl=${rows.count{!it.storeUrl.isNullOrBlank()}}|future=$future|next=${page.nextCursor!=null}|titles=${rows.take(5).joinToString(" / "){it.title}}")
                }
            }
        }
        assertTrue("No real editorial metadata observed",observed>0)
    }
}
