package com.music.aria.data.catalog.metadata

import java.util.UUID

internal sealed interface MusicBrainzSignedShardSessionResult {
    data object StorageUnavailableOrNotEnrolled : MusicBrainzSignedShardSessionResult
    data object GenerationUnavailableOrSuperseded : MusicBrainzSignedShardSessionResult
    data class ManifestRejected(val reason: MusicBrainzManifestRejection) : MusicBrainzSignedShardSessionResult
    data class ShardRejected(val reason: MusicBrainzCompactShardRejection) : MusicBrainzSignedShardSessionResult
    data class Resolved(
        val floor: MusicBrainzManifestFloor,
        val result: MusicBrainzShardResolution,
        /** Lower bound for independently timestamped candidate observations within this live proof session. */
        val proofStartedAtEpochSeconds: Long,
        val resolvedAtEpochSeconds: Long,
        /** Exact authenticated shard scope; a floor alone covers multiple genres and targets. */
        val descriptor: MusicBrainzCompactShardDescriptor,
    ) : MusicBrainzSignedShardSessionResult
}

/**
 * Research-only end-to-end session. No install, network acquisition, playback,
 * publication or production call sites. Caller must run blocking disk operations
 * off the main thread and supply current authorization and the exact adapter.
 * A result is a candidate observation, not a perpetual publication grant.
 */
internal suspend fun resolveMusicBrainzSignedShard(
    store: MusicBrainzManifestFloorStore,
    manifestBytes: ByteArray,
    signature: ByteArray,
    shardBytes: ByteArray,
    genre: UUID,
    exactTag: String,
    target: Int,
    limit: Int,
    maxLookups: Int,
    maxAgeSeconds: Long,
    clock: () -> Long,
    allowInitialEnrollment: Boolean = false,
    isAuthorized: () -> Boolean,
    lookup: suspend (UUID) -> MusicBrainzShardLookup,
): MusicBrainzSignedShardSessionResult {
    require(target in setOf(12, 24, 48, 96))
    require(limit in 1..minOf(24,target) && maxLookups in 1..48 && maxAgeSeconds >= 0)
    val admitted = when (val admission = store.admitShard(
        manifestBytes, signature, shardBytes, genre, exactTag, target,
        clock(), maxAgeSeconds, allowInitialEnrollment, isAuthorized,
    )) {
        MusicBrainzManifestShardAdmission.StorageUnavailableOrNotEnrolled ->
            return MusicBrainzSignedShardSessionResult.StorageUnavailableOrNotEnrolled
        is MusicBrainzManifestShardAdmission.ManifestRejected ->
            return MusicBrainzSignedShardSessionResult.ManifestRejected(admission.reason)
        is MusicBrainzManifestShardAdmission.ShardRejected ->
            return MusicBrainzSignedShardSessionResult.ShardRejected(admission.reason)
        is MusicBrainzManifestShardAdmission.Available -> admission
    }
    return resolveAdmittedMusicBrainzShard(
        admitted.manifest, admitted.shard, limit, maxLookups, maxAgeSeconds, clock,
        isAuthorized, { floor -> store.isCurrent(floor) }, lookup,
    )
}

/**
 * Installed index consumer: it cannot enroll, advance the floor or admit
 * downloaded bytes. Bind the caller's request/lease to the exact authenticated
 * descriptor and expected floor before a lookup can run.
 */
internal suspend fun resolveInstalledMusicBrainzShard(
    store: MusicBrainzDurableBundleStore,
    expectedFloor: MusicBrainzManifestFloor,
    expectedDescriptor: MusicBrainzCompactShardDescriptor,
    limit: Int,
    maxLookups: Int,
    maxAgeSeconds: Long,
    clock: () -> Long,
    isAuthorized: () -> Boolean,
    isRequestCurrent: () -> Boolean,
    onProgress: (suspend (MusicBrainzSignedShardSessionResult.Resolved) -> Unit)? = null,
    supplementalRecordingMbids: Set<UUID> = emptySet(),
    lookup: suspend (UUID) -> MusicBrainzShardLookup,
): MusicBrainzSignedShardSessionResult {
    require(expectedDescriptor.target in setOf(12, 24, 48, 96))
    require(limit in 1..minOf(24, expectedDescriptor.target) && maxLookups in 1..48 && maxAgeSeconds >= 0)
    fun current(floor: MusicBrainzManifestFloor) =
        floor == expectedFloor && isRequestCurrent() && store.isCurrent(floor)
    if (!isAuthorized()) return MusicBrainzSignedShardSessionResult.ManifestRejected(
        MusicBrainzManifestRejection.NOT_AUTHORIZED,
    )
    if (!current(expectedFloor)) return MusicBrainzSignedShardSessionResult.GenerationUnavailableOrSuperseded
    val bundle = store.readCurrent(clock(), maxAgeSeconds) {
        isAuthorized() && isRequestCurrent()
    } as? MusicBrainzManifestBundleAdmission.Available
    if (!isAuthorized()) return MusicBrainzSignedShardSessionResult.ManifestRejected(
        MusicBrainzManifestRejection.NOT_AUTHORIZED,
    )
    if (!current(expectedFloor)) return MusicBrainzSignedShardSessionResult.GenerationUnavailableOrSuperseded
    if (bundle == null) return MusicBrainzSignedShardSessionResult.StorageUnavailableOrNotEnrolled
    if (bundle.manifest.floor != expectedFloor)
        return MusicBrainzSignedShardSessionResult.GenerationUnavailableOrSuperseded
    val shard = bundle.shards.singleOrNull { it.shard.descriptor == expectedDescriptor }
        ?: return MusicBrainzSignedShardSessionResult.ShardRejected(
            MusicBrainzCompactShardRejection.SCOPE_MISMATCH,
        )
    return resolveAdmittedMusicBrainzShard(
        bundle.manifest, shard, limit, maxLookups, maxAgeSeconds, clock,
        isAuthorized, ::current, lookup, onProgress, supplementalRecordingMbids,
    )
}

private suspend fun resolveAdmittedMusicBrainzShard(
    verified: MusicBrainzVerifiedManifest,
    shard: MusicBrainzCompactShardRead.Available,
    limit: Int,
    maxLookups: Int,
    maxAgeSeconds: Long,
    clock: () -> Long,
    isAuthorized: () -> Boolean,
    isCurrent: (MusicBrainzManifestFloor) -> Boolean,
    lookup: suspend (UUID) -> MusicBrainzShardLookup,
    onProgress: (suspend (MusicBrainzSignedShardSessionResult.Resolved) -> Unit)? = null,
    supplementalRecordingMbids: Set<UUID> = emptySet(),
): MusicBrainzSignedShardSessionResult {
    // The live-proof window starts before the first lookup, not when the
    // last lookup finishes. This prevents an early accepted candidate from
    // appearing fresh merely because a later lookup took several minutes.
    val proofStartedAt = clock()
    if (proofStartedAt < verified.floor.snapshotEpochSeconds ||
        proofStartedAt - verified.floor.snapshotEpochSeconds > maxAgeSeconds
    ) return MusicBrainzSignedShardSessionResult.ManifestRejected(
        MusicBrainzManifestRejection.STALE_OR_FUTURE,
    )
    if (!isAuthorized()) return MusicBrainzSignedShardSessionResult.ManifestRejected(
        MusicBrainzManifestRejection.NOT_AUTHORIZED,
    )
    if (!isCurrent(verified.floor)) return MusicBrainzSignedShardSessionResult.GenerationUnavailableOrSuperseded
    // No file lock is held across a suspend or network call.
    val result = resolveMusicBrainzCompactShard(shard, limit, maxLookups, maxAgeSeconds, clock,
        isAuthorized = { isAuthorized() && isCurrent(verified.floor) },
        onProgress = if (onProgress == null) null else { partial ->
            val observedAt = clock()
            if (observedAt >= proofStartedAt && observedAt - verified.floor.snapshotEpochSeconds <= maxAgeSeconds &&
                isAuthorized() && isCurrent(verified.floor)) {
                onProgress(MusicBrainzSignedShardSessionResult.Resolved(verified.floor, partial,
                    proofStartedAt, observedAt, shard.shard.descriptor))
            }
        },
        supplementalRecordingMbids = supplementalRecordingMbids,
        lookup = lookup,
    )
    val resolvedAt = clock()
    if (resolvedAt < proofStartedAt || resolvedAt - verified.floor.snapshotEpochSeconds > maxAgeSeconds)
        return MusicBrainzSignedShardSessionResult.ManifestRejected(
            MusicBrainzManifestRejection.STALE_OR_FUTURE,
        )
    if (!isAuthorized()) return MusicBrainzSignedShardSessionResult.ManifestRejected(
        MusicBrainzManifestRejection.NOT_AUTHORIZED,
    )
    if (!isCurrent(verified.floor)) return MusicBrainzSignedShardSessionResult.GenerationUnavailableOrSuperseded
    return MusicBrainzSignedShardSessionResult.Resolved(
        verified.floor, result, proofStartedAt, resolvedAt, shard.shard.descriptor,
    )
}
