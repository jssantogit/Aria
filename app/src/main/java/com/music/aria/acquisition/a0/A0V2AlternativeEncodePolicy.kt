package com.music.aria.acquisition.a0

/**
 * Narrow alternative-encode experiment, NOT acoustic equivalence.
 * Only individually eligible MP3 declarations with identical explicit
 * canonical artist/title/release context and exactly equal duration may
 * compete across different declared bitrates. No fuzzy titles, different
 * numbered positions, different codecs, or same-rate different-size
 * declarations are reconciled here. No authority for cross-encode retries.
 */
internal object A0V2AlternativeEncodePolicy {
    fun compatible(intent:A0CanonicalAcquisitionIntent,
        candidates:List<A0V2SelectionPolicy.Candidate>):Boolean {
        if(intent.strictExactRelease || intent.requestedVersion.isNotEmpty() ||
            intent.requestedAlbum.isNullOrBlank() || candidates.size !in 2..512 ||
            candidates.any { !it.explicitEncodeContext })return false
        val claims=candidates.map { it.claim }
        val first=claims.first()
        if(first.format!="mp3" || first.durationSeconds!=intent.expectedDurationSeconds ||
            first.durationSeconds==null || claims.any {
                it.format!="mp3" || it.filename!=first.filename ||
                    it.durationSeconds!=first.durationSeconds ||
                    it.sampleRateHz!=first.sampleRateHz || it.bitDepth!=first.bitDepth ||
                    it.bitrateKbps==null || it.bitrateKbps !in 32..320
            })return false
        // Require a genuine bitrate variation. Within each rate, do not
        // conflate different byte counts or conflicting declarations.
        val byRate=claims.groupBy { it.bitrateKbps }
        return byRate.size>1 && byRate.values.all { group ->
            group.all { A0CandidateClaimClusters.sameClaim(group.first(),it) }
        }
    }

    /** Estimate transfer cost only AFTER the identity/quality gates.
     * It is not a promise of speed, and never compensates for identity.
     */
    fun estimatedMillis(candidate:A0V2SelectionPolicy.Candidate):Long {
        val speed=candidate.availability.speedKiBps?.takeIf { it>0 } ?:return Long.MAX_VALUE
        val bytes=candidate.claim.sizeBytes
        if(bytes !in 1..A0ObservedTransferLimits.MAX_AUDIO_BYTES)return Long.MAX_VALUE
        return bytes*1000L/(speed.toLong()*1024L)
    }
}
