package com.music.aria.acquisition.a0

import java.util.Collections

/**
 * Adapter-facing, read-only crosswalk contract. Evidence must originate from
 * a trusted complete provider observation; constructing these values does not
 * establish provenance. No provider requests, selection or transfer authority.
 */
internal object A0ProviderEditionProof {
    enum class Provider { ITUNES, APPLE_MUSIC, DISCOGS }
    data class Key(val provider:Provider,val namespace:String,val releaseKey:String)
    data class SourceSlot(val key:String,val disc:Int,val track:Int,val title:String?=null)
    data class Source(val key:Key,val revision:String,val complete:Boolean,val slots:List<SourceSlot>)
    data class CanonicalSlot(val trackMbid:String,val recordingMbid:String,val disc:Int,val track:Int)
    data class Canonical(val releaseMbid:String,val groupMbid:String,val slots:List<CanonicalSlot>)
    enum class Evidence { VERIFIED_EDITION_AND_SLOT, RECORDING_ONLY, METADATA_ONLY, CONFLICTING }
    data class Claim(val sourceKey:String,val slot:CanonicalSlot,val evidence:Evidence)
    data class Crosswalk(val key:Key,val revision:String,val releaseMbid:String,
        val groupMbid:String,val claims:List<Claim>)
    class Preview private constructor(internal val source:Source,internal val canonical:Canonical,
        internal val crosswalk:Crosswalk) {
        val authorizesTransfer:Boolean get()=false
        val authorizesPublication:Boolean get()=false
        override fun toString()="ProviderEditionPreview(redacted)"
        companion object {
            internal fun checked(source:Source,canonical:Canonical,crosswalk:Crosswalk):Preview? {
                if(!source.complete || source.slots.size !in 1..64 ||
                    source.slots.size!=canonical.slots.size ||
                    source.slots.size!=crosswalk.claims.size)return null
                val s=source.copy(slots=frozen(source.slots))
                val c=canonical.copy(slots=frozen(canonical.slots))
                val x=crosswalk.copy(claims=frozen(crosswalk.claims))
                if(s.key!=x.key || s.revision!=x.revision ||
                    !safe(s.key.namespace) || !safe(s.key.releaseKey) || !safe(s.revision) ||
                    c.releaseMbid!=x.releaseMbid || c.groupMbid!=x.groupMbid ||
                    !mbid.matches(c.releaseMbid) || !mbid.matches(c.groupMbid) ||
                    s.slots.size !in 1..64 || s.slots.size!=c.slots.size ||
                    s.slots.size!=x.claims.size)return null
                if(s.slots.any { !safe(it.key) ||
                        (it.title!=null && !safe(it.title)) } ||
                    s.slots.map { it.key }.distinct().size!=s.slots.size ||
                    c.slots.map { it.trackMbid }.distinct().size!=c.slots.size ||
                    c.slots.map { it.recordingMbid }.distinct().size!=c.slots.size ||
                    c.slots.any { !mbid.matches(it.trackMbid) || !mbid.matches(it.recordingMbid) ||
                        it.disc<=0 || it.track<=0 } ||
                    c.slots.zipWithNext().any { (a,b) ->
                        b.disc<a.disc || (b.disc==a.disc && b.track<=a.track)
                    })return null
                for(i in s.slots.indices) {
                    val a=s.slots[i]
                    val b=c.slots[i]
                    val claim=x.claims[i]
                    if(claim.evidence!=Evidence.VERIFIED_EDITION_AND_SLOT ||
                        claim.sourceKey!=a.key || claim.slot!=b ||
                        a.disc!=b.disc || a.track!=b.track)return null
                }
                return Preview(s,c,x)
            }
        }
    }
    private val mbid=Regex("^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$")
    private fun safe(value:String)=value.isNotBlank() && value.length<=180 &&
        value==value.trim() && value.none {
            it.isISOControl() || Character.getType(it)==Character.FORMAT.toInt()
        }
    private fun <T> frozen(items:List<T>):List<T> = Collections.unmodifiableList(items.toList())
    fun evaluate(source:Source,canonical:Canonical,crosswalk:Crosswalk):Preview? =
        Preview.checked(source,canonical,crosswalk)

    /** One-way revocation at explicit source observation checkpoints. */
    class Retained(private val original:Preview) {
        private var revoked=false
        @Synchronized fun revalidate(source:Source,canonical:Canonical,crosswalk:Crosswalk,
            current:Boolean):Boolean {
            if(revoked || !current) { revoked=true;return false }
            val fresh=evaluate(source,canonical,crosswalk)
            if(fresh==null || fresh.source!=original.source ||
                fresh.canonical!=original.canonical || fresh.crosswalk!=original.crosswalk) {
                revoked=true
                return false
            }
            return true
        }
    }
}
