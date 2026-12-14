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
    /** Injectable only for deterministic post-rename durability-failure tests. */
    private val syncDirectoryAction: (Path) -> Unit = { path ->
        FileChannel.open(path, StandardOpenOption.READ).use { it.force(true) }
    },
) {
    private val floorPath = directory.resolve("musicbrainz-manifest.floor")
    private val lockPath = directory.resolve("musicbrainz-manifest.lock")

    /**
     * Whole-bundle admission for a future installer or complete snapshot
     * consumer. Every manifest entry must have exactly one corresponding
     * payload and pass digest, scope, format and freshness checks before the
     * generation floor is advanced. The caller must durably install all
     * payloads before invoking this method; this store validates supplied
     * bytes but does not persist them. The installer must coordinate payload
     * publication and this floor commit as one storage transaction.
     */
    fun admitBundle(
        manifestBytes: ByteArray,
        signature: ByteArray,
        shardPayloads: List<ByteArray>,
        nowEpochSeconds: Long,
        maxAgeSeconds: Long,
        allowInitialEnrollment: Boolean = false,
        isAuthorized: () -> Boolean,
    ): MusicBrainzManifestBundleAdmission = admitBundleWithPersistence(
        manifestBytes, signature, shardPayloads, nowEpochSeconds, maxAgeSeconds,
        allowInitialEnrollment, null, isAuthorized,
    )

    /** Internal installer boundary: persistence runs under the same lock after
     * full validation and before the floor can become visible. */
    internal fun admitBundleWithPersistence(
        manifestBytes: ByteArray,
        signature: ByteArray,
        shardPayloads: List<ByteArray>,
        nowEpochSeconds: Long,
        maxAgeSeconds: Long,
        allowInitialEnrollment: Boolean,
        persist: ((MusicBrainzVerifiedManifest) -> Unit)?,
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
        var aggregateBytes = 0L
        for (payload in shardPayloads) {
            aggregateBytes += payload.size.toLong()
            if (aggregateBytes > MAX_BUNDLE_BYTES)
                return@locked MusicBrainzManifestBundleAdmission.ShardRejected(
                    -1, MusicBrainzCompactShardRejection.SIZE_LIMIT,
                )
        }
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
        persist?.invoke(verified)
        if (persist != null && !isAuthorized())
            return@locked MusicBrainzManifestBundleAdmission.ManifestRejected(
                MusicBrainzManifestRejection.NOT_AUTHORIZED,
            )
        if (verified.floor != floor) commitFloor(floor, verified.floor)
        // Authorization is linearized at the pre-commit check above. Every
        // consumer must re-check authorization before using this admitted state;
        // never report rejection after the durable floor has already advanced.
        MusicBrainzManifestBundleAdmission.Available(verified, shards.toList())
    } ?: MusicBrainzManifestBundleAdmission.StorageUnavailableOrNotEnrolled

    /**
     * Verify the manifest AND requested shard before advancing the durable
     * floor. The caller must durably install the supplied shard bytes before
     * this call; this store does not persist payloads. A corrupt/missing shard
     * must not strand the installation on a generation whose first requested
     * payload cannot be consumed. The lock covers bounded verification and
     * local floor I/O only.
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
        if (verified.floor != floor) commitFloor(floor, verified.floor)
        // Authorization is linearized at the pre-commit check above. Every
        // consumer must re-check authorization before using this admitted state;
        // never report rejection after the durable floor has already advanced.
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

    /**
     * Run maintenance while installers are excluded and supply the authoritative
     * floor read under the same OS lock. The callback must not re-enter this store.
     */
    internal fun <T> withCurrentFloorExclusive(
        action: (MusicBrainzManifestFloor?) -> T,
    ): T? = locked { action(readFloor()) }

    /** Null means no enrolled floor or unavailable/corrupt storage; never infer first install. */
    fun currentFloor(): MusicBrainzManifestFloor? = locked { readFloor() }

    /** A network lookup may suspend while a newer generation is admitted. */
    fun isCurrent(floor: MusicBrainzManifestFloor): Boolean =
        locked { readFloor() == floor } == true

    // Serialize both JVM-local instances and cooperating processes. Authorization
    // callbacks invoked by admission run while the OS lock is held and must not
    // re-enter this store; they should consult provider policy only. Session-level
    // generation checks call isCurrent after admission releases the lock. No fallback
    // to an in-memory floor on I/O errors; null is an unavailable storage result.
    private fun <T> locked(action: () -> T?): T? {
        processLock.lock()
        try {
            return FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
                channel.lock().use { action() }
            }
        } catch (_: IOException) {
            return null
        } catch (_: SecurityException) {
            return null
        } finally {
            processLock.unlock()
        }
    }

    /** UI action admission must fail closed rather than wait behind installation.
     * Reads the same authoritative floor under both locks, without waiting. */
    fun tryCurrentFloor(): MusicBrainzManifestFloor? {
        if (!processLock.tryLock()) return null
        try {
            return FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
                channel.tryLock()?.use { readFloor() }
            }
        } catch (_: IOException) {
            return null
        } catch (_: SecurityException) {
            return null
        } catch (_: java.nio.channels.OverlappingFileLockException) {
            return null
        } finally {
            processLock.unlock()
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

    /**
     * Persist the high-water mark as one local transaction. If directory
     * durability cannot be confirmed after atomic replacement, restore the
     * previous floor (or remove first-enrollment state) before reporting error.
     */
    private fun commitFloor(previous: MusicBrainzManifestFloor?, next: MusicBrainzManifestFloor) {
        try {
            writeFloor(next)
            syncDirectory()
        } catch (failure: Exception) {
            try {
                if (previous == null) Files.deleteIfExists(floorPath) else writeFloor(previous)
                syncDirectory()
            } catch (rollbackFailure: Exception) {
                failure.addSuppressed(rollbackFailure)
            }
            if (failure is IOException || failure is SecurityException) throw failure
            throw IOException("manifest floor durability could not be confirmed", failure)
        }
    }

    private fun syncDirectory() {
        syncDirectoryAction(directory)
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
        val processLock = java.util.concurrent.locks.ReentrantLock()
        const val MAGIC = 0x4d424631 // MBF1
        val digestPattern = Regex("[0-9a-f]{64}")
        const val MAX_BUNDLE_BYTES = 32_000_000
    }
}
