package com.music.aria.acquisition.a0

import com.music.aria.download.SoulseekBatchPlan
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Per-canonical-slot candidate decision over the SAME observed offers used
 * by the manual selector. Every sibling track is rescored independently:
 * the preflight attached to a Choice belongs to its ORIGINAL search, and
 * must never be recycled as proof for another song in a release.
 *
 * This class is a read-only recommendation, not an automatic P/F instruction.
 * Paths, peers and file names never enter its public diagnostics/toString.
 */
internal object A0AutoCandidateSelectionPolicy {
    enum class Status { PROVISIONAL, MANUAL_REVIEW }
    enum class TieResolution { NONE, FIRST_READY }
    enum class Reason {
        INVALID_TARGET, INCOMPLETE_SAMPLE, CONTRADICTORY_SOURCE,
        NO_STRONG_CANDIDATE, AMBIGUOUS_EDITION, NO_READY_SOURCE,
    }
    /** Each candidate contributes to ONE first-failing gate and one subtype. */
    enum class RankReject {
        MISSING_TERMS, ARTIST_CONFLICT, IDENTITY_AMBIGUOUS,
        VERSION_MISMATCH, SCORE_BELOW_THRESHOLD,
    }
    data class RejectionDetails(
        val rank:Map<RankReject,Int> = emptyMap(),
        val preflight:Map<A0CandidatePreflight.Reason,Int> = emptyMap(),
        val album:Map<A0CanonicalAlbumPolicy.Reason,Int> = emptyMap(),
        val quality:Map<A0DownloadQualityPolicy.Reason,Int> = emptyMap(),
        val missingTitleTerms:Int=0,
        val missingArtistCredit:Int=0,
        val artistCreditGaps:Map<A0CandidateRank.ArtistCreditGap,Int> = emptyMap(),
    ) {
        /** Enum names and bounded aggregate counts ONLY, no peer metadata. */
        fun summary():String {
            fun <E:Enum<E>> render(values:Map<E,Int>):String =
                values.entries.sortedBy { it.key.name }
                    .joinToString(",") { "${it.key.name}:${it.value.coerceIn(0,512)}" }
                    .ifEmpty { "NONE" }
            return "rank_detail=${render(rank)}" +
                " rank_missing_title=${missingTitleTerms.coerceIn(0,512)}" +
                " rank_missing_artist=${missingArtistCredit.coerceIn(0,512)}" +
                " rank_artist_gap=${render(artistCreditGaps)}" +
                " preflight_detail=${render(preflight)}" +
                " album_detail=${render(album)}" +
                " quality_detail=${render(quality)}"
        }
    }

    /** Names of differing fields only; never peer/file metadata values. */
    enum class ClaimDifference {
        BYTE_SIZE, CODEC, DURATION, BITRATE, SAMPLE_RATE, BIT_DEPTH, FILENAME,
    }

    /** Aggregates cannot prove two masters identical. Do not log file sizes or peers. */
    data class AmbiguityEvidence(
        val clusterCount:Int,
        val leadingSources:Int,
        val competingSources:Int,
        val scoreGap:Int,
        val distinctByteSizes:Int,
        val leadingClaimDifferences:Set<ClaimDifference> = emptySet(),
    )

    /** Exclusive first-failing-stage counts; sanitized, no source identifiers. */
    data class Funnel(
        val rankRejected:Int=0,
        val preflightRejected:Int=0,
        val albumRejected:Int=0,
        val qualityRejected:Int=0,
    )

    class Decision(
        val status:Status,
        val reason:Reason?,
        /** Internal read-only handles, equivalent declared metadata only. */
        val sequentialAlternatives:List<A0ObservedCandidateHandoff.Choice>,
        val examined:Int,
        val eligible:Int,
        val funnel:Funnel=Funnel(),
        val ambiguity:AmbiguityEvidence?=null,
        val rejectionDetails:RejectionDetails=RejectionDetails(),
        /** Aggregate only: never expose the chosen peer/path in diagnostics. */
        val tieResolution:TieResolution=TieResolution.NONE,
        val tieGroups:Int=0,
        /** Only for a proven pre-acceptance transport failure; these fully
         * vetted sources share the same top rank but NOT the same file claim. */
        val preByteFallbacks:List<A0ObservedCandidateHandoff.Choice> = emptyList(),
    ) {
        val canTransfer:Boolean get()=false
        /** At least one offer passed identity, album and preflight, but none
         * satisfied the selected quality. This never relaxes the quality gate. */
        val blockedByRequestedQuality:Boolean get() =
            reason == Reason.NO_STRONG_CANDIDATE && eligible == 0 &&
                funnel.qualityRejected > 0
        override fun toString()="AutoCandidateDecision(status=$status, reason=$reason)"
    }
    private fun review(
        reason:Reason,examined:Int=0,eligible:Int=0,funnel:Funnel=Funnel(),
        details:RejectionDetails=RejectionDetails(),
    )=Decision(Status.MANUAL_REVIEW,reason,emptyList(),examined,eligible,
        funnel,rejectionDetails=details)

    private data class Eligible(
        val choice:A0ObservedCandidateHandoff.Choice,
        val rank:Int,
    )

    /**
     * One peer may write "01 Artist - Title.flac", while another uses
     * "Artist - Title.flac". ONLY this numbering difference may be ignored:
     * identical advertised byte size, codec, bit properties and duration
     * are mandatory. This does NOT authenticate the recording/master.
     * Different explicit track numbers (01 vs 02) remain distinct.
     */
    private fun sameNumberedTrackClaim(
        a:A0CandidateClaimClusters.Claim,
        b:A0CandidateClaimClusters.Claim,
    ):Boolean {
        if(a.format!=b.format || a.sizeBytes!=b.sizeBytes ||
            a.bitrateKbps!=b.bitrateKbps ||
            a.durationSeconds!=b.durationSeconds ||
            a.sampleRateHz!=b.sampleRateHz ||
            a.bitDepth!=b.bitDepth)return false
        val number=Regex("^([0-9]{1,3})[ ._-]+")
        fun label(name:String):Pair<String?,String> {
            val normalized=Normalizer.normalize(name,Normalizer.Form.NFKC)
                .trim().lowercase(Locale.ROOT)
            val match=number.find(normalized)
            val prefix=match?.groupValues?.get(1)
            return prefix to if(match!=null)normalized.substring(match.value.length)
                else normalized
        }
        val first=label(a.filename)
        val second=label(b.filename)
        return first.second==second.second &&
            (first.first==second.first ||
                first.first==null || second.first==null)
    }
    private val supported=setOf(
        A0CanonicalAcquisitionIntent.Codec.MP3,
        A0CanonicalAcquisitionIntent.Codec.FLAC,
        A0CanonicalAcquisitionIntent.Codec.PCM_WAV,
        A0CanonicalAcquisitionIntent.Codec.AAC_ADTS,
        A0CanonicalAcquisitionIntent.Codec.OPUS,
        A0CanonicalAcquisitionIntent.Codec.VORBIS,
    )
    private fun codec(format:String)=when(format.lowercase(Locale.ROOT)) {
        "mp3" -> A0CanonicalAcquisitionIntent.Codec.MP3
        "flac" -> A0CanonicalAcquisitionIntent.Codec.FLAC
        "wav" -> A0CanonicalAcquisitionIntent.Codec.PCM_WAV
        "aac" -> A0CanonicalAcquisitionIntent.Codec.AAC_ADTS
        "opus" -> A0CanonicalAcquisitionIntent.Codec.OPUS
        "ogg" -> A0CanonicalAcquisitionIntent.Codec.VORBIS
        else -> null
    }

    /** Optional in-memory audit of the actual first-failing gate. No production logging. */
    data class CandidateAudit(
        val score:Int,val match:A0CandidateRank.Match,
        val warnings:List<A0CandidateRank.Warning>,
        val stage:String,val reason:String,
        val preflight:String="NOT_EVALUATED",
        val album:String="NOT_EVALUATED",
        val quality:String="NOT_EVALUATED",
        val albumShape:String="NOT_EVALUATED",
    )
    fun preview(
        target:SoulseekBatchPlan.Entry,
        observed:List<A0ObservedCandidateHandoff.Choice>,
        profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        reliability:A0PeerReliabilityEvidence=A0PeerReliabilityEvidence(),
        sampleTruncated:Boolean=false,
        /** The coordinator may first attempt unique release-cohesion evidence. */
        resolveExactTies:Boolean=true,
        onAudit:((A0ObservedCandidateHandoff.Choice,CandidateAudit)->Unit)?=null,
    ):Decision {
        val parts=target.query.split(Regex("\\s+[-–—]\\s+"),limit=2)
        val expected=target.durationSeconds
        if(!target.canonicalMetadataMatches() || !target.matchesQuality(profile) ||
            target.trackId.isBlank() || target.trackId.length>180 ||
            parts.size!=2 || parts.any { it.isBlank() } ||
            A0ReleaseDiscoveryShadowAdapter.titleTokens(target.query).isEmpty() ||
            expected==null || expected !in 15..7200)
            return review(Reason.INVALID_TARGET)
        // The collector and multi-search cache are both bounded. Silently
        // ignoring the tail could turn an ambiguous population into one winner.
        if(sampleTruncated || observed.size>512)
            return review(Reason.INCOMPLETE_SAMPLE,observed.size)
        val seen=HashMap<Pair<String,String>,A0CandidateClaimClusters.Claim>()
        for(choice in observed) {
            val id=choice.peerUsername to choice.remotePath
            val previous=seen.putIfAbsent(id,choice.claim)
            if(previous!=null && !A0CandidateClaimClusters.sameClaim(
                    previous,choice.claim))
                return review(Reason.CONTRADICTORY_SOURCE,observed.size)
        }
        val artist=parts[0]
        var rankRejected=0
        var rankMissingTitle=0
        var rankMissingArtist=0
        var preflightRejected=0
        var albumRejected=0
        var qualityRejected=0
        val rankReasons=mutableMapOf<RankReject,Int>()
        val artistCreditGapReasons=
            mutableMapOf<A0CandidateRank.ArtistCreditGap,Int>()
        val preflightReasons=mutableMapOf<A0CandidatePreflight.Reason,Int>()
        val albumReasons=mutableMapOf<A0CanonicalAlbumPolicy.Reason,Int>()
        val qualityReasons=mutableMapOf<A0DownloadQualityPolicy.Reason,Int>()
        fun <E:Enum<E>> increment(map:MutableMap<E,Int>,key:E) {
            map[key]=(map[key] ?: 0)+1
        }
        val strong=observed.mapNotNull { choice ->
            val claim=choice.claim
            val ext=claim.format.lowercase(Locale.ROOT)
            val ranked=A0CandidateRank.rank(
                target.query,claim.filename,claim.bitrateKbps,
                remotePath=choice.remotePath,format=ext,
                declaredDurationSeconds=claim.durationSeconds,
                expectedDurationSeconds=expected,
                declaredSampleRateHz=claim.sampleRateHz,
                declaredBitDepth=claim.bitDepth,
                sizeBytes=claim.sizeBytes,
                expectedAlbum=target.album
            )
            var albumShape="NOT_EVALUATED"
            fun audit(stage:String,reason:String,preflight:String="NOT_EVALUATED",
                album:String="NOT_EVALUATED",quality:String="NOT_EVALUATED") {
                if(onAudit!=null)try {
                    onAudit(choice,CandidateAudit(ranked.score,ranked.match,ranked.warnings,
                        stage,reason,preflight,album,quality,albumShape))
                }catch(_:Exception){}
            }
            if(ranked.match!=A0CandidateRank.Match.ALL_TERMS ||
                ranked.score<65 ||
                A0CandidateRank.Warning.ARTIST_CONFLICT in ranked.warnings ||
                A0CandidateRank.Warning.IDENTITY_AMBIGUOUS in ranked.warnings ||
                A0CandidateRank.Warning.VERSION_MISMATCH in ranked.warnings) {
                rankRejected++
                if(ranked.match!=A0CandidateRank.Match.ALL_TERMS) {
                    if(ranked.titleTermsIncomplete)rankMissingTitle++
                    if(ranked.artistCreditIncomplete) {
                        rankMissingArtist++
                        if(ranked.artistCreditGap!=
                            A0CandidateRank.ArtistCreditGap.NONE)
                            increment(artistCreditGapReasons,ranked.artistCreditGap)
                    }
                }
                val why=when {
                    ranked.match!=A0CandidateRank.Match.ALL_TERMS ->
                        RankReject.MISSING_TERMS
                    A0CandidateRank.Warning.ARTIST_CONFLICT in ranked.warnings ->
                        RankReject.ARTIST_CONFLICT
                    A0CandidateRank.Warning.IDENTITY_AMBIGUOUS in ranked.warnings ->
                        RankReject.IDENTITY_AMBIGUOUS
                    A0CandidateRank.Warning.VERSION_MISMATCH in ranked.warnings ->
                        RankReject.VERSION_MISMATCH
                    else -> RankReject.SCORE_BELOW_THRESHOLD
                }
                increment(rankReasons,why)
                audit("RANK_REJECTED",why.name)
                return@mapNotNull null
            }
            val preflight=A0CandidatePreflight.assess(
                target.query,ranked,claim.bitrateKbps,
                claim.durationSeconds,expected,ext,claim.sizeBytes,
                claim.sampleRateHz,claim.bitDepth)
            if(preflight.confidence!=A0CandidatePreflight.Confidence.STRONG) {
                preflightRejected++
                preflight.reasons.firstOrNull()?.let { increment(preflightReasons,it) }
                audit("PREFLIGHT_REJECTED",preflight.reasons.joinToString(",") { it.name },preflight.confidence.name)
                return@mapNotNull null
            }
            val directory=choice.remotePath.replace('\\','/')
                .substringBeforeLast('/',"")
            val folder=directory.substringAfterLast('/',"")
            val albumTarget=A0CanonicalAlbumPolicy.Target(
                target.album,
                // A directly observed native catalog edition supplies the requested
                // identity; the peer's album folder remains a provisional claim.
                // Never require the peer to authenticate an MBID it cannot supply.
                exactReleaseMbid=target.prepared?.intent?.takeIf {
                    it.strictExactRelease && !target.directMusicBrainzSource
                }?.ids?.releaseMbid,
                expectedArtist=artist)
            fun assessFolder(name:String)=A0CanonicalAlbumPolicy.assess(
                albumTarget,A0CanonicalAlbumPolicy.Claim(name,
                    A0CanonicalAlbumPolicy.ClaimSource.DIRECTORY_HINT))
            val nearest=assessFolder(folder)
            // Only one level of generic audio-format/disc folders may be
            // ignored, and ONLY when the immediate parent names the exact
            // requested release. Never promote an unrelated album, an
            // artist-only folder or a composite/remastered edition.
            val parentUsed=nearest.reason==
                A0CanonicalAlbumPolicy.Reason.ALBUM_HINT_GENERIC &&
                '/' in directory
            val evaluatedFolder=if(parentUsed)
                directory.substringBeforeLast('/').substringAfterLast('/')
            else folder
            val album=if(parentUsed)assessFolder(evaluatedFolder) else nearest
            if(onAudit!=null)albumShape=(if(parentUsed)"PARENT:" else "LEAF:")+
                A0CanonicalAlbumPolicy.diagnosticShape(albumTarget,
                    A0CanonicalAlbumPolicy.Claim(evaluatedFolder,
                        A0CanonicalAlbumPolicy.ClaimSource.DIRECTORY_HINT))
            if(album.status !in setOf(
                    A0CanonicalAlbumPolicy.Status.UNCONSTRAINED,
                    A0CanonicalAlbumPolicy.Status.MATCHING_CLAIM_UNVERIFIED)) {
                albumRejected++
                increment(albumReasons,album.reason)
                audit("ALBUM_REJECTED",album.reason.name,preflight.confidence.name,album.status.name)
                return@mapNotNull null
            }
            val quality=A0DownloadQualityPolicy.evaluate(
                profile,
                A0DownloadQualityPolicy.Offer(
                    codec(ext),ext,claim.bitrateKbps,
                    claim.sampleRateHz,claim.bitDepth),
                supported)
            if(quality.status!=
                A0DownloadQualityPolicy.Status.COMPATIBLE_CLAIM_UNVERIFIED) {
                qualityRejected++
                increment(qualityReasons,quality.reason)
                audit("QUALITY_REJECTED",quality.reason.name,preflight.confidence.name,album.status.name,quality.status.name)
                return@mapNotNull null
            }
            audit("ELIGIBLE","ALL_GATES_PASSED",preflight.confidence.name,album.status.name,quality.status.name)
            Eligible(choice,ranked.score)
        }
        val funnel=Funnel(rankRejected,preflightRejected,albumRejected,qualityRejected)
        val details=RejectionDetails(rankReasons.toMap(),preflightReasons.toMap(),
            albumReasons.toMap(),qualityReasons.toMap(),
            missingTitleTerms=rankMissingTitle,missingArtistCredit=rankMissingArtist,
            artistCreditGaps=artistCreditGapReasons.toMap())
        if(strong.isEmpty())return review(
            Reason.NO_STRONG_CANDIDATE,observed.size,funnel=funnel,details=details)
        // Exact equality of peer claims is not proof of actual equal audio.
        // It only limits which alternate connections may be considered.
        val clusters=mutableListOf<MutableList<Eligible>>()
        for(candidate in strong) {
            // Equivalence must hold against EVERY member. An unnumbered
            // filename cannot bridge conflicting explicit track numbers
            // (e.g. 01 and 02), otherwise the result is order-dependent.
            val group=clusters.firstOrNull { members ->
                members.all { existing ->
                    A0CandidateClaimClusters.sameClaim(
                        existing.choice.claim,candidate.choice.claim) ||
                        sameNumberedTrackClaim(
                            existing.choice.claim,candidate.choice.claim)
                }
            }
            if(group==null)clusters.add(mutableListOf(candidate))
            else group.add(candidate)
        }
        val rankedGroups=clusters.sortedWith(
            compareByDescending<List<Eligible>> { it.maxOf { e -> e.rank } }
                .thenBy { it.first().choice.claim.filename.lowercase(Locale.ROOT) })
        val topRank=rankedGroups.first().maxOf { it.rank }
        val runnerRank=rankedGroups.getOrNull(1)?.maxOf { it.rank }
        val gap=if(runnerRank==null)Int.MAX_VALUE else topRank-runnerRank
        val exactTie=runnerRank!=null && gap==0
        // A near tie is NOT an exact tie: a rank difference of 1..11
        // continues to require review or a uniquely coherent release.
        if(rankedGroups.size>1 && gap<12 &&
            (!exactTie || !resolveExactTies)) {
            val first=rankedGroups[0].first().choice.claim
            val second=rankedGroups[1].first().choice.claim
            val differences=buildSet {
                if(first.sizeBytes!=second.sizeBytes)add(ClaimDifference.BYTE_SIZE)
                if(first.format!=second.format)add(ClaimDifference.CODEC)
                if(first.durationSeconds!=second.durationSeconds)
                    add(ClaimDifference.DURATION)
                if(first.bitrateKbps!=second.bitrateKbps)
                    add(ClaimDifference.BITRATE)
                if(first.sampleRateHz!=second.sampleRateHz)
                    add(ClaimDifference.SAMPLE_RATE)
                if(first.bitDepth!=second.bitDepth)
                    add(ClaimDifference.BIT_DEPTH)
                if(!first.filename.equals(second.filename,ignoreCase=true))
                    add(ClaimDifference.FILENAME)
            }
            val evidence=AmbiguityEvidence(
                clusterCount=rankedGroups.size,
                leadingSources=rankedGroups[0].size,
                competingSources=rankedGroups[1].size,
                scoreGap=gap,
                distinctByteSizes=strong.map { it.choice.claim.sizeBytes }
                    .distinct().size,
                leadingClaimDifferences=differences,
            )
            return Decision(Status.MANUAL_REVIEW,Reason.AMBIGUOUS_EDITION,
                emptyList(),observed.size,strong.size,funnel,evidence,details)
        }

        // User preference for the explicit auto-download opt-in: when
        // independently eligible claims have EXACTLY the same top score,
        // take the FIRST observed READY claim. This is not authentication
        // of edition/master. Never mix non-equivalent peers as retries.
        val topGroups=if(exactTie)rankedGroups.filter {
            it.maxOf { candidate -> candidate.rank }==topRank
        } else emptyList()
        val firstReady=if(exactTie)strong.firstOrNull { candidate ->
            candidate.rank==topRank &&
                candidate.choice.peerAvailability.tier==A0PeerAvailability.Tier.READY &&
                topGroups.any { candidate in it }
        } else null
        val leading=if(exactTie)topGroups.firstOrNull { group ->
            firstReady!=null && firstReady in group
        } ?: return review(Reason.NO_READY_SOURCE,observed.size,strong.size,
            funnel,details) else rankedGroups[0]
        // Only a peer claiming a currently free slot with acceptable queue/
        // speed evidence may be provisionally preferred for unattended use.
        val ready=leading.filter {
            it.choice.peerAvailability.tier==A0PeerAvailability.Tier.READY
        }
        if(ready.isEmpty())
            return review(Reason.NO_READY_SOURCE,observed.size,strong.size,funnel,details)
        val ordered=reliability.sequentialFallbacks(
            ready.map { A0PeerReliabilityEvidence.Alternative(
                it.choice.peerUsername,"same-claim",it.choice.peerAvailability.tier,
                queueLength=it.choice.peerAvailability.queueLength,
                speedKiBps=it.choice.peerAvailability.speedKiBps) },
            claimKey="same-claim",failedPeers=emptySet(),maxPeers=3)
        val alternatives=ordered.mapNotNull { peer ->
            ready.firstOrNull { it.choice.peerUsername==peer }?.choice
        }
        val handles=if(firstReady==null)alternatives else
            (listOf(firstReady.choice)+alternatives.filter {
                it.peerUsername!=firstReady.choice.peerUsername
            }).take(3)
        if(handles.isEmpty())
            return review(Reason.NO_READY_SOURCE,observed.size,strong.size,funnel,details)
        val preByteBackups=if(exactTie)strong.asSequence()
            .filter { candidate ->
                candidate.rank==topRank &&
                    candidate.choice.peerAvailability.tier==A0PeerAvailability.Tier.READY &&
                    topGroups.any { group -> group !== leading && candidate in group }
            }.map { it.choice }
            .filterNot { choice -> handles.any { it.peerUsername==choice.peerUsername } }
            .distinctBy { it.peerUsername to it.remotePath }
            .take((3-handles.size).coerceAtLeast(0))
            .toList() else emptyList()
        return Decision(Status.PROVISIONAL,null,handles,observed.size,strong.size,
            funnel,rejectionDetails=details,
            tieResolution=if(exactTie)TieResolution.FIRST_READY else TieResolution.NONE,
            tieGroups=topGroups.size,preByteFallbacks=preByteBackups)
    }
}
