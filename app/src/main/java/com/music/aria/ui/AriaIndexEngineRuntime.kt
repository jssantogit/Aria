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
                if(hits.next!=null||hits.rows.size !in 1..8)return@withTimeoutOrNull
                val mb=MusicBrainzClient(admission={g})
                val page=mutableListOf<AriaIndexArtist>()
                for(row in hits.rows){
                    ensureActive()
                    if(!session.isCurrent())return@withTimeoutOrNull
                    val uid=row["identity"]?.jsonObject?.get("id")?.jsonPrimitive?.content?:return@withTimeoutOrNull
                    val name=row["name"]?.jsonPrimitive?.content?:return@withTimeoutOrNull
                    val raw=mb.get("artist/$uid",mapOf("fmt" to "json","inc" to "url-rels"),
                        ProviderCapability.IDENTITY)?:return@withTimeoutOrNull
                    val response=Json.parseToJsonElement(raw).jsonObject
                    if(response["id"]?.jsonPrimitive?.content!=uid||response["relations"] !is JsonArray||
                        response.getValue("relations").jsonArray.size>250)return@withTimeoutOrNull
                    val urls=referenceArtistLinks(uid,raw).distinct()
                    if(urls.distinctBy{it.catalog}.size!=urls.size)return@withTimeoutOrNull
                    if(urls.size>=2&&sourceNameKey(name)==sourceNameKey(query)){
                        val artist=session.byUuid("musicbrainz_artist",uid)?:return@withTimeoutOrNull
                        if(artist["title"]?.jsonPrimitive?.content!=name)return@withTimeoutOrNull
                    }
                    page+=AriaIndexArtist(uid,name,urls.associate{it.catalog to it.nativeId})
                }
                ensureActive()
                install(query,page,session){
                    allowed()&&session.isCurrent()
                }
            }
        }catch(c:CancellationException){throw c}catch(_:Exception){ /* Native search remains independent. */ }
    }
}
