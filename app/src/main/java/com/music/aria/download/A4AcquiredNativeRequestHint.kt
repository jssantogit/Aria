package com.music.aria.download

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString

/** Native origin sidecar. Never interpret a provider ID as a MusicBrainz ID. */
@Serializable
internal data class A4AcquiredNativeRequestHint(
    val albumKey:String,val slotKey:String,val storefront:String,
    val disc:Int,val track:Int,val isrc:String?,
    val catalog:A4CatalogAcquisitionReference,
) {
    fun target()=A3AcquisitionLedger.NativeTarget(albumKey,slotKey,disc,track)
    fun matches(ledger:A3AcquisitionLedger,entry:A3AcquisitionLedger.Entry):Boolean=
        runCatching {
            albumKey.startsWith("apple_music_web:$storefront:album:") &&
                catalog.disc==disc && catalog.track==track &&
                ledger.publishedNativeRequest(target())==entry
        }.getOrDefault(false)

    companion object {
        fun from(entry:SoulseekBatchPlan.Entry,reference:A4CatalogAcquisitionReference):
            A4AcquiredNativeRequestHint? {
            val native=entry.nativeSlot ?:return null
            if(!entry.canonicalMetadataMatches() || reference.title!=native.slot.title ||
                reference.artist!=native.slot.artist || reference.album!=native.edition.albumTitle ||
                reference.albumArtist!=native.edition.artist ||
                reference.track!=native.slot.track || reference.disc!=native.slot.disc ||
                reference.durationMs!=native.slot.durationMs)return null
            return A4AcquiredNativeRequestHint(native.edition.key,native.slot.key,native.edition.storefront,
                native.slot.disc,native.slot.track,native.slot.isrc,reference)
        }
    }
}

internal object A4AcquiredNativeRequestHints {
    private val json=Json { ignoreUnknownKeys=false }
    private fun prefs(context:Context)=context.applicationContext.getSharedPreferences(
        "aria_acquired_native_request_hints_v1",Context.MODE_PRIVATE)

    fun remember(context:Context,jobId:String,entry:SoulseekBatchPlan.Entry,
        reference:A4CatalogAcquisitionReference):Boolean {
        val hint=A4AcquiredNativeRequestHint.from(entry,reference) ?:return false
        return prefs(context).edit().putString(jobId,json.encodeToString(hint)).commit()
    }

    fun read(context:Context,ledger:A3AcquisitionLedger,entry:A3AcquisitionLedger.Entry):
        A4AcquiredNativeRequestHint? = runCatching {
            val raw=prefs(context).getString(entry.id,null) ?:return null
            json.decodeFromString(A4AcquiredNativeRequestHint.serializer(),raw)
                .takeIf { it.matches(ledger,entry) }
        }.getOrNull()

    fun prune(context:Context,ledger:A3AcquisitionLedger) {
        val store=prefs(context)
        val obsolete=store.all.keys.filter { id ->
            val row=ledger.get(id)
            row==null || row.phase in setOf(A3AcquisitionLedger.Phase.CANCELLED,
                A3AcquisitionLedger.Phase.FAILED,A3AcquisitionLedger.Phase.INTERRUPTED)
        }
        if(obsolete.isNotEmpty()) {
            val edit=store.edit()
            obsolete.forEach { edit.remove(it) }
            edit.commit()
        }
    }
}
