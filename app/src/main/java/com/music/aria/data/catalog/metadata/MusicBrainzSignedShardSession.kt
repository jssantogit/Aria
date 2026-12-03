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
    val verified = when (val admission = store.admit(
        manifestBytes, signature, clock(), maxAgeSeconds, allowInitialEnrollment, isAuthorized,
    )) {
        null -> return MusicBrainzSignedShardSessionResult.StorageUnavailableOrNotEnrolled
        is MusicBrainzManifestRead.Rejected ->
            return MusicBrainzSignedShardSessionResult.ManifestRejected(admission.reason)
        is MusicBrainzManifestRead.Available -> admission.manifest
    }
    val shard = when (val read = store.readShard(
        verified, genre, exactTag, target, shardBytes, clock(), maxAgeSeconds, isAuthorized,
    )) {
        null -> return MusicBrainzSignedShardSessionResult.GenerationUnavailableOrSuperseded
        is MusicBrainzCompactShardRead.Rejected ->
            return MusicBrainzSignedShardSessionResult.ShardRejected(read.reason)
        is MusicBrainzCompactShardRead.Available -> read
    }
    // No file lock is held across a suspend or network call.
    val result = resolveMusicBrainzCompactShard(shard, limit, maxLookups, maxAgeSeconds, clock,
        isAuthorized = { isAuthorized() && store.isCurrent(verified.floor) },
        lookup = lookup,
    )
    if (!isAuthorized()) return MusicBrainzSignedShardSessionResult.ManifestRejected(
        MusicBrainzManifestRejection.NOT_AUTHORIZED,
    )
    if (!store.isCurrent(verified.floor)) return MusicBrainzSignedShardSessionResult.GenerationUnavailableOrSuperseded
    return MusicBrainzSignedShardSessionResult.Resolved(verified.floor, result)
}
