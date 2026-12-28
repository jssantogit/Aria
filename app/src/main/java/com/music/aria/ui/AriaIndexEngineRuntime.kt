package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Signed lookup owns the MBID. A URL relation supplies only a read hint.
 * Never make provider search wait for the static channel or identity endpoint. */
internal fun AriaIndexEngine.prefetch(scope:CoroutineScope,query:String,g:ProviderPolicyGate):Job?{
    val key=indexArtistKey(query).takeIf{it.isNotEmpty()}?:return null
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
                val hits=session.exact("name",key)?:return@withTimeoutOrNull
                if(hits.next!=null||hits.rows.size !in 1..8)return@withTimeoutOrNull
                val mb=MusicBrainzClient(admission={g})
                val page=mutableListOf<AriaIndexArtist>()
                for(row in hits.rows){
                    ensureActive()
                    if(!session.isCurrent())return@withTimeoutOrNull
                    val uid=row["identity"]?.jsonObject?.get("id")?.jsonPrimitive?.content?:return@withTimeoutOrNull
                    val name=row["name"]?.jsonPrimitive?.content?:return@withTimeoutOrNull
                    val candidate=mb.indexArtistRelations(uid,name)?:return@withTimeoutOrNull
                    if(candidate.ids.size>=2&&indexArtistKey(name)==key){
                        val artist=session.byUuid("musicbrainz_artist",uid)?:return@withTimeoutOrNull
                        if(artist["title"]?.jsonPrimitive?.content!=name)return@withTimeoutOrNull
                    }
                    page+=candidate
                }
                ensureActive()
                install(query,page,session){
                    allowed()&&session.isCurrent()
                }
            }
        }catch(c:CancellationException){throw c}catch(_:Exception){ /* Native search remains independent. */ }
    }
}

internal suspend fun MusicBrainzClient.indexArtistRelations(uid:String,name:String):AriaIndexArtist?{
    val raw=get("artist/$uid",mapOf("fmt" to "json","inc" to "url-rels"),
        ProviderCapability.IDENTITY)?:return null
    if(raw.length>2_000_000)return null
    val response=Json.parseToJsonElement(raw).jsonObject
    if(response["id"]?.jsonPrimitive?.content!=uid||response["relations"] !is JsonArray||
        response.getValue("relations").jsonArray.size>250)return null
    val urls=referenceArtistLinks(uid,raw).distinct()
    if(urls.distinctBy{it.catalog}.size!=urls.size)return null
    return AriaIndexArtist(uid,name,urls.associate{it.catalog to it.nativeId})
}
