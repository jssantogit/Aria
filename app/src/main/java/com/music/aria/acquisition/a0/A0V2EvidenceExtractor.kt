package com.music.aria.acquisition.a0

import com.music.aria.download.SoulseekBatchPlan
import com.music.aria.acquisition.a0.A0V2SelectionPolicy.Signal

/**
 * Adapt the SAME retained observations to V2. Recompute evidence for the
 * requested slot, never reuse the ranking from a different sibling.
 * Existing Unicode/alias logic is reused, but numerical rank and quality
 * are not identity signals. No network, file I/O or transfer capability.
 */
/**
 * Provider-slot evidence only, never inferred from a peer or a free-standing
 * caller string. The complete edition crosswalk carries every source title;
 * do not admit arbitrary translations or weaken the canonical request.
 */
internal class A0V2VerifiedTitleAlias private constructor(
    private val trackId:String,private val recording:String,
    private val release:String,private val group:String,
    private val canonicalTitle:String,private val alternateTitle:String,private val alternateQuery:String,
    private val sourceReleaseKey:String,private val sourceTrackKey:String,
    private val provider:A0MusicBrainzAcquisitionCatalogReader.ReconciledProvider,
    private val mediumNumber:Int,private val trackNumber:Int,
    private val canonicalQuery:String,private val album:String?,
    private val duration:Int?,private val credits:List<String>,
    private val referenceSlots:List<SlotIdentity>,
) {
    fun queryFor(target:SoulseekBatchPlan.Entry):String? {
        val prepared=target.prepared ?:return null
        val intent=prepared.intent
        return alternateQuery.takeIf { target.canonicalMetadataMatches() &&
            target.trackId==trackId && intent.ids?.recordingMbid==recording &&
            intent.ids?.releaseMbid==release && intent.ids?.releaseGroupMbid==group &&
            intent.title==canonicalTitle && target.query==canonicalQuery &&
            intent.requestedAlbum==album && intent.expectedDurationSeconds==duration &&
            intent.artistCredits==credits &&
            (prepared.mediumNumber==null || prepared.mediumNumber==mediumNumber) &&
            (prepared.trackNumber==null || prepared.trackNumber==trackNumber) &&
            !intent.strictExactRelease &&
            intent.requestedVersion.isEmpty() }
    }
    fun titleFor(target:SoulseekBatchPlan.Entry):String? =
        alternateTitle.takeIf { queryFor(target)!=null }

    fun singleDiscPositionFor(target:SoulseekBatchPlan.Entry):Int? =
        trackNumber.takeIf { mediumNumber==1 &&
            referenceSlots.all { it.medium==1 } && queryFor(target)!=null }

    private data class SlotIdentity(val key:String,val recording:String,val medium:Int,val track:Int,
        val sourceTitle:String)

    fun matchesEdition(edition:A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition):Boolean {
        val slot=edition.slots.singleOrNull { it.sourceTrackKey==sourceTrackKey } ?:return false
        return edition.releaseMbid==release && edition.groupMbid==group &&
            edition.provider==provider && edition.sourceReleaseKey==sourceReleaseKey &&
            snapshot(edition)==referenceSlots &&
            edition.slots.count { it.recordingMbid==recording }==1 &&
            slot.recordingMbid==recording && slot.mediumNumber==mediumNumber &&
            slot.trackNumber==trackNumber
    }

    companion object {
        private fun snapshot(edition:A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition)=
            edition.slots.map { SlotIdentity(it.sourceTrackKey,it.recordingMbid,it.mediumNumber,
                it.trackNumber,it.sourceTitle.orEmpty()) }

        private fun validSlots(slots:List<SlotIdentity>):Boolean {
            fun safeKey(key:String)=key.isNotBlank() && key.length<=180 && !key.any(Char::isISOControl)
            fun safeTitle(title:String)=title.isNotBlank() && title.length<=512 &&
                !title.any(Char::isISOControl) && A0CandidateRank.safeDisplayName(title)==title &&
                A0CandidateRank.tokens(title).isNotEmpty()
            if(slots.size !in 4..64 || slots.any { !safeKey(it.key) || !safeKey(it.recording) ||
                    !safeTitle(it.sourceTitle) || it.medium<=0 || it.track<=0 } ||
                slots.map { it.key }.distinct().size!=slots.size ||
                slots.map { it.recording }.distinct().size!=slots.size)return false
            var medium=1
            var track=1
            for(slot in slots) {
                if(slot.medium==medium+1 && slot.track==1 && track>1) {
                    medium++
                    track=1
                }
                if(slot.medium!=medium || slot.track!=track)return false
                track++
            }
            return true
        }

        // Permit only an ordered reduction of redundant canonical tokens.
        // No new token, reordered unique token or added repetition.
        private fun orderedReduction(canonical:List<String>,alternate:List<String>):Boolean {
            if(alternate.isEmpty() || alternate.size>=canonical.size ||
                alternate.toSet()!=canonical.toSet())return false
            var next=0
            for(word in canonical) {
                if(next<alternate.size && word==alternate[next])next++
            }
            return next==alternate.size
        }

        /** The provider adapter must attach the exact source title to each
         * slot only after verifying the complete crosswalk. Not audio proof. */
        fun fromReconciled(target:SoulseekBatchPlan.Entry,
            edition:A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition,
            sourceTrackKey:String):A0V2VerifiedTitleAlias? {
            val prepared=target.prepared ?:return null
            val intent=prepared.intent
            val ids=intent.ids ?:return null
            val recording=ids.recordingMbid ?:return null
            val release=ids.releaseMbid ?:return null
            val group=ids.releaseGroupMbid ?:return null
            if(!target.canonicalMetadataMatches() || intent.strictExactRelease ||
                intent.requestedVersion.isNotEmpty() || edition.releaseMbid!=release ||
                edition.groupMbid!=group || edition.slots.size !in 4..64 ||
                edition.slots.count { it.recordingMbid==recording }!=1 ||
                edition.slots.singleOrNull { it.sourceTrackKey==sourceTrackKey }?.recordingMbid!=recording)
                return null
            val referenceSlots=snapshot(edition)
            if(!validSlots(referenceSlots))return null
            val slot=edition.slots.singleOrNull { it.sourceTrackKey==sourceTrackKey } ?:return null
            if(slot.mediumNumber<=0 || slot.trackNumber<=0 ||
                (prepared.mediumNumber!=null && prepared.mediumNumber!=slot.mediumNumber) ||
                (prepared.trackNumber!=null && prepared.trackNumber!=slot.trackNumber) ||
                edition.sourceReleaseKey.isBlank() || sourceTrackKey.isBlank() ||
                intent.expectedDurationSeconds==null || intent.artistCredits.isEmpty())return null
            // The alias must be carried by the exact reconciled provider slot.
            // A free-standing caller string is not evidence of provider metadata.
            val sourceTitle=slot.sourceTitle ?:return null
            val alternate=A0CandidateRank.tokens(sourceTitle)
            val aliasWords=alternate.toSet()
            if(edition.slots.count {
                A0CandidateRank.tokens(it.sourceTitle.orEmpty()).toSet()==aliasWords
            }!=1)return null
            val canonical=A0CandidateRank.tokens(intent.title)
            // Never reorder or remove a version descriptor. A richer
            // catalog version contract is required before aliasing such titles.
            val versionWords=setOf("version","ver","live","remix","acoustic","demo",
                "instrumental","karaoke","cover","edit","remaster","remastered",
                "extended","radio","nightcore","slowed","sped","reverb","bootleg")
            if(!orderedReduction(canonical,alternate) ||
                canonical.any { it in versionWords })return null
            val query=com.music.aria.download.SoulseekDownloadRouting.automaticQuery(
                intent.artistCredits.joinToString(" "),sourceTitle,true) ?:return null
            return A0V2VerifiedTitleAlias(target.trackId,recording,release,group,
                intent.title,sourceTitle,query,edition.sourceReleaseKey,sourceTrackKey,edition.provider,
                slot.mediumNumber,slot.trackNumber,target.query,intent.requestedAlbum,
                intent.expectedDurationSeconds,intent.artistCredits.toList(),referenceSlots)
        }
    }
}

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

    // Only explicit leading position markers, not bare numbers embedded
    // in titles, album names or artist names. Unknown position is not a
    // conflict. A wrong position is a contradiction within a canonical
    // release request, not evidence of a different acoustic recording.
    private val simplePosition=Regex("^([0-9]{1,3})[ ._-]+")
    private val discPosition=Regex("^([0-9]{2})[xX]([0-9]{2})[ ._-]+")
    private fun positionEvidence(target:SoulseekBatchPlan.Entry,
        intent:A0CanonicalAcquisitionIntent,filename:String,requireDisc:Boolean):Signal {
        val prepared=target.prepared ?:return Signal.UNKNOWN
        val medium=prepared.mediumNumber?.takeIf { it>0 } ?:return Signal.UNKNOWN
        val track=prepared.trackNumber?.takeIf { it>0 } ?:return Signal.UNKNOWN
        val stem=filename.substringBeforeLast('.')
        val protected=(listOf(intent.title,intent.requestedAlbum.orEmpty())+intent.artistCredits)
            .flatMap(A0CandidateRank::tokens).filter { it.all(Char::isDigit) }
            .flatMap { listOfNotNull(it,it.toIntOrNull()?.toString()) }.toSet()
        fun safe(value:String)=value.toIntOrNull()?.takeIf {
            it in 1..999 && value !in protected && it.toString() !in protected
        }
        discPosition.find(stem)?.let { marker ->
            val disc=safe(marker.groupValues[1]) ?:return Signal.UNKNOWN
            val number=safe(marker.groupValues[2]) ?:return Signal.UNKNOWN
            return if(disc!=medium || number!=track)Signal.CONTRADICTED else Signal.SUPPORTED
        }
        val number=simplePosition.find(stem)?.groupValues?.get(1)?.let(::safe)
            ?:return Signal.UNKNOWN
        return when {
            number!=track -> Signal.CONTRADICTED
            requireDisc -> Signal.UNKNOWN
            else -> Signal.SUPPORTED
        }
    }

    // A translated catalog title may retain the complete original title in
    // parentheses without an explicit language/version suffix. Recognize
    // only a narrowly structured Han-script prefix and an exact parenthetic
    // base. This is a collision signal, NOT a language or alias inference.
    private val hanTitleWithBase=Regex("^([\\u3400-\\u4DBF\\u4E00-\\u9FFF]+(?: +[\\u3400-\\u4DBF\\u4E00-\\u9FFF]+)*) *\\(([^()]+)\\)$")
    private fun parentheticBase(value:String):List<String>? {
        val normalized=java.text.Normalizer.normalize(value.trim(),java.text.Normalizer.Form.NFKC)
        val match=hanTitleWithBase.matchEntire(normalized) ?:return null
        return A0CandidateRank.tokens(match.groupValues[2]).takeIf { it.isNotEmpty() }
    }

    /** A distinct recording with an explicitly named language version or
     * a structured Han title retaining the same base can require a position
     * fence. This only restricts selection: no language, alias or recording
     * equivalence is inferred. The catalog-backed caller supplies the
     * complete independently verified reference; manual queries are unchanged.
     */
    internal fun requiresExplicitPosition(target:SoulseekBatchPlan.Entry,
        siblings:List<SoulseekBatchPlan.Entry>):Boolean {
        val expected=target.prepared?.intent ?:return false
        val ids=expected.ids ?:return false
        if(expected.strictExactRelease || ids.releaseMbid==null || ids.releaseGroupMbid==null ||
            ids.recordingMbid==null || languageVersion(expected.title)!=null ||
            siblings.size !in 3..63)return false
        val seconds=expected.expectedDurationSeconds ?:return false
        val title=A0CandidateRank.tokens(expected.title)
        val translatedBase=parentheticBase(expected.title)
        return siblings.any { sibling ->
            val other=sibling.prepared?.intent ?:return@any false
            val otherIds=other.ids ?:return@any false
            val duration=other.expectedDurationSeconds ?:return@any false
            otherIds.recordingMbid!=null && otherIds.recordingMbid!=ids.recordingMbid &&
                otherIds.releaseMbid==ids.releaseMbid &&
                otherIds.releaseGroupMbid==ids.releaseGroupMbid &&
                other.requestedAlbum==expected.requestedAlbum &&
                other.artistCredits==expected.artistCredits &&
                kotlin.math.abs(duration.toLong()-seconds)<=8L &&
                ((languageVersion(other.title)!=null &&
                    A0CandidateRank.tokens(other.title).dropLast(2)==title) ||
                    (parentheticBase(other.title)==title && translatedBase==null) ||
                    (translatedBase!=null && translatedBase==A0CandidateRank.tokens(other.title)))
        }
    }

    internal fun requiresExplicitDisc(target:SoulseekBatchPlan.Entry,
        siblings:List<SoulseekBatchPlan.Entry>):Boolean {
        if(!requiresExplicitPosition(target,siblings))return false
        val medium=target.prepared?.mediumNumber ?:return true
        // Unknown or different disc in the reference cannot be resolved
        // by a track number alone.
        return siblings.any { it.prepared?.mediumNumber!=medium }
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
        choice:A0ObservedCandidateHandoff.Choice,
        verifiedAlias:A0V2VerifiedTitleAlias?=null,
        requireExplicitPosition:Boolean=false,
        requireExplicitDisc:Boolean=false):A0V2SelectionPolicy.Candidate {
        val claim=choice.claim
        fun rank(query:String)=A0CandidateRank.rank(query,claim.filename,claim.bitrateKbps,
            remotePath=choice.remotePath,format=claim.format,
            declaredDurationSeconds=claim.durationSeconds,
            expectedDurationSeconds=intent.expectedDurationSeconds,
            declaredSampleRateHz=claim.sampleRateHz,declaredBitDepth=claim.bitDepth,
            sizeBytes=claim.sizeBytes,expectedAlbum=intent.requestedAlbum)
        val canonicalRank=rank(target.query)
        val aliasRank=verifiedAlias?.queryFor(target)?.let(::rank)
        // Only rescue a title presentation mismatch. Never discard a
        // canonical artist or version contradiction or accept a noisy alias.
        val aliasUsed=aliasRank!=null &&
            (canonicalRank.titleTermsIncomplete ||
                A0CandidateRank.Warning.IDENTITY_AMBIGUOUS in canonicalRank.warnings) &&
            A0CandidateRank.Warning.ARTIST_CONFLICT !in canonicalRank.warnings &&
            A0CandidateRank.Warning.VERSION_MISMATCH !in canonicalRank.warnings &&
            !aliasRank.titleTermsIncomplete && !aliasRank.artistCreditIncomplete &&
            aliasRank.warnings.none { it in setOf(A0CandidateRank.Warning.IDENTITY_AMBIGUOUS,
                A0CandidateRank.Warning.ARTIST_CONFLICT,A0CandidateRank.Warning.VERSION_MISMATCH) }
        val ranked=if(aliasUsed)checkNotNull(aliasRank) else canonicalRank
        val ambiguous=A0CandidateRank.Warning.IDENTITY_AMBIGUOUS in ranked.warnings
        val unsafe=claim.filename.any { it.isISOControl() } ||
            choice.remotePath.any { it.isISOControl() } ||
            A0CandidateRank.safeDisplayName(claim.filename)!=claim.filename ||
            A0CandidateRank.safeDisplayName(choice.remotePath)!=choice.remotePath
        val position=positionEvidence(target,intent,claim.filename,requireExplicitDisc)
        val title=when {
            unsafe || ranked.titleTermsIncomplete -> Signal.CONTRADICTED
            ambiguous || (requireExplicitPosition && position!=Signal.SUPPORTED) -> Signal.UNKNOWN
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
        val release=when {
            position==Signal.CONTRADICTED -> Signal.CONTRADICTED
            else -> when(context.status) {
            A0CanonicalAlbumPolicy.Status.MATCHING_CLAIM_UNVERIFIED,
            A0CanonicalAlbumPolicy.Status.UNCONSTRAINED -> Signal.SUPPORTED
            else -> Signal.UNKNOWN
            }
        }
        // No inferred alias, stripped track number, generic folder or
        // corroboration-only label can authorize the encode experiment.
        val explicit=intent.requestedAlbum!=null && !unsafe && !aliasUsed &&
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
