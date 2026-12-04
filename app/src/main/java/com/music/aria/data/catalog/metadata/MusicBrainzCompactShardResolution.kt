package com.music.aria.data.catalog.metadata

import java.util.UUID

/**
 * Evidence supplied by a future exact-recording lookup adapter. In particular,
 * officialAudioRelease must be proved from the SAME recording's official audio
 * edition, and currentTag must come from that recording's exact positive tag.
 * This contract does not implement or authorize that adapter.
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
)

internal enum class MusicBrainzShardResolutionStatus {
    TARGET_REACHED, TARGET_REACHED_WITH_GAPS, CANDIDATES_EXHAUSTED,
    LOOKUP_BUDGET_EXHAUSTED, PARTIAL_SOURCE, NOT_AUTHORIZED, STALE_OR_FUTURE,
}

internal data class MusicBrainzShardResolution(
    val status: MusicBrainzShardResolutionStatus,
    val candidates: List<MusicBrainzShardRevalidatedCandidate>,
    val attemptedLookups: Int,
    val unavailableLookups: Int,
    val rejectedEvidence: Int,
)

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
    lookup: suspend (UUID) -> MusicBrainzShardLookup,
): MusicBrainzShardResolution {
    val shard = verified.shard
    require(limit in 1..minOf(24, shard.descriptor.target))
    require(maxLookups in 1..48 && maxAgeSeconds >= 0L)
    val remaining = shard.candidates.toMutableList()
    val accepted = mutableListOf<MusicBrainzShardRevalidatedCandidate>()
    val acceptedLeadCounts = mutableMapOf<UUID, Int>()
    val seenArtists = mutableSetOf<UUID>()
    val nilUuid = UUID(0L, 0L)
    var attempted = 0
    var unavailable = 0
    var rejected = 0
    fun accessFailure(now: Long): MusicBrainzShardResolutionStatus? {
        if (!isAuthorized()) return MusicBrainzShardResolutionStatus.NOT_AUTHORIZED
        val snapshot = shard.descriptor.snapshotEpochSeconds
        if (now < 0L || snapshot < 0L || snapshot > now || now - snapshot > maxAgeSeconds)
            return MusicBrainzShardResolutionStatus.STALE_OR_FUTURE
        return null
    }
    fun blocked(status: MusicBrainzShardResolutionStatus) =
        MusicBrainzShardResolution(status, emptyList(), attempted, unavailable, rejected)

    while (accepted.size < limit && remaining.isNotEmpty() && attempted < maxLookups) {
        accessFailure(clock())?.let { return blocked(it) }
        // Vote-first, with lead-artist diversity ONLY inside equal vote tiers.
        // Failed lookups do not consume an artist's diversity allowance.
        val chosen = remaining.minWithOrNull(
            compareByDescending<MusicBrainzCompactCandidate> { it.netVotes }
                .thenBy { acceptedLeadCounts[it.orderedArtistMbids.first()] ?: 0 }
                .thenByDescending { row -> row.orderedArtistMbids.distinct().count { it !in seenArtists } }
                .thenBy { it.recordingMbid.toString() },
        ) ?: break
        remaining.remove(chosen)
        attempted++
        // Cancellation and unexpected adapter exceptions propagate. Only an
        // explicitly classified upstream failure is treated as unavailable.
        val observation = lookup(chosen.recordingMbid)
        val completedAt = clock()
        accessFailure(completedAt)?.let { return blocked(it) }
        when (observation) {
            MusicBrainzShardLookup.Unavailable -> unavailable++
            is MusicBrainzShardLookup.Observed -> {
                val p = observation.proof
                val tag = p.currentTag
                val release = p.officialAudioRelease
                val title = p.title
                val artistDisplay = p.artistDisplay
                val observedAt = if (p.observedAtEpochSeconds == 0L) completedAt
                    else p.observedAtEpochSeconds
                if (observedAt < shard.descriptor.snapshotEpochSeconds || observedAt > completedAt ||
                    p.recordingMbid != chosen.recordingMbid ||
                    title.isNullOrBlank() || !canonicalStreamingTitleIsSafe(title) ||
                    artistDisplay.isNullOrBlank() ||
                    p.orderedArtistMbids != chosen.orderedArtistMbids ||
                    tag == null || tag.tag != shard.descriptor.exactTag || tag.netVotes <= 0 ||
                    p.isVideo != false || release == null || release == nilUuid
                ) {
                    rejected++
                    continue
                }
                // Snapshot vote and current vote are distinct observations.
                // A changed positive count does not rewrite the signed tier.
                accepted += MusicBrainzShardRevalidatedCandidate(
                    chosen, title.trim(), artistDisplay.trim(), tag.netVotes, release, observedAt,
                )
                val lead = chosen.orderedArtistMbids.first()
                acceptedLeadCounts[lead] = (acceptedLeadCounts[lead] ?: 0) + 1
                seenArtists.addAll(chosen.orderedArtistMbids)
            }
        }
    }
    accessFailure(clock())?.let { return blocked(it) }
    val status = when {
        accepted.size == limit && unavailable > 0 -> MusicBrainzShardResolutionStatus.TARGET_REACHED_WITH_GAPS
        accepted.size == limit -> MusicBrainzShardResolutionStatus.TARGET_REACHED
        unavailable > 0 -> MusicBrainzShardResolutionStatus.PARTIAL_SOURCE
        remaining.isNotEmpty() -> MusicBrainzShardResolutionStatus.LOOKUP_BUDGET_EXHAUSTED
        else -> MusicBrainzShardResolutionStatus.CANDIDATES_EXHAUSTED
    }
    return MusicBrainzShardResolution(status, accepted.toList(), attempted, unavailable, rejected)
}
