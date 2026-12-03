package com.music.aria.data.catalog.metadata

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.PublicKey
import java.util.UUID



internal sealed interface MusicBrainzManifestBundleAdmission {
    data object StorageUnavailableOrNotEnrolled : MusicBrainzManifestBundleAdmission
    data class ManifestRejected(val reason: MusicBrainzManifestRejection) : MusicBrainzManifestBundleAdmission
    data class ShardRejected(val index: Int, val reason: MusicBrainzCompactShardRejection) : MusicBrainzManifestBundleAdmission
    data class Available(
        val manifest: MusicBrainzVerifiedManifest,
        val shards: List<MusicBrainzCompactShardRead.Available>,
    ) : MusicBrainzManifestBundleAdmission
}

internal sealed interface MusicBrainzManifestShardAdmission {
    data object StorageUnavailableOrNotEnrolled : MusicBrainzManifestShardAdmission
    data class ManifestRejected(val reason: MusicBrainzManifestRejection) : MusicBrainzManifestShardAdmission
    data class ShardRejected(val reason: MusicBrainzCompactShardRejection) : MusicBrainzManifestShardAdmission
    data class Available(
        val manifest: MusicBrainzVerifiedManifest,
        val shard: MusicBrainzCompactShardRead.Available,
    ) : MusicBrainzManifestShardAdmission
}

/**
 * Experimental durable high-water mark, not an installer.
 * Caller supplies a private, existing, non-backed-up directory and a pinned key.
 * A missing floor is NOT an implicit first installation.
 */
internal class MusicBrainzManifestFloorStore(
    private val directory: Path,
    private val pinnedKey: PublicKey,
) {
    private val floorPath = directory.resolve("musicbrainz-manifest.floor")
    private val lockPath = directory.resolve("musicbrainz-manifest.lock")

    fun admit(
        bytes: ByteArray,
        signature: ByteArray,
        nowEpochSeconds: Long,
        maxAgeSeconds: Long,
        allowInitialEnrollment: Boolean = false,
        isAuthorized: () -> Boolean,
    ): MusicBrainzManifestRead? = locked {
        val floor = readFloor()
        if (floor == null && !allowInitialEnrollment) return@locked null
        val result = MusicBrainzCompactManifestVerifier.verify(
            bytes, signature, pinnedKey, floor, nowEpochSeconds, maxAgeSeconds, isAuthorized,
        )
        if (result is MusicBrainzManifestRead.Available) {
            if (!isAuthorized()) return@locked MusicBrainzManifestRead.Rejected(
                MusicBrainzManifestRejection.NOT_AUTHORIZED,
            )
            if (result.manifest.floor != floor) writeFloor(result.manifest.floor)
            // Also sync on an idempotent retry after an earlier directory-sync failure.
            FileChannel.open(directory, StandardOpenOption.READ).use { it.force(true) }
            // A revocation after committing the floor must not expose the manifest.
            if (!isAuthorized()) return@locked MusicBrainzManifestRead.Rejected(
                MusicBrainzManifestRejection.NOT_AUTHORIZED,
            )
        }
        result
    }

    /**
     * Atomic whole-bundle admission for an installer or complete snapshot
     * consumer. Every manifest entry must have exactly one corresponding
     * payload and pass digest, scope, format and freshness checks before the
     * generation floor is advanced.
     */
    fun admitBundle(
        manifestBytes: ByteArray,
        signature: ByteArray,
        shardPayloads: List<ByteArray>,
        nowEpochSeconds: Long,
        maxAgeSeconds: Long,
        allowInitialEnrollment: Boolean = false,
        isAuthorized: () -> Boolean,
    ): MusicBrainzManifestBundleAdmission = locked {
        val floor = readFloor()
        if (floor == null && !allowInitialEnrollment)
            return@locked MusicBrainzManifestBundleAdmission.StorageUnavailableOrNotEnrolled
        val verified = when (val result = MusicBrainzCompactManifestVerifier.verify(
            manifestBytes, signature, pinnedKey, floor, nowEpochSeconds, maxAgeSeconds, isAuthorized,
        )) {
            is MusicBrainzManifestRead.Rejected ->
                return@locked MusicBrainzManifestBundleAdmission.ManifestRejected(result.reason)
            is MusicBrainzManifestRead.Available -> result.manifest
        }
        if (shardPayloads.size != verified.entries.size)
            return@locked MusicBrainzManifestBundleAdmission.ShardRejected(
                -1, MusicBrainzCompactShardRejection.SCOPE_MISMATCH,
            )
        val shards = ArrayList<MusicBrainzCompactShardRead.Available>(verified.entries.size)
        for ((index, entry) in verified.entries.withIndex()) {
            when (val result = MusicBrainzCompactManifestVerifier.readShard(
                verified, entry.descriptor.genreMbid, entry.descriptor.exactTag,
                entry.descriptor.target, shardPayloads[index], nowEpochSeconds, maxAgeSeconds, isAuthorized,
            )) {
                is MusicBrainzCompactShardRead.Rejected -> {
                    if (result.reason == MusicBrainzCompactShardRejection.NOT_AUTHORIZED)
                        return@locked MusicBrainzManifestBundleAdmission.ManifestRejected(
                            MusicBrainzManifestRejection.NOT_AUTHORIZED,
                        )
                    return@locked MusicBrainzManifestBundleAdmission.ShardRejected(index, result.reason)
                }
                is MusicBrainzCompactShardRead.Available -> shards += result
            }
        }
        if (!isAuthorized())
            return@locked MusicBrainzManifestBundleAdmission.ManifestRejected(
                MusicBrainzManifestRejection.NOT_AUTHORIZED,
            )
        if (verified.floor != floor) writeFloor(verified.floor)
        FileChannel.open(directory, StandardOpenOption.READ).use { it.force(true) }
        if (!isAuthorized())
            return@locked MusicBrainzManifestBundleAdmission.ManifestRejected(
                MusicBrainzManifestRejection.NOT_AUTHORIZED,
            )
        MusicBrainzManifestBundleAdmission.Available(verified, shards.toList())
    } ?: MusicBrainzManifestBundleAdmission.StorageUnavailableOrNotEnrolled

    /**
     * Verify the manifest AND the requested shard before advancing the durable
     * floor. A corrupt/missing shard must not strand the installation on a
     * generation whose first requested payload cannot be consumed.
     * The lock covers only bounded in-memory verification and local disk I/O.
     */
    fun admitShard(
        manifestBytes: ByteArray,
        signature: ByteArray,
        shardBytes: ByteArray,
        genre: UUID,
        exactTag: String,
        target: Int,
        nowEpochSeconds: Long,
        maxAgeSeconds: Long,
        allowInitialEnrollment: Boolean = false,
        isAuthorized: () -> Boolean,
    ): MusicBrainzManifestShardAdmission = locked {
        val floor = readFloor()
        if (floor == null && !allowInitialEnrollment)
            return@locked MusicBrainzManifestShardAdmission.StorageUnavailableOrNotEnrolled
        val verified = when (val result = MusicBrainzCompactManifestVerifier.verify(
            manifestBytes, signature, pinnedKey, floor, nowEpochSeconds, maxAgeSeconds, isAuthorized,
        )) {
            is MusicBrainzManifestRead.Rejected ->
                return@locked MusicBrainzManifestShardAdmission.ManifestRejected(result.reason)
            is MusicBrainzManifestRead.Available -> result.manifest
        }
        val shard = when (val result = MusicBrainzCompactManifestVerifier.readShard(
            verified, genre, exactTag, target, shardBytes, nowEpochSeconds, maxAgeSeconds, isAuthorized,
        )) {
            is MusicBrainzCompactShardRead.Rejected -> {
                if (result.reason == MusicBrainzCompactShardRejection.NOT_AUTHORIZED)
                    return@locked MusicBrainzManifestShardAdmission.ManifestRejected(
                        MusicBrainzManifestRejection.NOT_AUTHORIZED,
                    )
                return@locked MusicBrainzManifestShardAdmission.ShardRejected(result.reason)
            }
            is MusicBrainzCompactShardRead.Available -> result
        }
        if (!isAuthorized())
            return@locked MusicBrainzManifestShardAdmission.ManifestRejected(
                MusicBrainzManifestRejection.NOT_AUTHORIZED,
            )
        if (verified.floor != floor) writeFloor(verified.floor)
        FileChannel.open(directory, StandardOpenOption.READ).use { it.force(true) }
        if (!isAuthorized())
            return@locked MusicBrainzManifestShardAdmission.ManifestRejected(
                MusicBrainzManifestRejection.NOT_AUTHORIZED,
            )
        MusicBrainzManifestShardAdmission.Available(verified, shard)
    } ?: MusicBrainzManifestShardAdmission.StorageUnavailableOrNotEnrolled

    /** Old verified objects cannot bypass a newer persisted floor. */
    fun readShard(
        manifest: MusicBrainzVerifiedManifest,
        genre: UUID,
        exactTag: String,
        target: Int,
        bytes: ByteArray,
        nowEpochSeconds: Long,
        maxAgeSeconds: Long,
        isAuthorized: () -> Boolean,
    ): MusicBrainzCompactShardRead? = locked {
        if (readFloor() != manifest.floor) return@locked null
        MusicBrainzCompactManifestVerifier.readShard(
            manifest, genre, exactTag, target, bytes, nowEpochSeconds, maxAgeSeconds, isAuthorized,
        )
    }

    /** A network lookup may suspend while a newer generation is admitted. */
    fun isCurrent(floor: MusicBrainzManifestFloor): Boolean =
        locked { readFloor() == floor } == true

    // Serialize both JVM-local instances and cooperating processes. No fallback to an
    // in-memory floor on I/O errors; null is an unavailable storage/admission result.
    private fun <T> locked(action: () -> T?): T? = synchronized(processLock) {
        try {
            FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
                channel.lock().use { action() }
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun readFloor(): MusicBrainzManifestFloor? {
        val source = try {
            Files.newInputStream(floorPath)
        } catch (_: NoSuchFileException) {
            return null
        }
        DataInputStream(source).use { input ->
            if (input.readInt() != MAGIC) throw IOException("invalid manifest floor header")
            val generation = input.readLong()
            val snapshot = input.readLong()
            val digest = ByteArray(64).also { input.readFully(it) }.toString(Charsets.US_ASCII)
            if (generation <= 0 || snapshot < 0 || !digestPattern.matches(digest) || input.read() != -1)
                throw IOException("invalid manifest floor")
            return MusicBrainzManifestFloor(generation, snapshot, digest)
        }
    }

    private fun writeFloor(floor: MusicBrainzManifestFloor) {
        val temporary = Files.createTempFile(directory, ".manifest-floor-", ".tmp")
        try {
            FileOutputStream(temporary.toFile()).use { file ->
                DataOutputStream(file).apply {
                    writeInt(MAGIC)
                    writeLong(floor.generation)
                    writeLong(floor.snapshotEpochSeconds)
                    write(floor.manifestSha256.toByteArray(Charsets.US_ASCII))
                    flush()
                }
                file.fd.sync()
            }
            // Refuse filesystems without atomic replacement; no delete/rename fallback.
            Files.move(temporary, floorPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private companion object {
        val processLock = Any()
        const val MAGIC = 0x4d424631 // MBF1
        val digestPattern = Regex("[0-9a-f]{64}")
    }
}
