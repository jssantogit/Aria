package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.LocalDate

/** Read only real Apple metadata: curator's own room types, explicit candidate
 * labels, dates and native artwork declaration. No audio, no new source grants. */
class AriaEditorialOrganizerLiveStudyTest {
    private fun gateway():AppleMusicWebEditorialGateway {
        val key=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps=setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(key,true,0))}))
        return AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission=RateLimitedProviderTransport { gate })),gate)
    }
    private fun <T> data(result:ProviderCallResult<AppleMusicWebEditorialResult<T>>):T? =
        when(val outcome=(result as? ProviderCallResult.Success)?.value?.outcome){
            is AppleMusicWebOutcome.Complete->outcome.value
            is AppleMusicWebOutcome.Partial->outcome.value
            else->null
        }
    @Test fun compareNativeEditorialAndIndependentGenreMetadata():Unit=runBlocking {
        assumeTrue(System.getenv("ARIA_EDITORIAL_LIVE_STUDY")=="1")
        val gateway=gateway(); val today=LocalDate.now()
        for(tag in listOf("k-pop","rock","metal")){
            val landing=withTimeout(180_000){data(gateway.curatedGenreLanding(tag,"br",true))}
            if(landing!=null){
                val rooms=landing.curator.rooms
                println("ARIA_AMS_EDITORIAL|genre=$tag|rooms=${rooms.size}|releaseRooms=${rooms.count(::isAppleMusicWebCuratorReleaseRoom)}|playlistRooms=${rooms.count(::isAppleMusicWebCuratorPlaylistRoom)}|rawReleaseRows=${landing.sourceRows}|admittedReleases=${landing.albums.size}|roomNames=${rooms.joinToString(" / "){it.title}}")
                val projected=projectAppleMusicWebGenreLanding(landing,"br",tag)
                println("ARIA_AMS_EDITORIAL|genre=$tag|releaseShelf=${projected.sumOf{it.items.size}}|covers=${projected.flatMap{it.items}.count{!it.thumbnailUrl.isNullOrBlank()}}")
            } else println("ARIA_AMS_EDITORIAL|genre=$tag|curatorUnavailable=true")
            for(kind in listOf(AppleMusicWebKind.ALBUM,AppleMusicWebKind.SONG,AppleMusicWebKind.ARTIST,AppleMusicWebKind.PLAYLIST)){
                val page=withTimeout(90_000){data(gateway.search(kind,tag,"br",limit=25))}
                val rows=page?.items.orEmpty()
                val exact=rows.filter{it.kind==kind&&it.storefront=="br"&&it.genreNames.any{label->appleMusicWebGenreNameMatches(label,tag)}}
                val dated=exact.count{row->row.releaseDate?.let{runCatching{LocalDate.parse(it)}.getOrNull()}?.let{!it.isAfter(today)&&!it.isBefore(today.minusDays(180))}==true}
                val covered=exact.count{!appleMusicWebArtworkUrl(it.artworkUrl).isNullOrBlank()}
                println("ARIA_AMS_SEARCH|genre=$tag|kind=$kind|nominees=${rows.size}|exactGenre=${exact.size}|recentAndExact=$dated|artworkDeclared=$covered|next=${page?.nextCursor!=null}")
                if(tag=="k-pop" && kind==AppleMusicWebKind.ALBUM){
                    assertTrue("AM search returned no exact K-pop work",exact.isNotEmpty())
                    assertTrue("AM search exact K-pop works have no cover metadata",covered>0)
                }
                if(kind==AppleMusicWebKind.PLAYLIST)println("ARIA_AMS_PLAYLIST_NOMINATIONS|genre=$tag|editorial=${rows.filter{it.playlistType=="editorial"}.take(12).joinToString(" / "){it.title+" ["+it.artistName.orEmpty()+"]"}}")
            }
        }
    }
}
