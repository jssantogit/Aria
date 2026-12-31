package com.music.aria.data.catalog.metadata

import java.util.UUID
import com.music.aria.ui.CatalogDecisionTrace
import com.music.aria.ui.CatalogEditorialSurface
import com.music.aria.data.providers.BuiltInProviderKeys

/**
 * Evidence supplied by the exact-recording lookup adapter. Release-group identity
 * comes from the same official release whose non-data track membership was proved.
 * This contract does not itself grant metadata or playback.
 */
internal data class MusicBrainzShardCurrentProof(
    val recordingMbid: UUID,
    val title: String?,
    val artistDisplay: String?,
    val orderedArtistMbids: List<UUID>?,
    val currentTag: MusicBrainzRecordingTagEvidence?,
    val isVideo: Boolean?,
    val officialAudioRelease: UUID?,
    /** Start of the exact Recording lookup that supplied this proof; 0 only for legacy test fixtures. */
    val observedAtEpochSeconds: Long = 0L,
    val officialAudioReleaseGroup: UUID? = null,
    val officialAudioReleaseGroupPrimaryType: String? = null,
    val recordingDurationMs: Long? = null,
    val recordingIsrc: String? = null,
)

internal sealed interface MusicBrainzShardLookup {
    data class Observed(val proof: MusicBrainzShardCurrentProof) : MusicBrainzShardLookup
    data object Unavailable : MusicBrainzShardLookup
}

internal data class MusicBrainzShardRevalidatedCandidate(
    val candidate: MusicBrainzCompactCandidate,
    val title: String,
    val artistDisplay: String,
    val currentNetVotes: Int,
    val officialAudioRelease: UUID,
    /** Time the exact Recording/tag/credit/audio evidence was observed, not the session's first attempt. */
    val observedAtEpochSeconds: Long = 0L,
    val officialAudioReleaseGroup: UUID? = null,
    val officialAudioReleaseGroupPrimaryType: String? = null,
    val recordingDurationMs: Long? = null,
    val recordingIsrc: String? = null,
)

internal enum class MusicBrainzShardResolutionStatus {
    TARGET_REACHED, TARGET_REACHED_WITH_GAPS, CANDIDATES_EXHAUSTED,
    LOOKUP_BUDGET_EXHAUSTED, PARTIAL_SOURCE, NOT_AUTHORIZED, STALE_OR_FUTURE, IN_PROGRESS,
}

internal data class MusicBrainzShardResolution(
    val status: MusicBrainzShardResolutionStatus,
    val candidates: List<MusicBrainzShardRevalidatedCandidate>,
    val attemptedLookups: Int,
    val unavailableLookups: Int,
    val rejectedEvidence: Int,
    val minimumDistinctArtists: Int = 0,
    val supplementalRecordingMbids: Set<UUID> = emptySet(),
) {
    val distinctArtistCount: Int
        get() = candidates.asSequence().flatMap { it.candidate.orderedArtistMbids.asSequence() }.toSet().size
    val artistDiversityFloorReached: Boolean
        get() = minimumDistinctArtists == 0 || distinctArtistCount >= minimumDistinctArtists
    val releaseGroupProofCount: Int
        get() = candidates.count { it.officialAudioReleaseGroup != null &&
            it.officialAudioReleaseGroupPrimaryType in setOf("Album", "EP", "Single") }
    val distinctReleaseGroupCount: Int
        get() = candidates.mapNotNull { it.officialAudioReleaseGroup }.toSet().size
    val distinctAlbumGroupCount: Int
        get() = candidates.asSequence()
            .filter { it.officialAudioReleaseGroupPrimaryType == "Album" }
            .mapNotNull { it.officialAudioReleaseGroup }.toSet().size
}

/**
 * Research-only bounded resolver. Consumes a successfully verified shard, not
 * a raw file. No production call sites, storage, playback or metadata grant.
 * The supplied lookup must itself use the real provider authorization and
 * shared rate limiter. No retries and no calls after revocation.
 */
internal suspend fun resolveMusicBrainzCompactShard(
    verified: MusicBrainzCompactShardRead.Available,
    limit: Int,
    maxLookups: Int,
    maxAgeSeconds: Long,
    clock: () -> Long,
    isAuthorized: () -> Boolean,
    onProgress: (suspend (MusicBrainzShardResolution) -> Unit)? = null,
    supplementalRecordingMbids: Set<UUID> = emptySet(),
    lookup: suspend (UUID) -> MusicBrainzShardLookup,
): MusicBrainzShardResolution {
    val shard = verified.shard
    require(limit in 1..minOf(24, shard.descriptor.target))
    require(maxLookups in 1..48 && maxAgeSeconds >= 0L)
    val trace = CatalogDecisionTrace.begin(BuiltInProviderKeys.MUSICBRAINZ, CatalogEditorialSurface.GENRE, "shard_proof", shard.descriptor.exactTag)
    trace?.event("shard", "input", shard.candidates.size, counts = mapOf("targetCount" to limit, "lookupBudget" to maxLookups))
    val diversityFloor = minOf(8,limit)
    val remaining = shard.candidates.toMutableList()
    val accepted = mutableListOf<MusicBrainzShardRevalidatedCandidate>()
    val acceptedLeadCounts = mutableMapOf<UUID, Int>()
    val seenArtists = mutableSetOf<UUID>()
    val nilUuid = UUID(0L, 0L)
    var attempted = 0
    var unavailable = 0
    var rejected = 0
    val supplementalAccepted = mutableSetOf<UUID>()
    var supplementalAttempts = 0
    // Keep the legacy quota and lookups first. Additional approved candidates
    // must already be members of this signed shard and use remaining budget.
    val supplementalLimit = minOf(8, 24 - limit)
    fun accessFailure(now: Long): MusicBrainzShardResolutionStatus? {
        if (!isAuthorized()) return MusicBrainzShardResolutionStatus.NOT_AUTHORIZED
        val snapshot = shard.descriptor.snapshotEpochSeconds
        if (now < 0L || snapshot < 0L || snapshot > now || now - snapshot > maxAgeSeconds)
            return MusicBrainzShardResolutionStatus.STALE_OR_FUTURE
        return null
    }
    fun blocked(status: MusicBrainzShardResolutionStatus): MusicBrainzShardResolution {
        trace?.event("shard", status.name, attempted, 0, counts = mapOf(
            "unavailableLookups" to unavailable,"rejectedEvidence" to rejected,
            "artistFloor" to diversityFloor,"artistFloorReached" to 0,
        ))
        return MusicBrainzShardResolution(status, emptyList(), attempted, unavailable, rejected, diversityFloor)
    }

    fun canSupplement() = supplementalAttempts < supplementalLimit &&
        remaining.any { it.recordingMbid in supplementalRecordingMbids }

    while (remaining.isNotEmpty() && attempted < maxLookups &&
        (accepted.size < limit || canSupplement())
    ) {
        accessFailure(clock())?.let { return blocked(it) }
        // Until the eight-artist floor is reached, choose the highest-vote
        // candidate that adds at least one new credited artist. This may step
        // into a lower complete vote tier rather than fill the shelf with
        // duplicate artists. Once the floor is reached, normal vote-first
        // ordering resumes. Failed/rejected lookups never consume diversity.
        val voteOrder = compareByDescending<MusicBrainzCompactCandidate> { it.netVotes }
            .thenBy { acceptedLeadCounts[it.orderedArtistMbids.first()] ?: 0 }
            .thenByDescending { row -> row.orderedArtistMbids.distinct().count { it !in seenArtists } }
            .thenBy { it.recordingMbid.toString() }
        val supplementing = accepted.size >= limit
        val pool = if (supplementing) remaining.filter { it.recordingMbid in supplementalRecordingMbids }
            else remaining
        val diversityCandidates = if (seenArtists.size < diversityFloor)
            pool.filter { candidate -> candidate.orderedArtistMbids.any { it !in seenArtists } }
        else emptyList()
        val chosen = (diversityCandidates.ifEmpty { pool }).minWithOrNull(voteOrder) ?: break
        remaining.remove(chosen)
        attempted++
        if (supplementing) supplementalAttempts++
        // Cancellation and unexpected adapter exceptions propagate. Only an
        // explicitly classified upstream failure is treated as unavailable.
        val observation = lookup(chosen.recordingMbid)
        val completedAt = clock()
        accessFailure(completedAt)?.let { return blocked(it) }
        when (observation) {
            MusicBrainzShardLookup.Unavailable -> {
                unavailable++
                trace?.event("candidate", "upstream_unavailable", 1, 0, candidate = chosen.recordingMbid.toString())
            }
            is MusicBrainzShardLookup.Observed -> {
                val p = observation.proof
                val tag = p.currentTag
                val release = p.officialAudioRelease
                val title = p.title
                val artistDisplay = p.artistDisplay
                val observedAt = if (p.observedAtEpochSeconds == 0L) completedAt
                    else p.observedAtEpochSeconds
                val rejection = when {
                    observedAt < shard.descriptor.snapshotEpochSeconds || observedAt > completedAt -> "invalid_proof_time"
                    p.recordingMbid != chosen.recordingMbid -> "recording_identity_conflict"
                    title.isNullOrBlank() || !canonicalStreamingTitleIsSafe(title) -> "invalid_title"
                    artistDisplay.isNullOrBlank() -> "missing_display_credit"
                    p.orderedArtistMbids != chosen.orderedArtistMbids -> "artist_credit_conflict"
                    tag == null || tag.tag != shard.descriptor.exactTag || tag.netVotes <= 0 -> "genre_proof_rejected"
                    p.isVideo != false -> "video_or_unknown_media"
                    release == null || release == nilUuid -> "official_audio_release_unproved"
                    p.officialAudioReleaseGroup == null || p.officialAudioReleaseGroup == nilUuid ||
                        p.officialAudioReleaseGroupPrimaryType !in setOf("Album", "EP", "Single") ->
                        "official_release_group_identity_unproved"
                    else -> null
                }
                if (rejection != null) {
                    rejected++
                    trace?.event("candidate", rejection, 1, 0, candidate = chosen.recordingMbid.toString())
                    continue
                }
                // Kotlin cannot infer the original non-null proof predicates from the reason string.
                val acceptedTitle = requireNotNull(title)
                val acceptedArtist = requireNotNull(artistDisplay)
                val acceptedTag = requireNotNull(tag)
                val acceptedRelease = requireNotNull(release)
                val acceptedReleaseGroup = p.officialAudioReleaseGroup
                val acceptedReleaseGroupType = p.officialAudioReleaseGroupPrimaryType
                trace?.event("candidate", "verified", 1, 1, candidate = chosen.recordingMbid.toString())
                // Snapshot vote and current vote are distinct observations.
                // A changed positive count does not rewrite the signed tier.
                accepted += MusicBrainzShardRevalidatedCandidate(
                    chosen, acceptedTitle.trim(), acceptedArtist.trim(), acceptedTag.netVotes, acceptedRelease,
                    observedAt, acceptedReleaseGroup, acceptedReleaseGroupType,
                    p.recordingDurationMs, p.recordingIsrc,
                )
                if (supplementing) supplementalAccepted += chosen.recordingMbid
                val lead = chosen.orderedArtistMbids.first()
                acceptedLeadCounts[lead] = (acceptedLeadCounts[lead] ?: 0) + 1
                seenArtists.addAll(chosen.orderedArtistMbids)
                if ((accepted.size < limit || (attempted < maxLookups && canSupplement())) &&
                    onProgress != null
                ) {
                    accessFailure(clock())?.let { return blocked(it) }
                    onProgress(MusicBrainzShardResolution(MusicBrainzShardResolutionStatus.IN_PROGRESS,
                        accepted.toList(), attempted, unavailable, rejected, diversityFloor,
                        supplementalAccepted.toSet()))
                }
            }
        }
    }
    accessFailure(clock())?.let { return blocked(it) }
    val status = when {
        accepted.size >= limit && unavailable > 0 -> MusicBrainzShardResolutionStatus.TARGET_REACHED_WITH_GAPS
        accepted.size >= limit -> MusicBrainzShardResolutionStatus.TARGET_REACHED
        unavailable > 0 -> MusicBrainzShardResolutionStatus.PARTIAL_SOURCE
        remaining.isNotEmpty() -> MusicBrainzShardResolutionStatus.LOOKUP_BUDGET_EXHAUSTED
        else -> MusicBrainzShardResolutionStatus.CANDIDATES_EXHAUSTED
    }
    trace?.event("shard", status.name, attempted, accepted.size, counts = mapOf(
        "unavailableLookups" to unavailable,"rejectedEvidence" to rejected,
        "distinctArtists" to seenArtists.size,"artistFloor" to diversityFloor,
        "artistFloorReached" to if (seenArtists.size >= diversityFloor) 1 else 0,
    ))
    return MusicBrainzShardResolution(status, accepted.toList(), attempted, unavailable, rejected, diversityFloor,
        supplementalAccepted.toSet())
}
