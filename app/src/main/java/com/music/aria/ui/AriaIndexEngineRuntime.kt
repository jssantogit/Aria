package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Signed lookup owns the MBID. A URL relation supplies only a read hint.
 * Never make provider search wait for the static channel or identity endpoint. */
internal fun AriaIndexEngine.prefetch(scope:CoroutineScope,query:String,g:ProviderPolicyGate):Job?{
    val cfg=MusicBrainzIndexAndroidRuntime.current()?:return null
    if(ProviderRuntime.gateOrNull()!==g)return null
    val lease=acquireMusicBrainzIndexGenreDiscoveryLease(g)?:return null
    val ticket=g.open(ProviderCapability.IDENTITY,BuiltInProviderKeys.MUSICBRAINZ)?:return null
    fun allowed()=lease.isCurrent()&&g.accept(ticket)&&ProviderRuntime.gateOrNull()===g&&
        MusicBrainzIndexAndroidRuntime.current()===cfg
    return scope.launch(Dispatchers.IO){
        try{
            withTimeoutOrNull(30_000L){
                val session=cfg.prepareStaticMetadata(::allowed)?:return@withTimeoutOrNull
                val hits=session.exact("name",sourceNameKey(query))?:return@withTimeoutOrNull
                if(hits.next!=null)return@withTimeoutOrNull
                val row=hits.rows.singleOrNull()?:return@withTimeoutOrNull
                val uid=row["identity"]?.jsonObject?.get("id")?.jsonPrimitive?.content?:return@withTimeoutOrNull
                val artist=session.byUuid("musicbrainz_artist",uid)?:return@withTimeoutOrNull
                val name=artist["title"]?.jsonPrimitive?.content?:return@withTimeoutOrNull
                if(sourceNameKey(query)!=sourceNameKey(name)||!session.isCurrent())return@withTimeoutOrNull
                val raw=MusicBrainzClient(admission={g}).get("artist/$uid",mapOf("fmt" to "json","inc" to "url-rels"),
                    ProviderCapability.IDENTITY)?:return@withTimeoutOrNull
                val urls=referenceArtistLinks(uid,raw)
                if(urls.size<2||urls.distinctBy{it.catalog}.size!=urls.size)return@withTimeoutOrNull
                ensureActive()
                install(query,AriaIndexArtist(uid,name,urls.associate{it.catalog to it.nativeId}),session){
                    allowed()&&session.isCurrent()
                }
            }
        }catch(c:CancellationException){throw c}catch(_:Exception){ /* Native search remains independent. */ }
    }
}
