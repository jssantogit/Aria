package com.music.aria.acquisition.a0

import com.music.aria.download.SoulseekBatchPlan
import com.music.aria.acquisition.a0.A0V2SelectionPolicy.Signal

/**
 * Adapt the SAME retained observations to V2. Recompute evidence for the
 * requested slot, never reuse the ranking from a different sibling.
 * Existing Unicode/alias logic is reused, but numerical rank and quality
 * are not identity signals. No network, file I/O or transfer capability.
 */
internal object A0V2EvidenceExtractor {
    // An explicitly named language version is not the unqualified recording.
    // Scope to a trailing version descriptor, not arbitrary language words
    // in a song name or an ancestor folder. No default language is inferred.
    private val languageLabels=setOf("chinese","mandarin","cantonese","korean",
        "japanese","english","spanish","portuguese","french")
    private fun languageVersion(value:String):String? {
        val tokens=A0CandidateRank.tokens(value)
        val last=tokens.takeLast(2)
        return last.firstOrNull()?.takeIf {
            last.size==2 && it in languageLabels && last[1] in setOf("version","ver")
        }
    }

    private fun languageConflict(intent:A0CanonicalAcquisitionIntent,
        choice:A0ObservedCandidateHandoff.Choice):Boolean {
        val expected=languageVersion(intent.title)
        val file=choice.claim.filename.substringBeforeLast('.')
        val directory=choice.remotePath.replace('\\','/').substringBeforeLast('/',"")
            .substringAfterLast('/')
        val directoryWords=A0CandidateRank.tokens(directory)
        val albumWords=A0CandidateRank.tokens(intent.requestedAlbum.orEmpty())
        val artistWords=A0CandidateRank.tokens(intent.artistCredits.joinToString(" "))
        val exactAlbum=albumWords.isNotEmpty() &&
            (directoryWords==albumWords || directoryWords==artistWords+albumWords)
        val declared=listOfNotNull(languageVersion(file),
            if(exactAlbum)null else languageVersion(directory)).toSet()
        return declared.any { it!=expected }
    }

    fun intent(target:SoulseekBatchPlan.Entry,
        profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot):A0CanonicalAcquisitionIntent? {
        if(!target.canonicalMetadataMatches() || !target.matchesQuality(profile))return null
        target.prepared?.let { return it.intent }
        val parts=target.query.split(Regex("\\s+[-–—]\\s+"),limit=2)
        if(parts.size!=2 || parts.any { it.isBlank() })return null
        return runCatching {
            A0CanonicalAcquisitionIntent.manual(parts[1],listOf(parts[0]),target.album,
                expectedDurationSeconds=target.durationSeconds,quality=profile)
        }.getOrNull()
    }

    fun extract(target:SoulseekBatchPlan.Entry,intent:A0CanonicalAcquisitionIntent,
        choice:A0ObservedCandidateHandoff.Choice):A0V2SelectionPolicy.Candidate {
        val claim=choice.claim
        val ranked=A0CandidateRank.rank(target.query,claim.filename,claim.bitrateKbps,
            remotePath=choice.remotePath,format=claim.format,
            declaredDurationSeconds=claim.durationSeconds,
            expectedDurationSeconds=intent.expectedDurationSeconds,
            declaredSampleRateHz=claim.sampleRateHz,declaredBitDepth=claim.bitDepth,
            sizeBytes=claim.sizeBytes,expectedAlbum=intent.requestedAlbum)
        val ambiguous=A0CandidateRank.Warning.IDENTITY_AMBIGUOUS in ranked.warnings
        val unsafe=claim.filename.any { it.isISOControl() } ||
            choice.remotePath.any { it.isISOControl() } ||
            A0CandidateRank.safeDisplayName(claim.filename)!=claim.filename ||
            A0CandidateRank.safeDisplayName(choice.remotePath)!=choice.remotePath
        val title=when {
            unsafe || ranked.titleTermsIncomplete -> Signal.CONTRADICTED
            ambiguous -> Signal.UNKNOWN
            else -> Signal.SUPPORTED
        }
        val artist=when {
            A0CandidateRank.Warning.ARTIST_CONFLICT in ranked.warnings -> Signal.CONTRADICTED
            ranked.artistCreditIncomplete || ambiguous -> Signal.UNKNOWN
            else -> Signal.SUPPORTED
        }
        // Explicit versions need positive evidence, not merely lack of an
        // opposing marker. Until the typed version extractor is calibrated,
        // keep those requests inconclusive rather than inventing a match.
        val version=if(A0CandidateRank.Warning.VERSION_MISMATCH in ranked.warnings ||
            languageConflict(intent,choice))
            Signal.CONTRADICTED else Signal.UNKNOWN

        val albumTarget=A0CanonicalAlbumPolicy.Target(intent.requestedAlbum,
            expectedArtist=target.query.substringBefore(" - "))
        val dir=choice.remotePath.replace('\\','/').substringBeforeLast('/',"")
        fun album(name:String)=A0CanonicalAlbumPolicy.assess(albumTarget,
            A0CanonicalAlbumPolicy.Claim(name,A0CanonicalAlbumPolicy.ClaimSource.DIRECTORY_HINT))
        val leaf=album(dir.substringAfterLast('/'))
        val context=if(leaf.reason==A0CanonicalAlbumPolicy.Reason.ALBUM_HINT_GENERIC && '/' in dir)
            album(dir.substringBeforeLast('/').substringAfterLast('/')) else leaf
        // A directory is not an explicit album tag; a different folder can
        // be organizational. Keep it UNKNOWN, not a positive match.
        val release=when(context.status) {
            A0CanonicalAlbumPolicy.Status.MATCHING_CLAIM_UNVERIFIED,
            A0CanonicalAlbumPolicy.Status.UNCONSTRAINED -> Signal.SUPPORTED
            else -> Signal.UNKNOWN
        }
        // No inferred alias, stripped track number, generic folder or
        // corroboration-only label can authorize the encode experiment.
        val explicit=intent.requestedAlbum!=null && !unsafe &&
            title==Signal.SUPPORTED && artist==Signal.SUPPORTED &&
            version!=Signal.CONTRADICTED && release==Signal.SUPPORTED &&
            A0CandidateRank.tokens(claim.filename.substringBeforeLast('.'))==
                A0CandidateRank.tokens(intent.artistCredits.joinToString(" ")+" "+intent.title) &&
            A0CandidateRank.tokens(dir.substringAfterLast('/'))==
                A0CandidateRank.tokens(intent.requestedAlbum) &&
            A0CandidateRank.tokens(dir.substringBeforeLast('/',"").substringAfterLast('/'))==
                A0CandidateRank.tokens(intent.artistCredits.joinToString(" "))
        return A0V2SelectionPolicy.Candidate(claim,
            A0V2SelectionPolicy.IdentityEvidence(title,artist,version,release),choice.peerAvailability,
            explicitEncodeContext=explicit)
    }
}
