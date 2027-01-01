package com.music.aria.ui

import com.music.aria.data.providers.MusicFeature

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.media3.session.MediaController
import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.*
import com.music.aria.playback.*
import com.music.aria.ui.screens.catalogLibraryPlaybackGate
import com.music.aria.ui.screens.submitCanonicalBatch
import kotlinx.coroutines.*

internal fun ariaPlaylistStationEnabled()=musicAllowed(MusicFeature.STATIONS)
private fun recordingStatisticsLease(provider:ProviderPolicyGate)=ProviderReadLease.acquire(provider,
    listOf(ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.LISTENBRAINZ))
internal fun ariaRecordingStationEnabled()=ariaPlaylistStationEnabled() &&
    ProviderRuntime.gateOrNull()?.let{recordingStatisticsLease(it)?.isCurrent()}==true

internal const val ARIA_STATION_PREFIX="aria_station_recipe:"
internal sealed interface AriaStationRequest {
    data class Playlist(val handle:AriaAuthorialPlaylistHandle,val seed:com.music.aria.ui.screens.CanonicalCatalogSearchRow?=null):AriaStationRequest
    data class Recording(val seed:com.music.aria.ui.screens.CanonicalCatalogSearchRow):AriaStationRequest
    data class Genre(val segment:String,val descriptor:AriaSignedStationDescriptor):AriaStationRequest
    data class Artist(val profile:AriaSignedArtistProfile,val revision:String,val includeRelated:Boolean = !profile.stationSelfSufficient):AriaStationRequest
}
internal fun ariaSignedStationCard(d:AriaSignedStationDescriptor)=
    ShelfItem(d.title,"Estação do Aria",null,null,ARIA_STATION_PREFIX+d.id)
internal fun ariaArtistStationCard(p:AriaSignedArtistProfile)=
    ShelfItem("Estação: "+p.title,"Estação do Aria",null,null,ARIA_STATION_PREFIX+p.stationId)

internal fun artistStationOptions(p:AriaSignedArtistProfile,verifiedRelated:Boolean) = buildList {
    if(p.stationSelfSufficient)add(ShelfItem("Só "+p.title,"Discografia do artista",null,null,
        ARIA_STATION_PREFIX+p.stationId))
    if(verifiedRelated && p.stationVerifiedPool && p.recordings>0 && p.relatedSoloCandidates>0)
        add(ShelfItem(p.title+" e relacionados","Estação com outros artistas",null,null,
            ARIA_STATION_PREFIX+p.stationId+":related"))
}

@Composable internal fun rememberAriaStationAction(controller:MediaController?):
        (AriaStationRequest,()->Boolean,()->Unit)->Unit {
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    // Exact MBID links only; no provisional textual matching in a station.
    val gate=remember(context){catalogLibraryPlaybackGate(context,allowProvisional=false)}
    return { request,active,onUnavailable ->
        val explicit={musicAllowed(MusicFeature.STATIONS) && active()}
        if(explicit()){
            scope.launch {
                val source=try{
                    withContext(Dispatchers.IO){
                        val provider=ProviderRuntime.gateOrNull()?:return@withContext null
                        val discovery=acquireMusicBrainzIndexGenreDiscoveryLease(provider)?:return@withContext null
                        val editorial=canonicalMusicBrainzDetailLease(provider)?:return@withContext null
                        val cfg=MusicBrainzIndexAndroidRuntime.current()?:return@withContext null
                        fun authorized()=musicAllowed(MusicFeature.STATIONS) && ProviderRuntime.gateOrNull()===provider&&discovery.isCurrent()&&editorial.isCurrent()&&
                            MusicBrainzIndexAndroidRuntime.current()===cfg
                        suspend fun resolve(refs:List<com.music.aria.ui.screens.CatalogLibraryTrackReference>,intent:CanonicalCollectionIntent)=
                            gate.planCollection(refs,intent,requireFirst=false,shuffle=false,selectedIndex=null)?.plan
                        when(request){
                            is AriaStationRequest.Recording->{
                                val seed=request.seed
                                if(seed.kind!=com.music.aria.ui.screens.CanonicalSearchKind.RECORDING ||
                                    !com.music.aria.ui.screens.isVerifiedCatalogRecordingId(seed.musicBrainzId))return@withContext null
                                // Only public, aggregate listening statistics. Never use a personal session.
                                val stats=recordingStatisticsLease(provider)?:return@withContext null
                                fun permitted()=authorized() && stats.isCurrent()
                                val q=AriaRecordingStation.open(seed.musicBrainzId,seed.subtitle.orEmpty(),::permitted)
                                    ?:return@withContext null
                                if(!q.current())return@withContext null
                                // A different external MBID can resolve to the same local recording.
                                val seedRef=com.music.aria.ui.screens.CatalogLibraryTrackReference("musicbrainz",seed.musicBrainzId)
                                val excluded=resolve(listOf(seedRef),CanonicalCollectionIntent.PLAY_NOW)
                                    ?.selections?.map{it.recordingId}.orEmpty().toSet()
                                AriaStationPlaybackSession(q::current,q::next,q::contains){refs,intent->
                                    resolve(refs,intent)?.let{plan->
                                        val remaining=plan.selections.filterNot{it.recordingId in excluded}
                                        if(remaining.isEmpty())null else plan.copy(selections=remaining)
                                    }
                                }
                            }
                            is AriaStationRequest.Playlist->{
                                val q=AriaPlaylistStation.open(request.handle,request.seed,::authorized)?:return@withContext null
                                AriaStationPlaybackSession(q::current,q::next,q::contains,::resolve)
                            }
                            is AriaStationRequest.Genre->{
                                val owner=cfg.prepareStaticAuthorial(::authorized)?:return@withContext null
                                val expected=request.descriptor
                                val d=owner.genreStation(request.segment,expected.localLabel?:expected.title)
                                    ?.takeIf{it==expected}?:return@withContext null
                                val q=owner.stationQueue(d)?:return@withContext null
                                AriaStationPlaybackSession(q::current,q::next,q::contains,::resolve)
                            }
                            is AriaStationRequest.Artist->{
                                val owner=cfg.prepareStaticAuthorial(::authorized)?:return@withContext null
                                if(owner.generation!=request.profile.generation||owner.revision!=request.revision)return@withContext null
                                val p=owner.artistProfile(request.profile.artistId)?.takeIf{it==request.profile}?:return@withContext null
                                if(request.includeRelated){
                                    owner.artistMixedStationQueue(p,requireRelated=true)?.let{q->
                                        AriaStationPlaybackSession(q::current,q::next,q::contains,::resolve)
                                    }
                                }else owner.artistStationQueue(p)?.let{q->
                                    AriaStationPlaybackSession(q::current,q::next,q::contains,::resolve)
                                }
                            }
                        }
                    }
                }catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
                if(!explicit())return@launch
                if(source==null){onUnavailable();return@launch}
                val plan=try{withContext(Dispatchers.IO){source.prepare(AriaStationBatchMode.START)}}
                    catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
                if(!explicit())return@launch
                if(plan==null||!submitCanonicalBatch(controller,plan,source.guard(AriaStationBatchMode.START,explicit))){
                    if(explicit())onUnavailable()
                }
            }
        }
    }
}
