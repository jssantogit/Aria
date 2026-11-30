package com.music.aria.acquisition.a0

import com.music.aria.acquisition.a0.A0V2SelectionPolicy.Signal

/**
 * Narrow counterfactual for the FLAC ambiguity seen in real controls.
 * Equal PCM declarations plus ordered identity/album/position are not
 * proof of equal masters or audio. Different compression/tag padding may
 * change size, so size equality is not required. No transfer authority.
 * Not yet integrated with the calibrated V2 policy.
 */
internal object A0V2LosslessCohortAudit {
    class Offer(val candidate:A0V2SelectionPolicy.Candidate,val remotePath:String) {
        override fun toString()="LosslessOffer(redacted)"
    }
    data class Result(val selectedIndex:Int?,val reason:Reason) {
        val authorizesTransfer:Boolean get()=false
    }
    enum class Reason { COMPATIBLE_DECLARATIONS, NOT_APPLICABLE, IDENTITY_UNPROVEN,
        POSITION_CONFLICT, TECHNICAL_CONFLICT, NO_READY_SOURCE }
    private val simple=Regex("^([0-9]{1,3})[ ._-]+")
    private fun tokens(s:String)=A0CandidateRank.tokens(s)
    private data class Label(val position:Int?)
    private fun plausibleWav(c:A0CandidateClaimClusters.Claim):Boolean {
        val duration=c.durationSeconds ?:return false
        val rate=c.sampleRateHz ?:return false
        val depth=c.bitDepth ?:return false
        // PCM byte count must be plausible for 1..8 channels, allowing
        // small header/padding and rounded duration differences. No claim
        // of channel count or actual decode from file size alone.
        val perSecond=rate.toLong()*depth/8L
        val lower=perSecond*(duration-1).coerceAtLeast(1)
        val upper=perSecond*(duration+1)*8L+1_048_576L
        return c.sizeBytes in lower..upper
    }
    private fun label(intent:A0CanonicalAcquisitionIntent,offer:Offer):Label? {
        val name=offer.candidate.claim.filename
        val path=offer.remotePath.replace('\\','/')
        if(name.isBlank() || name.length>512 || path.length>4096 ||
            name.any(Char::isISOControl) || path.any(Char::isISOControl) ||
            A0CandidateRank.safeDisplayName(name)!=name ||
            A0CandidateRank.safeDisplayName(path)!=path ||
            path.substringAfterLast('/')!=name)return null
        val title=tokens(intent.title)
        val artist=tokens(intent.artistCredits.joinToString(" "))
        val album=tokens(intent.requestedAlbum.orEmpty())
        if(title.isEmpty() || artist.isEmpty() || album.isEmpty())return null
        val protected=(title+artist+album).toSet()
        val stem=name.substringBeforeLast('.')
        val raw=tokens(stem)
        val audit=A0V2OrderedIdentityAudit.evaluate(intent,name,path)
        // Fully labelled files may explicitly include artist + album +
        // optional position + title. All tokens must match in order.
        if(raw.size>=artist.size+album.size+title.size &&
            raw.take(artist.size+album.size)==artist+album &&
            raw.takeLast(title.size)==title) {
            val middle=raw.drop(artist.size+album.size).dropLast(title.size)
            if(middle.isEmpty())return Label(null)
            val n=middle.singleOrNull()?.takeIf { it.length in 1..3 && it.all(Char::isDigit) }
                ?:return null
            val pos=n.toIntOrNull()?.takeIf { it in 1..999 && n !in protected &&
                it.toString() !in protected } ?:return null
            return Label(pos)
        }
        if(audit.title!=Signal.SUPPORTED || audit.artist!=Signal.SUPPORTED)return null
        // Only simple single-disc prefixes for this experiment. Avoid
        // silently treating 0105 or 01x05 as unnumbered declarations.
        val marker=simple.find(stem)
        if(marker!=null) {
            val n=marker.groupValues[1]
            if(n in protected || n.toIntOrNull()?.toString() in protected) return Label(null)
            return Label(n.toIntOrNull()?.takeIf { it in 1..999 } ?:return null)
        }
        if(stem.firstOrNull()?.isDigit()==true && raw!=title)return null
        return Label(null)
    }
    fun evaluate(intent:A0CanonicalAcquisitionIntent,offers:List<Offer>):Result =
        evaluateInternal(intent,offers,false)

    /**
     * Counterfactual profile-compatible encodings. Same duration and sample
     * rate, explicit full labels and consistent positions remain mandatory.
     * FLAC/WAV and 16/24-bit differences are independent quality properties,
     * NOT proof of identical audio. Never retry across encodes.
     * Preserve the first live's narrower policy for direct comparisons.
     */
    fun evaluateProfileVariants(intent:A0CanonicalAcquisitionIntent,offers:List<Offer>):Result =
        evaluateInternal(intent,offers,true)

    private fun evaluateInternal(intent:A0CanonicalAcquisitionIntent,offers:List<Offer>,
        profileVariants:Boolean):Result {
        fun stop(reason:Reason)=Result(null,reason)
        if(intent.strictExactRelease || intent.requestedVersion.isNotEmpty() ||
            intent.requestedAlbum.isNullOrBlank() || offers.size !in 2..512)
            return stop(Reason.NOT_APPLICABLE)
        val candidates=offers.map { it.candidate }
        val current=A0V2SelectionPolicy.preview(intent,candidates)
        if(current.reason!=A0V2SelectionPolicy.Reason.AMBIGUOUS_CLAIMS)
            return stop(Reason.NOT_APPLICABLE)
        val eligible=current.assessments.indices.filter { current.assessments[it].eligible }
        val first=candidates[eligible.first()].claim
        // All offers must already be independently eligible for the SAME
        // profile. The variant experiment is limited to LOSSLESS/CUSTOM/
        // HI_RES; never select a lossy file or relax a quality constraint.
        if(profileVariants && intent.quality.preset !in setOf(
                A0CanonicalAcquisitionIntent.QualityPreset.LOSSLESS,
                A0CanonicalAcquisitionIntent.QualityPreset.CUSTOM,
                A0CanonicalAcquisitionIntent.QualityPreset.HI_RES))
            return stop(Reason.NOT_APPLICABLE)
        val formats=if(profileVariants)setOf("flac","wav") else setOf("flac")
        if(first.format !in formats || first.durationSeconds!=intent.expectedDurationSeconds ||
            first.sampleRateHz==null || first.bitDepth==null ||
            eligible.any {
                val c=candidates[it].claim
                c.format !in formats || c.durationSeconds!=first.durationSeconds ||
                    c.sampleRateHz!=first.sampleRateHz || c.bitDepth==null ||
                    (!profileVariants && c.bitDepth!=first.bitDepth) ||
                    (profileVariants && (c.bitDepth !in setOf(16,24) ||
                        !c.filename.endsWith("."+c.format,ignoreCase=true))) ||
                    c.sizeBytes !in 44L..A0ObservedTransferLimits.MAX_AUDIO_BYTES ||
                    (profileVariants && c.format=="wav" && !plausibleWav(c))
            })return stop(Reason.TECHNICAL_CONFLICT)
        val positions=eligible.map {
            label(intent,offers[it]) ?:return stop(Reason.IDENTITY_UNPROVEN)
        }.mapNotNull { it.position }.distinct()
        if(positions.size>1)return stop(Reason.POSITION_CONFLICT)
        val ready=eligible.filter { candidates[it].availability.tier==A0PeerAvailability.Tier.READY }
        val best=ready.sortedWith(compareBy<Int> {
            candidates[it].availability.queueLength ?: Int.MAX_VALUE
        }.thenBy { A0V2AlternativeEncodePolicy.estimatedMillis(candidates[it]) }
            .thenBy { it }).firstOrNull() ?:return stop(Reason.NO_READY_SOURCE)
        return Result(best,Reason.COMPATIBLE_DECLARATIONS)
    }
}
