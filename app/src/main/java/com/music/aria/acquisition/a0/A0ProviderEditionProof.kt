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
    /** Exact native MusicBrainz facts; never reconstructed from vendor titles or cached labels. */
    data class SlotFacts(val title:String,val artistCredit:String?,val durationMs:Long?)
    data class CanonicalSlot(val trackMbid:String,val recordingMbid:String,val disc:Int,val track:Int,
        val facts:SlotFacts?=null)
    data class Canonical(val releaseMbid:String,val groupMbid:String,val slots:List<CanonicalSlot>,
        val releaseTitle:String?=null)
    enum class Evidence { VERIFIED_EDITION_AND_SLOT, RECORDING_ONLY, METADATA_ONLY, CONFLICTING }
    data class Claim(val sourceKey:String,val slot:CanonicalSlot,val evidence:Evidence)
    data class Crosswalk(val key:Key,val revision:String,val releaseMbid:String,
        val groupMbid:String,val claims:List<Claim>)
    /**
     * Source-owned catalog provenance, NOT a statement about received bytes.
     * In particular a Discogs position is an edition slot, never a global
     * recording ID. Only a checked complete crosswalk may project a slot.
     */
    class CatalogSlotIdentity private constructor(
        val provider:Provider,val namespace:String,val sourceReleaseKey:String,
        val sourceSlotKey:String,val recordingMbid:String,val releaseMbid:String,
        val releaseGroupMbid:String,val trackMbid:String,val disc:Int,val track:Int,
    ) {
        val sourceRecordingKey:String? get() = when(provider) {
            Provider.ITUNES,Provider.APPLE_MUSIC -> sourceSlotKey
            Provider.DISCOGS -> null
        }

        fun matches(target:A0MusicBrainzAcquisitionCatalogReader.PreparedTrack):Boolean {
            val ids=target.intent.ids ?:return false
            return target.scopeMatchesIntent &&
                target.scope==A0MusicBrainzAcquisitionCatalogReader.Scope.EXACT_EDITION &&
                target.intent.origin==A0CanonicalAcquisitionIntent.Origin.CANONICAL_CATALOG &&
                ids.recordingMbid==recordingMbid && ids.releaseMbid==releaseMbid &&
                ids.releaseGroupMbid==releaseGroupMbid && target.trackMbid==trackMbid &&
                target.mediumNumber==disc && target.trackNumber==track
        }

        override fun toString()="CatalogSlotIdentity(redacted)"

        companion object {
            internal fun from(preview:Preview,
                target:A0MusicBrainzAcquisitionCatalogReader.PreparedTrack):CatalogSlotIdentity? {
                val slot=preview.canonical.slots.singleOrNull { it.trackMbid==target.trackMbid }
                    ?:return null
                val claim=preview.crosswalk.claims.singleOrNull { it.slot==slot }
                    ?:return null
                val source=preview.source.slots.singleOrNull { it.key==claim.sourceKey }
                    ?:return null
                if(claim.evidence!=Evidence.VERIFIED_EDITION_AND_SLOT ||
                    source.disc!=slot.disc || source.track!=slot.track)return null
                val key=preview.source.key
                return CatalogSlotIdentity(key.provider,key.namespace,key.releaseKey,source.key,
                    slot.recordingMbid,preview.canonical.releaseMbid,preview.canonical.groupMbid,
                    slot.trackMbid,slot.disc,slot.track).takeIf { it.matches(target) }
            }
        }
    }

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
                    !validNativeSource(s) ||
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
                // The generic structural contract remains available to synthetic/legacy
                // callers; native projections attach a complete set of canonical facts.
                if(c.releaseTitle==null) {
                    if(c.slots.any { it.facts!=null })return null
                } else if(!safe(c.releaseTitle) || c.slots.any { slot ->
                    val facts=slot.facts
                    facts==null || !safe(facts.title) ||
                        (facts.artistCredit!=null && !safe(facts.artistCredit)) ||
                        (facts.durationMs!=null && facts.durationMs<=0L)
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
    private fun scopedItunes(key:String,market:String,kind:String):Boolean {
        val prefix="itunes:$market:$kind:"
        if(!key.startsWith(prefix))return false
        val id=key.removePrefix(prefix)
        val number=id.toLongOrNull() ?:return false
        return number>0L && number.toString()==id
    }

    private fun validItunesSource(source:Source):Boolean {
        val market=source.key.namespace
        return Regex("^[a-z]{2}$").matches(market) &&
            scopedItunes(source.key.releaseKey,market,"album") &&
            source.slots.all { scopedItunes(it.key,market,"track") }
    }

    /** Apple Music web catalog IDs are independent from iTunes track IDs.
     * Native audio resources use album/song, never music_video or playlist.
     * The adapter accepts 1..12 digits; use the conservative canonical
     * positive form here. This validates scope, not album membership. */
    private fun validAppleMusicSource(source:Source):Boolean {
        val market=source.key.namespace
        if(!Regex("^[a-z]{2}$").matches(market))return false
        fun scoped(key:String,kind:String):Boolean {
            val prefix="apple_music_web:$market:$kind:"
            if(!key.startsWith(prefix))return false
            return Regex("^[1-9][0-9]{0,11}$").matches(key.removePrefix(prefix))
        }
        return scoped(source.key.releaseKey,"album") &&
            source.slots.all { scoped(it.key,"song") }
    }

    /** A Discogs slot is scoped to an observed Release and its literal
     * position. It is NOT a global track or Recording ID. Only the strict
     * flat numeric and disc-track native position grammars are supported.
     * Shape validation alone never establishes the direct relation or proof. */
    private fun validDiscogsSource(source:Source):Boolean {
        if(source.key.namespace!="release-position")return false
        val release=source.key.releaseKey
        if(!Regex("^discogs:release:[1-9][0-9]{0,11}$").matches(release))return false
        val prefix="$release:position:"
        val flat=Regex("^[1-9][0-9]{0,3}$")
        val multi=Regex("^[1-9][0-9]{0,3}-[1-9][0-9]{0,3}$")
        val positions=source.slots.map {
            if(!it.key.startsWith(prefix))return false
            it.key.removePrefix(prefix)
        }
        val flatOnly=positions.all(flat::matches)
        if(!flatOnly && !positions.all(multi::matches))return false
        return source.slots.zip(positions).all { (slot, position) ->
            if(flatOnly)slot.disc==1 && slot.track==position.toInt()
            else {
                val parts=position.split('-')
                slot.disc==parts[0].toInt() && slot.track==parts[1].toInt()
            }
        }
    }

    private fun validNativeSource(source:Source):Boolean = when(source.key.provider) {
        Provider.ITUNES -> validItunesSource(source)
        Provider.APPLE_MUSIC -> validAppleMusicSource(source)
        Provider.DISCOGS -> validDiscogsSource(source)
    }

    private fun <T> frozen(items:List<T>):List<T> = Collections.unmodifiableList(items.toList())
    fun evaluate(source:Source,canonical:Canonical,crosswalk:Crosswalk):Preview? =
        Preview.checked(source,canonical,crosswalk)

    /**
     * Projection of the existing iTunes edition matcher's Verified output.
     * The caller must obtain it from that matcher (not construct links from
     * arbitrary recording matches). The native Apple Music Web namespace
     * is distinct and is deliberately not accepted here.
     *
     * Source positions/collection ownership must have been established by
     * the adapter's complete album observation. The canonical graph must
     * provide Track MBIDs, not merely Recording MBIDs.
     */
    data class ItunesVerifiedLink(val scopedTrackId:String,val recordingMbid:String)
    data class ItunesVerifiedEdition(val scopedAlbumId:String,val releaseMbid:String,
        val groupMbid:String,val links:List<ItunesVerifiedLink>)

    fun fromItunesVerified(source:Source,canonical:Canonical,
        match:ItunesVerifiedEdition):Preview? {
        val market=source.key.namespace
        if(source.key.provider!=Provider.ITUNES || !Regex("^[a-z]{2}$").matches(market) ||
            source.slots.size !in 1..64 || match.links.size!=source.slots.size ||
            canonical.slots.size!=source.slots.size ||
            source.key.releaseKey!=match.scopedAlbumId ||
            match.releaseMbid!=canonical.releaseMbid || match.groupMbid!=canonical.groupMbid)
            return null
        if(!validItunesSource(source) ||
            match.links.any { !scopedItunes(it.scopedTrackId,market,"track") } ||
            match.links.map { it.scopedTrackId }.distinct().size!=match.links.size)
            return null
        // Verified matcher's links are ordered by disc/track, not a
        // title-based join. Refuse a reordered or foreign observation.
        val claims=source.slots.indices.map { i ->
            val s=source.slots[i]
            val c=canonical.slots[i]
            val link=match.links[i]
            if(link.scopedTrackId!=s.key || link.recordingMbid!=c.recordingMbid)
                return null
            Claim(s.key,c,Evidence.VERIFIED_EDITION_AND_SLOT)
        }
        return evaluate(source,canonical,Crosswalk(source.key,source.revision,
            match.releaseMbid,match.groupMbid,claims))
    }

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
