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
    enum class LabelDiagnostic { NOT_EVALUATED, BASELINE_COMPATIBLE, NORMALIZED_COMPATIBLE,
        UNSAFE_LABEL, ARTIST_CONFLICT, TITLE_UNPROVEN, ARTIST_UNPROVEN, POSITION_OR_LABEL_UNPROVEN }
    // Privacy-safe diagnostics for each eligible offer, even when another
    // offer caused the cohort to stop. No path, user, hash or raw label.
    fun diagnoseLabel(intent:A0CanonicalAcquisitionIntent,offer:Offer):LabelDiagnostic {
        if(label(intent,offer)!=null)return LabelDiagnostic.BASELINE_COMPATIBLE
        if(label(intent,offer,true)!=null)return LabelDiagnostic.NORMALIZED_COMPATIBLE
        val name=offer.candidate.claim.filename
        val path=offer.remotePath.replace('\\','/')
        if(name.isBlank() || name.length>512 || path.length>4096 ||
            name.any(Char::isISOControl) || path.any(Char::isISOControl) ||
            A0CandidateRank.safeDisplayName(name)!=name ||
            A0CandidateRank.safeDisplayName(path)!=path ||
            path.substringAfterLast('/')!=name)return LabelDiagnostic.UNSAFE_LABEL
        val strict=A0V2OrderedIdentityAudit.evaluate(intent,name,path)
        return when {
            strict.artist==Signal.CONTRADICTED -> LabelDiagnostic.ARTIST_CONFLICT
            strict.title!=Signal.SUPPORTED -> LabelDiagnostic.TITLE_UNPROVEN
            strict.artist!=Signal.SUPPORTED -> LabelDiagnostic.ARTIST_UNPROVEN
            else -> LabelDiagnostic.POSITION_OR_LABEL_UNPROVEN
        }
    }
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
    // Only exact neutral album decorations and explicit disc-one prefixes.
    // Never infer an artist from the album title or a distant ancestor.
    private val discOne=Regex("^01(?:[xX])?(0[1-9]|[1-9][0-9])[ ._-]+")
    private fun expandedLabel(intent:A0CanonicalAcquisitionIntent,stem:String,path:String,
        title:List<String>,artist:List<String>,album:List<String>,protected:Set<String>):Label? {
        val folders=path.split('/').dropLast(1)
        val leaf=tokens(folders.lastOrNull().orEmpty())
        val parent=tokens(folders.getOrNull(folders.size-2).orEmpty())
        fun neutral(word:String)=word !in protected &&
            (word=="ep" || word.matches(Regex("(?:19|20)[0-9]{2}")))
        val cleaned=leaf.dropWhile(::neutral).dropLastWhile(::neutral)
        val folderCredit=(cleaned==album && parent==artist) || cleaned==artist+album
        val raw=tokens(stem)
        if(raw==title)return if(folderCredit)Label(null) else null
        val disc=discOne.find(stem)
        val number=disc?:simple.find(stem)
        val n=number?.groupValues?.get(1)
        if(n!=null && (n in protected || n.toIntOrNull()?.toString() in protected ||
                (disc!=null && tokens(disc.value).any { it in protected })))return null
        val remaining=if(number!=null)stem.substring(number.value.length) else stem
        val position=if(n!=null)n.toIntOrNull()?.takeIf { it in 1..999 } ?:return null else null
        val words=tokens(remaining)
        if(words==title && folderCredit)return Label(position)
        // Explicit exact credit, ordered title, and optional track prefix.
        val parts=remaining.split(Regex("\\s+[-–—]\\s+"),limit=2)
        if(parts.size==2 && tokens(parts[0])==artist && tokens(parts[1])==title)
            return Label(position)
        return null
    }
    private fun label(intent:A0CanonicalAcquisitionIntent,offer:Offer,
        expandedLabels:Boolean=false):Label? {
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
        if(expandedLabels) {
            expandedLabel(intent,stem,path,title,artist,album,protected)?.let { return it }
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

    fun evaluateNormalizedVariants(intent:A0CanonicalAcquisitionIntent,offers:List<Offer>):Result =
        evaluateInternal(intent,offers,true,true)

    /**
     * Separate counterfactual: quarantine at most ONE eligible offer whose
     * artist is unknown to the strict label audit. Never promote that offer.
     * Require three other distinct peer keys, an exact numbered title for
     * the quarantined offer, and a consistent explicit position among the
     * retained offers. Peer keys are ephemeral declarations, not proof of
     * independence, and must not be exported.
     */
    fun evaluateQuarantinedVariants(intent:A0CanonicalAcquisitionIntent,offers:List<Offer>,
        peerKeys:List<String>):Result =
        evaluateInternal(intent,offers,true,true,peerKeys)

    /**
     * A separate ordinary LOSSLESS experiment, not a declaration that
     * different sample rates or masters are acoustically equivalent.
     * A single explicitly labelled high-rate offer may remain unselected
     * when a supported standard-rate cohort meets the requested profile.
     * No such preference for HI_RES or CUSTOM; no cross-rate retries.
     */
    fun evaluateStandardRateCohort(intent:A0CanonicalAcquisitionIntent,offers:List<Offer>,
        peerKeys:List<String>):Result =
        evaluateInternal(intent,offers,true,true,peerKeys,true)

    /** Same cohort gates, plus a trusted alternate title and exact canonical
     * single-disc position. The alternate intent is used ONLY for labels;
     * eligibility, duration, quality and the original decision remain bound
     * to the canonical intent. Never quarantine an unresolved canonical label.
     */
    fun evaluateCanonicalContext(target:com.music.aria.download.SoulseekBatchPlan.Entry,
        alias:A0V2VerifiedTitleAlias,offers:List<Offer>,peerKeys:List<String>):Result {
        val intent=target.prepared?.intent ?:return Result(null,Reason.NOT_APPLICABLE)
        val position=alias.singleDiscPositionFor(target)
            ?:return Result(null,Reason.NOT_APPLICABLE)
        // The query is a transport representation; credits and titles may
        // themselves contain a spaced dash. Use the bound title directly.
        val title=alias.titleFor(target) ?:return Result(null,Reason.NOT_APPLICABLE)
        val labelIntent=A0CanonicalAcquisitionIntent.manual(title,intent.artistCredits,
            intent.requestedAlbum,expectedDurationSeconds=intent.expectedDurationSeconds,
            quality=intent.quality)
        return evaluateInternal(intent,offers,true,true,peerKeys,true,labelIntent,position)
    }

    /** Caller must have bound the position to a complete fresh edition.
     * Does not synthesize an alias or grant transfer authority. */
    internal fun evaluateCanonicalPosition(intent:A0CanonicalAcquisitionIntent,
        offers:List<Offer>,peerKeys:List<String>,position:Int):Result {
        if(position<=0 || intent.ids?.recordingMbid==null ||
            intent.ids?.releaseMbid==null || intent.ids?.releaseGroupMbid==null)
            return Result(null,Reason.NOT_APPLICABLE)
        return evaluateInternal(intent,offers,true,true,peerKeys,true,canonicalPosition=position)
    }

    private fun evaluateInternal(intent:A0CanonicalAcquisitionIntent,offers:List<Offer>,
        profileVariants:Boolean,expandedLabels:Boolean=false,
        quarantinePeers:List<String>?=null,standardRateCohort:Boolean=false,
        alternateLabelIntent:A0CanonicalAcquisitionIntent?=null,canonicalPosition:Int?=null):Result {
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
        val rates=eligible.map { candidates[it].claim.sampleRateHz }.distinct()
        val mixedRates=standardRateCohort && rates.size>1
        val standardRates=setOf(44_100,48_000)
        val highRates=setOf(88_200,96_000,176_400,192_000)
        val standardRate=if(mixedRates) {
            if(intent.quality.preset!=A0CanonicalAcquisitionIntent.QualityPreset.LOSSLESS ||
                rates.size!=2 || rates.count { it in standardRates }!=1 ||
                rates.count { it in highRates }!=1 || quarantinePeers==null ||
                quarantinePeers.size!=offers.size ||
                quarantinePeers.any { it.isBlank() || it.length>128 || it.any(Char::isISOControl) })
                return stop(Reason.TECHNICAL_CONFLICT)
            rates.single { it in standardRates }
        } else null
        val highRateIndices=if(mixedRates)eligible.filter {
            candidates[it].claim.sampleRateHz!=standardRate
        } else emptyList()
        if(mixedRates && highRateIndices.size!=1)return stop(Reason.TECHNICAL_CONFLICT)
        if(first.format !in formats || first.durationSeconds!=intent.expectedDurationSeconds ||
            first.sampleRateHz==null || first.bitDepth==null ||
            eligible.any {
                val c=candidates[it].claim
                c.format !in formats || c.durationSeconds!=first.durationSeconds ||
                    ((!mixedRates && c.sampleRateHz!=first.sampleRateHz) ||
                        (mixedRates && (c.sampleRateHz==null || c.format!="flac"))) || c.bitDepth==null ||
                    (!profileVariants && c.bitDepth!=first.bitDepth) ||
                    (profileVariants && (c.bitDepth !in setOf(16,24) ||
                        !c.filename.endsWith("."+c.format,ignoreCase=true))) ||
                    c.sizeBytes !in 44L..A0ObservedTransferLimits.MAX_AUDIO_BYTES ||
                    (profileVariants && c.format=="wav" && !plausibleWav(c))
            })return stop(Reason.TECHNICAL_CONFLICT)
        val labels=eligible.associateWith { index ->
            label(intent,offers[index],expandedLabels) ?:
                alternateLabelIntent?.let { label(it,offers[index],expandedLabels) }
        }
        val unresolved=eligible.filter { labels[it]==null }
        val retained=eligible.filter { labels[it]!=null }
        val positions=retained.mapNotNull { labels[it]?.position }.distinct()
        if(canonicalPosition!=null && positions.any { it!=canonicalPosition })
            return stop(Reason.POSITION_CONFLICT)
        if(canonicalPosition!=null) {
            if(positions.isEmpty())return stop(Reason.IDENTITY_UNPROVEN)
            // Multiple paths from one account do not independently
            // corroborate the conflicting encode declarations.
            if(quarantinePeers==null || quarantinePeers.size!=offers.size ||
                quarantinePeers.any { it.isBlank() || it.length>128 || it.any(Char::isISOControl) } ||
                retained.map { quarantinePeers[it] }.distinct().size<2)
                return stop(Reason.IDENTITY_UNPROVEN)
        }
        if(unresolved.isNotEmpty()) {
            if(canonicalPosition!=null)return stop(Reason.IDENTITY_UNPROVEN)
            if(quarantinePeers==null || quarantinePeers.size!=offers.size ||
                quarantinePeers.any { it.isBlank() || it.length>128 || it.any(Char::isISOControl) } ||
                unresolved.size!=1 || retained.size<3 ||
                retained.map { quarantinePeers[it] }.distinct().size<3)
                return stop(Reason.IDENTITY_UNPROVEN)
            val index=unresolved.single()
            val offer=offers[index]
            if(diagnoseLabel(intent,offer)!=LabelDiagnostic.ARTIST_UNPROVEN)
                return stop(Reason.IDENTITY_UNPROVEN)
            // The excluded offer must be exactly a numbered canonical title.
            // Neither conflicting position nor a different version can be
            // discarded as "unknown artist". Require an explicit retained
            // position and preserve all supported candidates.
            val stem=offer.candidate.claim.filename.substringBeforeLast('.')
            val marker=simple.find(stem) ?:return stop(Reason.IDENTITY_UNPROVEN)
            val n=marker.groupValues[1]
            val protected=(tokens(intent.title)+tokens(intent.artistCredits.joinToString(" "))+
                tokens(intent.requestedAlbum.orEmpty())).toSet()
            val position=n.toIntOrNull()?.takeIf { it in 1..999 && n !in protected &&
                it.toString() !in protected } ?:return stop(Reason.IDENTITY_UNPROVEN)
            if(tokens(stem.substring(marker.value.length))!=tokens(intent.title))
                return stop(Reason.IDENTITY_UNPROVEN)
            if(positions.size!=1 || positions.single()!=position)
                return stop(Reason.POSITION_CONFLICT)
        }
        if(positions.size>1)return stop(Reason.POSITION_CONFLICT)
        val selectable=if(mixedRates) {
            val high=highRateIndices.single()
            // Keep the high-rate offer in the identity/position checks.
            // Never discard an unknown or conflicting high-rate label.
            if(high !in retained || labels[high]?.position==null ||
                candidates[high].claim.bitDepth!=24 || positions.size!=1)
                return stop(Reason.IDENTITY_UNPROVEN)
            val standard=retained.filter { candidates[it].claim.sampleRateHz==standardRate }
            val keys=requireNotNull(quarantinePeers)
            if(standard.map { keys[it] }.distinct().size<3 ||
                standard.none { labels[it]?.position==positions.single() })
                return stop(Reason.TECHNICAL_CONFLICT)
            standard
        } else retained
        val ready=selectable.filter {
            candidates[it].availability.tier==A0PeerAvailability.Tier.READY &&
                (canonicalPosition==null || labels[it]?.position==canonicalPosition)
        }
        val best=ready.sortedWith(compareBy<Int> {
            candidates[it].availability.queueLength ?: Int.MAX_VALUE
        }.thenBy { A0V2AlternativeEncodePolicy.estimatedMillis(candidates[it]) }
            .thenBy { it }).firstOrNull() ?:return stop(Reason.NO_READY_SOURCE)
        return Result(best,Reason.COMPATIBLE_DECLARATIONS)
    }
}
