package com.music.aria.acquisition.a0

import java.util.Locale
import kotlin.math.abs

/**
 * Acquisition V2 shadow policy. Pure, bounded, read-only. The evidence
 * extractor is a separate responsibility: a missing tag is not a conflict.
 * No peer claims authenticate audio, and a provisional result cannot transfer.
 * V1 remains the production policy until an independently labeled replay passes.
 */
internal object A0V2SelectionPolicy {
    enum class Signal { SUPPORTED, UNKNOWN, CONTRADICTED }
    enum class Disposition { ELIGIBLE, NEEDS_EVIDENCE, REJECTED }
    enum class Reason {
        INVALID_TARGET, INCOMPLETE_SAMPLE, TITLE, ARTIST, VERSION, RELEASE_CONTEXT,
        EXACT_EDITION_UNPROVEN, DURATION, INVALID_SIZE, ENCODING, QUALITY,
        AMBIGUOUS_CLAIMS, NO_READY_SOURCE, NO_ELIGIBLE_CANDIDATE,
    }
    enum class Status { PROVISIONAL, RECOVER_EVIDENCE, ABSTAIN }
    data class IdentityEvidence(
        val title:Signal, val artist:Signal, val version:Signal,
        val releaseContext:Signal,
    )
    class Candidate(
        val claim:A0CandidateClaimClusters.Claim,
        val identity:IdentityEvidence,
        val availability:A0PeerAvailability.Assessment,
        // Set only by the observed-evidence adapter for exact explicit labels.
        val explicitEncodeContext:Boolean=false,
    ) {
        override fun toString()="V2Candidate(redacted)"
    }
    data class Assessment(
        val identity:Disposition,
        val quality:Disposition,
        val conflicts:Set<Reason>,
        val unknown:Set<Reason>,
        val qualityReason:A0DownloadQualityPolicy.Reason?,
    ) {
        val eligible:Boolean get()=identity==Disposition.ELIGIBLE && quality==Disposition.ELIGIBLE
    }
    data class Decision(
        val status:Status, val reason:Reason?,
        val selectedIndex:Int?=null,
        val recoverIndices:List<Int> = emptyList(),
        val assessments:List<Assessment> = emptyList(),
        val alternativeEncode:Boolean=false,
    ) {
        val authorizesTransfer:Boolean get()=false
    }
    private fun codec(format:String)=when(format.lowercase(Locale.ROOT)) {
        "mp3" -> A0CanonicalAcquisitionIntent.Codec.MP3
        "flac" -> A0CanonicalAcquisitionIntent.Codec.FLAC
        "wav" -> A0CanonicalAcquisitionIntent.Codec.PCM_WAV
        "aac" -> A0CanonicalAcquisitionIntent.Codec.AAC_ADTS
        "opus" -> A0CanonicalAcquisitionIntent.Codec.OPUS
        "ogg" -> A0CanonicalAcquisitionIntent.Codec.VORBIS
        else -> null
    }
    private val supported=A0CanonicalAcquisitionIntent.Codec.values().toSet()
    fun assess(intent:A0CanonicalAcquisitionIntent,candidate:Candidate):Assessment {
        val conflicts=linkedSetOf<Reason>()
        val unknown=linkedSetOf<Reason>()
        fun evidence(value:Signal,reason:Reason,required:Boolean=true) {
            when(value) {
                Signal.CONTRADICTED -> conflicts.add(reason)
                Signal.UNKNOWN -> if(required)unknown.add(reason)
                Signal.SUPPORTED -> Unit
            }
        }
        val claim=candidate.claim
        evidence(candidate.identity.title,Reason.TITLE)
        evidence(candidate.identity.artist,Reason.ARTIST)
        // Explicit version requests need positive evidence. An ordinary
        // unmarked track does not need a fabricated ORIGINAL tag.
        evidence(candidate.identity.version,Reason.VERSION,intent.requestedVersion.isNotEmpty())
        if(intent.requestedAlbum!=null)
            evidence(candidate.identity.releaseContext,Reason.RELEASE_CONTEXT)
        // Directory names and edition crosswalks do not prove file/master.
        // No trusted file-edition proof exists in this first shadow contract.
        if(intent.strictExactRelease)unknown.add(Reason.EXACT_EDITION_UNPROVEN)
        val expected=intent.expectedDurationSeconds
        val actual=claim.durationSeconds
        if(expected==null || actual==null)unknown.add(Reason.DURATION)
        else if(actual !in 15..7200 || abs(actual.toLong()-expected)>8L)
            conflicts.add(Reason.DURATION)
        if(claim.sizeBytes<=0)conflicts.add(Reason.INVALID_SIZE)
        val codec=codec(claim.format)
        val lossy=codec in setOf(A0CanonicalAcquisitionIntent.Codec.MP3,
            A0CanonicalAcquisitionIntent.Codec.AAC_ADTS,A0CanonicalAcquisitionIntent.Codec.OPUS,
            A0CanonicalAcquisitionIntent.Codec.VORBIS)
        val bitrate=claim.bitrateKbps
        // Physical consistency, NOT another minimum-quality profile.
        if(lossy && bitrate!=null && bitrate>0 && actual!=null && actual in 15..7200) {
            val predicted=bitrate.toLong()*125L*actual
            if(claim.sizeBytes<predicted*55L/100L || claim.sizeBytes>predicted*165L/100L)
                conflicts.add(Reason.ENCODING)
        }
        if(codec==A0CanonicalAcquisitionIntent.Codec.PCM_WAV &&
            actual!=null && actual in 15..7200 &&
            claim.sampleRateHz!=null && claim.sampleRateHz in 8_000..384_000 &&
            claim.bitDepth!=null && claim.bitDepth in 8..32) {
            val mono=actual.toLong()*claim.sampleRateHz*claim.bitDepth/8L
            if(claim.sizeBytes<mono/2L)conflicts.add(Reason.ENCODING)
        }
        val identity=when {
            conflicts.isNotEmpty()->Disposition.REJECTED
            unknown.isNotEmpty()->Disposition.NEEDS_EVIDENCE
            else->Disposition.ELIGIBLE
        }
        val q=A0DownloadQualityPolicy.evaluate(intent.quality,
            A0DownloadQualityPolicy.Offer(codec,claim.format,bitrate,
                claim.sampleRateHz,claim.bitDepth),supported)
        val quality=when(q.status) {
            A0DownloadQualityPolicy.Status.COMPATIBLE_CLAIM_UNVERIFIED -> Disposition.ELIGIBLE
            A0DownloadQualityPolicy.Status.INCOMPATIBLE,
            A0DownloadQualityPolicy.Status.UNAVAILABLE,
            A0DownloadQualityPolicy.Status.INVALID_PROFILE -> Disposition.REJECTED
            A0DownloadQualityPolicy.Status.INCONCLUSIVE_MANUAL ->
                if(q.reason==A0DownloadQualityPolicy.Reason.ADVERTISED_QUALITY_BELOW_REQUIREMENT ||
                    q.reason==A0DownloadQualityPolicy.Reason.REQUESTED_CODEC_CONFLICT ||
                    q.reason==A0DownloadQualityPolicy.Reason.IMPOSSIBLE_TECHNICAL_CLAIM)
                    Disposition.REJECTED else Disposition.NEEDS_EVIDENCE
            A0DownloadQualityPolicy.Status.NOT_CONSTRAINED -> Disposition.NEEDS_EVIDENCE
        }
        if(quality==Disposition.REJECTED)conflicts.add(Reason.QUALITY)
        if(quality==Disposition.NEEDS_EVIDENCE)unknown.add(Reason.QUALITY)
        return Assessment(identity,quality,conflicts.toSet(),unknown.toSet(),q.reason)
    }
    internal fun recoveryPriority(assessments:List<Assessment>,
        availability:List<A0PeerAvailability.Assessment>):List<Int> {
        if(assessments.size!=availability.size || assessments.size>512)return emptyList()
        return assessments.indices.filter {
            assessments[it].conflicts.isEmpty() &&
                Reason.EXACT_EDITION_UNPROVEN !in assessments[it].unknown &&
                availability[it].tier!=A0PeerAvailability.Tier.UNAVAILABLE &&
                assessments[it].unknown.isNotEmpty()
        }.sortedWith(compareBy<Int> { assessments[it].unknown.size }
            .thenByDescending { A0PeerAvailability.priority(availability[it]) }
            .thenBy { it })
    }
    fun preview(intent:A0CanonicalAcquisitionIntent,candidates:List<Candidate>,
        sampleTruncated:Boolean=false):Decision {
        if(intent.artistCredits.isEmpty() || intent.expectedDurationSeconds==null)
            return Decision(Status.ABSTAIN,Reason.INVALID_TARGET)
        if(sampleTruncated || candidates.size>512)
            return Decision(Status.ABSTAIN,Reason.INCOMPLETE_SAMPLE)
        val assessed=candidates.map { assess(intent,it) }
        val eligible=assessed.indices.filter { assessed[it].eligible }
        if(eligible.isEmpty()) {
            // Recover only plausible candidates with missing evidence and no
            // contradiction. Bound requests before any additional I/O.
            val recover=recoveryPriority(assessed,candidates.map { it.availability }).take(3)
            return Decision(if(recover.isEmpty())Status.ABSTAIN else Status.RECOVER_EVIDENCE,
                Reason.NO_ELIGIBLE_CANDIDATE,recoverIndices=recover,assessments=assessed)
        }
        // Conservative initial equivalence: identical declarations, not a
        // shared numerical score. Different encodes need future independently
        // corroborated semantic evidence before transport can break the tie.
        val equivalent=A0V2ClaimEquivalence.allCompatible(intent,eligible.map { candidates[it].claim })
        val alternative=!equivalent && A0V2AlternativeEncodePolicy.compatible(intent,eligible.map { candidates[it] })
        if(!equivalent && !alternative)
            return Decision(Status.ABSTAIN,Reason.AMBIGUOUS_CLAIMS,assessments=assessed)
        val ready=eligible.filter { candidates[it].availability.tier==A0PeerAvailability.Tier.READY }
        val best=if(alternative)ready.sortedWith(compareByDescending<Int> {
            candidates[it].claim.bitrateKbps ?: 0
        }.thenBy { candidates[it].availability.queueLength ?: Int.MAX_VALUE }
            .thenBy { A0V2AlternativeEncodePolicy.estimatedMillis(candidates[it]) }
            .thenBy { it }).firstOrNull()
        else ready.sortedWith(Comparator { a,b ->
            val comparison=A0PeerAvailability.compareSource(candidates[b].availability,candidates[a].availability)
            if(comparison!=0)comparison else a.compareTo(b)
        }).firstOrNull()
        return if(best==null)Decision(Status.ABSTAIN,Reason.NO_READY_SOURCE,assessments=assessed)
            else Decision(Status.PROVISIONAL,null,selectedIndex=best,assessments=assessed,
                alternativeEncode=alternative)
    }
}
