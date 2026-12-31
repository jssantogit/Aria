package com.music.aria.data.catalog.metadata

import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.util.Base64
import kotlinx.serialization.json.*

/** Signed, remotely refreshed release channel. The APK pins only schema, endpoint and public key.
 * Provider credentials never appear in a descriptor; the sequence is independent of app version. */
internal data class AriaStaticFamilyPin(
    val root: AriaPagedAssetPin, val rootSha: String, val signature: AriaPagedAssetPin,
    val packs: Map<String, AriaPagedAssetPin>
)
internal data class AriaStaticChannel(
    val sequence: Long, val generation: String, val payloadSha: String,
    val families: Map<String, AriaStaticFamilyPin>, val genreRoutes: Map<String,String>,
    val trackHints:AriaTrackHints?=null,
) {
    companion object {
        const val MAX_ENVELOPE=4*1024*1024
        const val MAX_PAYLOAD=2*1024*1024
        const val MAX_ROOT=4*1024*1024
        const val MAX_PACK=1_000_000_000L
        private val hash=Regex("[a-f0-9]{64}")
        private val pack=Regex("catalog-pack-[0-9]{5}\\.bin")
        private val route=Regex("[A-Za-z0-9_.:-]{1,200}")
        private fun JsonObject.str(k:String)=(get(k) as? JsonPrimitive)?.takeIf{it.isString}?.content
        private fun JsonObject.num(k:String)=(get(k) as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull
        private fun JsonObject.obj(k:String)=get(k) as? JsonObject
        private fun digest(b:ByteArray)=MessageDigest.getInstance("SHA-256").digest(b).joinToString(""){"%02x".format(it.toInt() and 255)}
        fun verify(envelope:ByteArray,key:PublicKey):AriaStaticChannel? {
            return try {
                if(envelope.size !in 1..MAX_ENVELOPE)return null
                val o=Json.parseToJsonElement(envelope.toString(Charsets.UTF_8)) as? JsonObject?:return null
                if(o.keys!=setOf("payload","signature"))return null
                val data=Base64.getDecoder().decode(o.str("payload")?:return null)
                val sig=Base64.getDecoder().decode(o.str("signature")?:return null)
                if(data.size !in 1..MAX_PAYLOAD||sig.size !in 1..80)return null
                if(!Signature.getInstance("SHA256withECDSA").run{initVerify(key);update(data);verify(sig)})return null
                val p=Json.parseToJsonElement(data.toString(Charsets.UTF_8)) as? JsonObject?:return null
                if(p.num("schema")!=2L||p.str("scope")!="aria_static_channel_v2")return null
                val seq=p.num("sequence")?.takeIf{it>0}?:return null
                val gen=p.str("generation")?.takeIf(hash::matches)?:return null
                val groups=p.obj("families")?:return null
                // Publication must represent all four parts of one complete serving generation.
                if(groups.keys!=setOf("catalog","genre","entities","lookup"))return null
                val ids=mutableSetOf<Long>()
                fun pin(obj:JsonObject,limit:Long):AriaPagedAssetPin? {
                    val id=obj.num("id")?.takeIf{it>0&&ids.add(it)}?:return null
                    val size=obj.num("size")?.takeIf{it in 1..limit}?:return null
                    return AriaPagedAssetPin(id,size)
                }
                val families=groups.mapValues{(_,v)->
                    val f=v as? JsonObject?:return null
                    val sha=f.str("root_sha256")?.takeIf(hash::matches)?:return null
                    val root=pin(f.obj("root")?:return null,MAX_ROOT.toLong())?:return null
                    val sigPin=pin(f.obj("signature")?:return null,80)?:return null
                    val packs=f.obj("packs")?:return null
                    if(packs.size !in 1..995)return null
                    val map=packs.mapValues{(name,e)->
                        if(!pack.matches(name))return null
                        pin(e as? JsonObject?:return null,MAX_PACK)?:return null
                    }
                    AriaStaticFamilyPin(root,sha,sigPin,map)
                }
                val routeMap=p.obj("genre_routes")?:return null
                if(routeMap.size !in 1..3000)return null
                val routes=routeMap.mapValues{(k,v)->
                    if(k.isBlank()||k.length>256)return null
                    (v as? JsonPrimitive)?.takeIf{it.isString}?.content?.takeIf(route::matches)?:return null
                }
                val hints=p["track_hints"]?.let{
                    val batch=it as? JsonObject?:return null
                    if(batch.str("generation")!=gen)return null
                    AriaTrackHints.parse(batch.toString()).also{h->if(h.observed<=0)return null}
                }
                AriaStaticChannel(seq,gen,digest(data),families,routes,hints)
            }catch(_:Exception){null}
        }
    }
}

/** Atomic store implementation must keep the prior envelope on a failed write.
 * Existing but corrupt saved state fails closed, never resetting the downgrade floor. */
internal interface AriaStaticChannelStore {
    fun read():ByteArray?
    fun commit(envelope:ByteArray):Boolean
}
internal class AriaStaticChannelUpdater(
    private val key:PublicKey, private val store:AriaStaticChannelStore,
) {
    private var revision:Long?=null
    private var nextAt=0L
    @Synchronized fun prepare(
        elapsedMillis:Long, credentialRevision:Long, authorized:()->Boolean,
        discover:()->ByteArray?, preflight:(AriaStaticChannel)->Boolean, force:Boolean=false,
        observe:(String)->Unit={},
    ):AriaStaticChannel? {
        if(elapsedMillis<0||!authorized())return null
        val saved=try{store.read()}catch(_:Exception){observe("channel_store_read_failed");return null}
        val prior=if(saved==null)null else AriaStaticChannel.verify(saved,key)?:run{observe("saved_channel_invalid");return null}
        fun keep(reason:String):AriaStaticChannel?{observe(reason);return prior?.takeIf{authorized()}}
        if(revision!=credentialRevision){revision=credentialRevision;nextAt=0}
        if(!force&&elapsedMillis<nextAt)return keep("channel_cooldown")
        // Never strand an authenticated first launch for fifteen minutes after a transient edge error.
        nextAt=elapsedMillis+if(prior==null)30_000L else 15L*60*1000
        val envelope=try{discover()}catch(_:Exception){null}
        // A screen disposed during admission is not a failed server check.
        // Let the next visible route retry immediately without consuming its cooldown.
        if(!authorized()){nextAt=0;observe("channel_admission_cancelled");return null}
        if(envelope==null)return keep("channel_fetch_failed")
        val candidate=AriaStaticChannel.verify(envelope,key)?:return keep("channel_verification_failed")
        if(prior!=null){
            if(candidate.sequence<prior.sequence)return keep("channel_rollback_rejected")
            if(candidate.sequence==prior.sequence){
                if(candidate.payloadSha==prior.payloadSha)nextAt=elapsedMillis+24L*60*60*1000
                return keep(if(candidate.payloadSha==prior.payloadSha)"channel_unchanged" else "channel_equivocation_rejected")
            }
        }
        if(candidate.trackHints!=null && candidate.trackHints.observed>System.currentTimeMillis()/1000L+300L)
            return keep("future_track_observation")
        if(prior?.trackHints!=null && candidate.generation==prior.generation &&
            (candidate.trackHints?.observed?:0L)<prior.trackHints.observed)
            return keep("track_observation_rollback")
        val ready=if(authorized())try{preflight(candidate)}catch(_:Exception){false}else false
        if(!authorized()){nextAt=0;observe("channel_admission_cancelled");return null}
        if(!ready)return keep("channel_preflight_failed")
        val committed=try{store.commit(envelope)}catch(_:Exception){false}
        if(!authorized()){nextAt=0;observe("channel_admission_cancelled");return null}
        if(!committed)return keep("channel_commit_failed")
        nextAt=elapsedMillis+24L*60*60*1000
        return candidate.takeIf{authorized()}
    }
}
