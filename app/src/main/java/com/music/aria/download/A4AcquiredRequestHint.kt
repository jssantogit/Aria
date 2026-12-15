package com.music.aria.download

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Durable pending discovery hint, not an identity assertion. A3 retains
 * only the HMAC of the canonical request. This private sidecar permits the
 * exact request and source storefront to be rediscovered after process death.
 * No peer names, search terms, audio paths, credentials or transfer authority.
 */
@Serializable
internal data class A4AcquiredRequestHint(
    val recordingMbid:String,
    val releaseMbid:String,
    val trackMbid:String,
    val groupMbid:String,
    val strictExactRelease:Boolean,
    val sourceProvider:String?=null,
    val sourceReleaseKey:String?=null,
    val sourceSlotKey:String?=null,
    val storefront:String?=null,
    val catalog:A4CatalogAcquisitionReference?=null,
) {
    fun target()=A3AcquisitionLedger.CanonicalTarget(recordingMbid,releaseMbid,
        trackMbid,groupMbid,strictExactRelease)
    fun matches(ledger:A3AcquisitionLedger,receipt:A3AcquisitionLedger.Entry):Boolean =
        runCatching { ledger.publishedCanonicalRequest(target())==receipt }.getOrDefault(false)

    fun nativeAlbumId(provider:String):String? {
        val country=storefront?.takeIf { Regex("^[a-z]{2}$").matches(it) } ?:return null
        if(provider!=sourceProvider)return null
        val prefix=when(provider) {
            "APPLE_MUSIC" -> "apple_music_web:$country:album:"
            "ITUNES" -> "itunes:$country:album:"
            else -> return null
        }
        val raw=sourceReleaseKey?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)
            ?:return null
        return raw.takeIf { Regex("^[1-9][0-9]{0,11}$").matches(it) }
    }

    fun nativeTrackId(provider:String):String? {
        if(nativeAlbumId(provider)==null)return null
        val prefix=when(provider) {
            "APPLE_MUSIC" -> "apple_music_web:$storefront:song:"
            "ITUNES" -> "itunes:$storefront:track:"
            else -> return null
        }
        return sourceSlotKey?.takeIf { it.startsWith(prefix) }
            ?.removePrefix(prefix)?.takeIf { Regex("^[1-9][0-9]{0,11}$").matches(it) }
    }

    companion object {
        fun from(entry:SoulseekBatchPlan.Entry):A4AcquiredRequestHint? {
            if(!entry.canonicalMetadataMatches())return null
            val prepared=entry.prepared ?:return null
            val ids=prepared.intent.ids ?:return null
            val source=entry.sourceIdentity
            if(source?.matches(prepared)==false)return null
            val provider=source?.provider?.name
            return A4AcquiredRequestHint(
                ids.recordingMbid ?:return null,ids.releaseMbid ?:return null,
                prepared.trackMbid,ids.releaseGroupMbid ?:return null,
                prepared.intent.strictExactRelease,provider,
                source?.sourceReleaseKey,source?.sourceSlotKey,
                source?.namespace?.takeIf { Regex("^[a-z]{2}$").matches(it) })
        }
    }
}

internal object A4AcquiredRequestHints {
    private val json=Json { ignoreUnknownKeys=false }
    private fun prefs(context:Context)=context.applicationContext.getSharedPreferences(
        "aria_acquired_request_hints_v1",Context.MODE_PRIVATE)

    /** Persist before A3 AVAILABLE, but never read as valid until A3 commits. */
    fun remember(context:Context,jobId:String,entry:SoulseekBatchPlan.Entry,
        reference:A4CatalogAcquisitionReference?=null):Boolean {
        val hint=A4AcquiredRequestHint.from(entry)?.copy(catalog=reference) ?:return false
        return prefs(context).edit().putString(jobId,json.encodeToString(A4AcquiredRequestHint.serializer(),hint)).commit()
    }

    fun read(context:Context,ledger:A3AcquisitionLedger,
        entry:A3AcquisitionLedger.Entry):A4AcquiredRequestHint? =
        runCatching {
            val raw=prefs(context).getString(entry.id,null) ?:return null
            json.decodeFromString(A4AcquiredRequestHint.serializer(),raw)
                .takeIf { it.matches(ledger,entry) }
        }.getOrNull()

    fun prune(context:Context,ledger:A3AcquisitionLedger) {
        val store=prefs(context)
        // Read the current ledger row for each stored key. A concurrent
        // admission after an earlier all() snapshot must not lose its hint.
        val obsolete=store.all.keys.filter { id ->
            val row=ledger.get(id)
            row==null || row.phase in setOf(
                A3AcquisitionLedger.Phase.CANCELLED,A3AcquisitionLedger.Phase.FAILED,
                A3AcquisitionLedger.Phase.INTERRUPTED,A3AcquisitionLedger.Phase.RECONCILE)
        }
        if(obsolete.isNotEmpty()) {
            val edit=store.edit()
            obsolete.forEach { edit.remove(it) }
            edit.commit()
        }
    }
}
