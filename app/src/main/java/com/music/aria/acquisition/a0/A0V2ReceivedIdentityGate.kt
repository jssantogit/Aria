package com.music.aria.acquisition.a0

/**
 * Independent shadow gate for metadata read from the staged audio itself.
 * Embedded tags are untrusted assertions, not acoustic identification.
 * Filename/folder evidence must never be substituted for missing tags.
 * Neither a compatible result nor an observed SHA authenticates a master.
 */
internal object A0V2ReceivedIdentityGate {
    enum class Status { COMPATIBLE_TAGS_UNVERIFIED, INCONCLUSIVE, REJECT }
    enum class Reason { NO_TAGS, INVALID_TAG, TITLE_MISSING, TITLE_CONFLICT,
        ARTIST_MISSING, ARTIST_CONFLICT, ALBUM_MISSING, ALBUM_CONFLICT,
        VERSION_UNCONFIRMED, EXACT_EDITION_UNPROVEN, TRACK_POSITION_MISSING,
        TRACK_POSITION_CONFLICT, DISC_POSITION_MISSING, DISC_POSITION_CONFLICT,
        POSITION_REFERENCE_MISMATCH, TRACK_TOTAL_CONFLICT, DISC_TOTAL_CONFLICT }
    class Tags(val title:String?,val artist:String?,val album:String?,
        val trackPosition:String?=null,val discPosition:String?=null) {
        override fun toString()="ReceivedTags(redacted)"
    }
    data class Assessment(val status:Status,val reasons:Set<Reason>) {
        val authorizesPublication:Boolean get()=false
        val provesRecordingIdentity:Boolean get()=false
    }
    /** Bound by the same prepared slot/reference used during selection.
     * Unknown canonical positions cannot produce a positive receipt verdict. */
    internal class PositionRequirement private constructor(
        private val boundIntent:A0CanonicalAcquisitionIntent,
        val track:Int?,val disc:Int?,val requireDisc:Boolean,
        internal val verifiedTitle:String?=null,
        internal val trackTotal:Int?=null,internal val discTotal:Int?=null) {
        fun matches(intent:A0CanonicalAcquisitionIntent):Boolean=boundIntent===intent
        companion object {
            /** Single-disc cohort alias, not an arbitrary tag synonym.
             * The caller must already have verified the complete crosswalk. */
            fun fromAlias(target:com.music.aria.download.SoulseekBatchPlan.Entry,
                edition:A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition,
                alias:A0V2VerifiedTitleAlias):PositionRequirement? {
                val slot=target.prepared ?:return null
                val position=alias.singleDiscPositionFor(target) ?:return null
                if(!alias.matchesEdition(edition) || slot.mediumNumber!=1 ||
                    slot.trackNumber!=position)return null
                val title=alias.titleFor(target) ?:return null
                return PositionRequirement(slot.intent,position,1,false,title,
                    trackTotal=edition.slots.size,discTotal=1)
            }

            fun fromReference(target:com.music.aria.download.SoulseekBatchPlan.Entry,
                siblings:List<com.music.aria.download.SoulseekBatchPlan.Entry>,
                edition:A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition?=null):PositionRequirement? {
                if(!A0V2EvidenceExtractor.requiresExplicitPosition(target,siblings))return null
                val slot=target.prepared ?:return null
                // A contiguous prefix alone never proves edition totals.
                // Require a separately reconciled full source crosswalk and
                // compare all recording identities/positions. The caller must
                // independently establish crosswalk completeness and freshness.
                val reference=listOf(target)+siblings
                val entries=reference.mapNotNull { it.prepared }
                val byDisc=entries.groupBy { it.mediumNumber }
                val discs=byDisc.keys.filterNotNull().sorted()
                val ids=slot.intent.ids
                val coherent=ids?.releaseMbid!=null && ids.releaseGroupMbid!=null &&
                    reference.all { it.canonicalMetadataMatches() } &&
                    reference.map { it.trackId }.distinct().size==reference.size &&
                    entries.map { it.intent.ids?.recordingMbid }.distinct().size==entries.size &&
                    entries.all {
                        it.intent.ids?.recordingMbid!=null &&
                            it.intent.ids?.releaseMbid==ids.releaseMbid &&
                            it.intent.ids?.releaseGroupMbid==ids.releaseGroupMbid &&
                            it.intent.requestedAlbum==slot.intent.requestedAlbum &&
                            !it.intent.strictExactRelease
                    }
                val crosswalkMatches=edition!=null && ids!=null &&
                    edition.releaseMbid.equals(ids.releaseMbid,ignoreCase=true) &&
                    edition.groupMbid.equals(ids.releaseGroupMbid,ignoreCase=true) &&
                    edition.sourceReleaseKey.isNotBlank() &&
                    edition.sourceReleaseKey.length<=180 &&
                    !edition.sourceReleaseKey.any(Char::isISOControl) &&
                    edition.slots.size in 4..64 &&
                    edition.slots.size==reference.size &&
                    edition.slots.all { it.sourceTrackKey.isNotBlank() &&
                        it.sourceTrackKey.length<=180 && !it.sourceTrackKey.any(Char::isISOControl) } &&
                    edition.slots.map { it.sourceTrackKey }.distinct().size==edition.slots.size &&
                    edition.slots.map { Triple(it.recordingMbid.lowercase(java.util.Locale.ROOT),
                        it.mediumNumber,it.trackNumber) }==
                    entries.sortedWith(compareBy({it.mediumNumber},{it.trackNumber})).map {
                        Triple(it.intent.ids?.recordingMbid?.lowercase(java.util.Locale.ROOT),
                            it.mediumNumber,it.trackNumber)
                    }
                val positioned=crosswalkMatches && coherent && entries.size==reference.size && null !in byDisc &&
                    discs==(1..discs.size).toList() &&
                    byDisc.values.all { tracks ->
                        tracks.mapNotNull { it.trackNumber }.sorted()==(1..tracks.size).toList()
                    }
                return PositionRequirement(slot.intent,slot.trackNumber?.takeIf { it>0 },
                    slot.mediumNumber?.takeIf { it>0 },
                    A0V2EvidenceExtractor.requiresExplicitDisc(target,siblings),
                    trackTotal=if(positioned)byDisc[slot.mediumNumber]?.size else null,
                    discTotal=if(positioned)discs.size else null)
            }
        }
    }
    // Accept only a bounded integer or N/total, not free-form disc labels.
    private val positionPattern=Regex("^([0-9]{1,3})(?:/([0-9]{1,3}))?$")
    private data class Position(val number:Int,val total:Int?)
    private fun number(value:String):Position? {
        val match=positionPattern.matchEntire(value.trim()) ?:return null
        val position=match.groupValues[1].toIntOrNull()?.takeIf { it>0 } ?:return null
        val total=match.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull()
        if(total!=null && total<position)return null
        return Position(position,total)
    }

    fun assess(intent:A0CanonicalAcquisitionIntent,tags:Tags?,
        position:PositionRequirement?=null):Assessment {
        if(position!=null && !position.matches(intent))
            return Assessment(Status.INCONCLUSIVE,setOf(Reason.POSITION_REFERENCE_MISMATCH))
        if(tags==null)return Assessment(Status.INCONCLUSIVE,setOf(Reason.NO_TAGS))
        val missing=linkedSetOf<Reason>()
        val conflicts=linkedSetOf<Reason>()
        fun valid(value:String?)=value==null || (value.length<=512 &&
            !value.any(Char::isISOControl) && A0CandidateRank.safeDisplayName(value)==value)
        if(!listOf(tags.title,tags.artist,tags.album,tags.trackPosition,tags.discPosition).all(::valid))
            return Assessment(Status.REJECT,setOf(Reason.INVALID_TAG))
        fun match(expected:String,observed:String?,alias:String?,absent:Reason,conflict:Reason) {
            val actual=A0CandidateRank.tokens(observed.orEmpty())
            val canonical=A0CandidateRank.tokens(expected)
            val alternative=alias?.let(A0CandidateRank::tokens).orEmpty()
            when {
                actual.isEmpty() || canonical.isEmpty() -> missing.add(absent)
                actual!=canonical && (alternative.isEmpty() || actual!=alternative) -> conflicts.add(conflict)
            }
        }
        match(intent.title,tags.title,position?.verifiedTitle ?: A0CjkTitleAliases.latinAlias(intent.title),
            Reason.TITLE_MISSING,Reason.TITLE_CONFLICT)
        // A complete explicit credit is required. A multi-credit request
        // cannot be reduced to the first artist or to a bag of tokens.
        val credit=intent.artistCredits.joinToString(" ")
        match(credit,tags.artist,intent.artistCredits.singleOrNull()?.let(A0ArtistCreditAliases::latinAlias),
            Reason.ARTIST_MISSING,Reason.ARTIST_CONFLICT)
        if(intent.requestedAlbum!=null)
            match(intent.requestedAlbum,tags.album,null,Reason.ALBUM_MISSING,Reason.ALBUM_CONFLICT)
        if(position!=null) {
            fun check(expected:Int?,expectedTotal:Int?,raw:String?,required:Boolean,
                absent:Reason,conflict:Reason,totalConflict:Reason) {
                if(raw.isNullOrBlank()) {
                    if(required)missing.add(absent)
                    return
                }
                val actual=number(raw)
                when {
                    actual==null -> conflicts.add(Reason.INVALID_TAG)
                    expected==null -> missing.add(absent)
                    actual.number!=expected -> conflicts.add(conflict)
                }
                if(actual?.total!=null && expectedTotal!=null && actual.total!=expectedTotal)
                    conflicts.add(totalConflict)
            }
            check(position.track,position.trackTotal,tags.trackPosition,true,Reason.TRACK_POSITION_MISSING,
                Reason.TRACK_POSITION_CONFLICT,Reason.TRACK_TOTAL_CONFLICT)
            check(position.disc,position.discTotal,tags.discPosition,position.requireDisc,Reason.DISC_POSITION_MISSING,
                Reason.DISC_POSITION_CONFLICT,Reason.DISC_TOTAL_CONFLICT)
        }
        // Typed version requests need an independent positive version check.
        // The first tag contract cannot certify them, even if strings match.
        if(intent.requestedVersion.isNotEmpty())missing.add(Reason.VERSION_UNCONFIRMED)
        if(intent.strictExactRelease)missing.add(Reason.EXACT_EDITION_UNPROVEN)
        return Assessment(when {
            conflicts.isNotEmpty()->Status.REJECT
            missing.isNotEmpty()->Status.INCONCLUSIVE
            else->Status.COMPATIBLE_TAGS_UNVERIFIED
        },(conflicts+missing).toSet())
    }
}
