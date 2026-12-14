package com.music.aria.data.catalog.metadata

import com.music.aria.ui.CatalogDecisionTrace
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.PublicKey

internal data class MusicBrainzBundleCleanupResult(
    val removedBundles: Int,
    val removedTemporaryFiles: Int,
    val retainedBundleName: String?,
)

/**
 * Offline installer prototype. Immutable-by-content bundle names are derived
 * from the authenticated manifest digest. A bundle is only readable through
 * the committed floor, never by enumerating staged files.
 *
 * The caller must own a private, non-backed-up directory and a trusted key.
 * Do not mix this installer with the research-only floor admission APIs.
 * Garbage collection, trusted enrollment and key migration are separate work.
 */
internal class MusicBrainzDurableBundleStore(
    private val directory: Path,
    private val pinnedKey: PublicKey,
    private val syncFloorDirectory: (Path) -> Unit = { path ->
        FileChannel.open(path, StandardOpenOption.READ).use { it.force(true) }
    },
    private val syncBundleDirectory: (Path) -> Unit = { path ->
        FileChannel.open(path, StandardOpenOption.READ).use { it.force(true) }
    },
) {
    private val floors = MusicBrainzManifestFloorStore(directory, pinnedKey, syncFloorDirectory)

    fun install(
        manifestBytes: ByteArray,
        signature: ByteArray,
        shardPayloads: List<ByteArray>,
        nowEpochSeconds: Long,
        maxAgeSeconds: Long,
        allowInitialEnrollment: Boolean = false,
        isAuthorized: () -> Boolean,
    ): MusicBrainzManifestBundleAdmission {
        // Bound allocations and freeze all caller-owned mutable arrays before
        // validation, so the persisted bytes are precisely the verified bytes.
        if (!isAuthorized()) return MusicBrainzManifestBundleAdmission.ManifestRejected(
            MusicBrainzManifestRejection.NOT_AUTHORIZED,
        )
        if (manifestBytes.size !in 1..MusicBrainzCompactManifestVerifier.MAX_BYTES ||
            signature.size !in 8..80
        ) return MusicBrainzManifestBundleAdmission.ManifestRejected(MusicBrainzManifestRejection.SIZE_LIMIT)
        if (shardPayloads.size > MusicBrainzCompactManifestVerifier.MAX_ENTRIES ||
            shardPayloads.sumOf { it.size.toLong() } > MAX_PAYLOAD_BYTES
        ) return MusicBrainzManifestBundleAdmission.ShardRejected(-1, MusicBrainzCompactShardRejection.SIZE_LIMIT)
        val manifest = manifestBytes.copyOf()
        val sig = signature.copyOf()
        val payloads = shardPayloads.map { it.copyOf() }
        return floors.admitBundleWithPersistence(
            manifest, sig, payloads, nowEpochSeconds, maxAgeSeconds, allowInitialEnrollment,
            persist = { verified -> persist(verified.floor, manifest, sig, payloads) },
            isAuthorized = isAuthorized,
        )
    }

    /** Re-authenticate all persisted bytes after restart; corruption cannot
     * cause fallback to a previous generation or implicit re-enrollment. */
    fun readCurrent(
        nowEpochSeconds: Long,
        maxAgeSeconds: Long,
        isAuthorized: () -> Boolean,
    ): MusicBrainzManifestBundleAdmission? {
        fun miss(reason: String): MusicBrainzManifestBundleAdmission? {
            CatalogDecisionTrace.currentDecision("index_bundle_read", reason)
            return null
        }
        if (!isAuthorized()) return miss("not_authorized")
        val floor = floors.currentFloor() ?: return miss("floor_unavailable")
        return try {
            val admitted = DataInputStream(Files.newInputStream(bundlePath(floor))).use { input ->
                if (input.readInt() != MAGIC) return miss("invalid_bundle_header")
                val manifestBytes = input.readBounded(MusicBrainzCompactManifestVerifier.MAX_BYTES)
                val signature = input.readBounded(80)
                val verified = when (val result = MusicBrainzCompactManifestVerifier.verify(
                    manifestBytes, signature, pinnedKey, floor, nowEpochSeconds, maxAgeSeconds, isAuthorized,
                )) {
                    is MusicBrainzManifestRead.Rejected -> return miss("manifest_" + result.reason.name.lowercase(java.util.Locale.ROOT))
                    is MusicBrainzManifestRead.Available -> result.manifest
                }
                if (verified.floor != floor) return miss("floor_mismatch")
                if (input.readInt() != verified.entries.size) return miss("entry_count_mismatch")
                var total = 0L
                val shards = ArrayList<MusicBrainzCompactShardRead.Available>(verified.entries.size)
                for (entry in verified.entries) {
                    total += entry.sizeBytes
                    if (total > MAX_PAYLOAD_BYTES) return miss("payload_limit")
                    if (input.readInt() != entry.sizeBytes) return miss("shard_size_mismatch")
                    val bytes = ByteArray(entry.sizeBytes).also { input.readFully(it) }
                    val descriptor = entry.descriptor
                    when (val result = MusicBrainzCompactManifestVerifier.readShard(
                        verified, descriptor.genreMbid, descriptor.exactTag, descriptor.target,
                        bytes, nowEpochSeconds, maxAgeSeconds, isAuthorized,
                    )) {
                        is MusicBrainzCompactShardRead.Rejected -> return miss("shard_" + result.reason.name.lowercase(java.util.Locale.ROOT))
                        is MusicBrainzCompactShardRead.Available -> shards += result
                    }
                }
                if (input.read() != -1) return miss("trailing_bytes")
                MusicBrainzManifestBundleAdmission.Available(verified, shards.toList())
            }
            // Another installer may have advanced the floor during disk I/O.
            // Consumers must also re-check floor and policy at use time.
            if (!isAuthorized()) return miss("authorization_changed")
            if (!floors.isCurrent(floor)) return miss("floor_superseded")
            CatalogDecisionTrace.currentDecision("index_bundle_read", "verified")
            admitted
        } catch (_: IOException) {
            miss("storage_io_failure")
        } catch (_: SecurityException) {
            miss("storage_access_denied")
        }
    }

    /** Reuse only bytes authenticated by BOTH the installed and incoming manifests. */
    fun reusablePayloads(
        incoming: MusicBrainzVerifiedManifest, now: Long, maxAge: Long,
        isAuthorized: () -> Boolean,
    ): Map<MusicBrainzCompactShardDescriptor, ByteArray> {
        if (!isAuthorized()) return emptyMap()
        val floor = floors.currentFloor() ?: return emptyMap()
        return try {
            val wanted = incoming.entries.associateBy { it.descriptor }
            val result = mutableMapOf<MusicBrainzCompactShardDescriptor, ByteArray>()
            DataInputStream(Files.newInputStream(bundlePath(floor))).use { input ->
                if (input.readInt() != MAGIC) return emptyMap()
                val bytes = input.readBounded(MusicBrainzCompactManifestVerifier.MAX_BYTES)
                val signature = input.readBounded(80)
                val old = (MusicBrainzCompactManifestVerifier.verify(
                    bytes, signature, pinnedKey, floor, now, maxAge, isAuthorized,
                ) as? MusicBrainzManifestRead.Available)?.manifest ?: return emptyMap()
                if (old.floor != floor || input.readInt() != old.entries.size) return emptyMap()
                var total = 0L
                for (entry in old.entries) {
                    if (!isAuthorized()) return emptyMap()
                    total += entry.sizeBytes
                    if (total > MAX_PAYLOAD_BYTES || input.readInt() != entry.sizeBytes) return emptyMap()
                    val payload = ByteArray(entry.sizeBytes).also { input.readFully(it) }
                    val target = wanted[entry.descriptor] ?: continue
                    if (target.sizeBytes != payload.size) continue
                    val d = target.descriptor
                    if (MusicBrainzCompactManifestVerifier.readShard(
                            incoming, d.genreMbid, d.exactTag, d.target, payload,
                            now, maxAge, isAuthorized,
                        ) is MusicBrainzCompactShardRead.Available) result[d] = payload
                }
                if (input.read() != -1) return emptyMap()
            }
            if (isAuthorized() && floors.isCurrent(floor)) result else emptyMap()
        } catch (_: IOException) { emptyMap() }
          catch (_: SecurityException) { emptyMap() }
    }

    /**
     * Delete only unreferenced bundle payloads and abandoned staging files.
     * The floor is read under the same cross-process lock used by installers;
     * unrelated files and the current committed bundle are never touched.
     * A null result means storage/locking was unavailable, so callers must
     * treat cleanup as deferred rather than infer an empty store.
     */
    fun cleanupUnreferencedBundles(): MusicBrainzBundleCleanupResult? =
        floors.withCurrentFloorExclusive { floor ->
            val keep = floor?.let { "musicbrainz-bundle-${it.manifestSha256}.bin" }
            var removedBundles = 0
            var removedTemporaryFiles = 0
            Files.newDirectoryStream(directory).use { entries ->
                for (path in entries) {
                    val name = path.fileName.toString()
                    if (!Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) ||
                        Files.isSymbolicLink(path)
                    ) continue
                    val isBundle = bundleNamePattern.matches(name)
                    val isTemporary = (name.startsWith(".mb-bundle-") || name.startsWith(".manifest-floor-")) && name.endsWith(".tmp")
                    if (isBundle && name != keep) {
                        Files.delete(path)
                        removedBundles++
                    } else if (isTemporary) {
                        Files.delete(path)
                        removedTemporaryFiles++
                    }
                }
            }
            MusicBrainzBundleCleanupResult(removedBundles, removedTemporaryFiles, keep)
        }

    /** Read only the committed floor; no enrollment or mutation is possible. */
    fun currentFloor(): MusicBrainzManifestFloor? = floors.currentFloor()

    fun tryCurrentFloor(): MusicBrainzManifestFloor? = floors.tryCurrentFloor()

    fun isCurrent(floor: MusicBrainzManifestFloor): Boolean = floors.isCurrent(floor)

    private fun bundlePath(floor: MusicBrainzManifestFloor): Path =
        directory.resolve("musicbrainz-bundle-${floor.manifestSha256}.bin")

    private fun persist(
        floor: MusicBrainzManifestFloor,
        manifest: ByteArray,
        signature: ByteArray,
        payloads: List<ByteArray>,
    ) {
        val temporary = Files.createTempFile(directory, ".mb-bundle-", ".tmp")
        try {
            FileOutputStream(temporary.toFile()).use { file ->
                DataOutputStream(file).apply {
                    writeInt(MAGIC)
                    writeSized(manifest)
                    writeSized(signature)
                    writeInt(payloads.size)
                    payloads.forEach { writeSized(it) }
                    flush()
                }
                file.fd.sync()
            }
            // A same-digest replacement contains the same authenticated
            // manifest and shard contents (signature encoding may differ).
            Files.move(temporary, bundlePath(floor), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            // The floor transaction is not started until this succeeds.
            syncBundleDirectory(directory)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun DataOutputStream.writeSized(bytes: ByteArray) {
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.readBounded(max: Int): ByteArray {
        val size = readInt()
        if (size !in 1..max) throw IOException("invalid bundle field length")
        return ByteArray(size).also { readFully(it) }
    }

    private companion object {
        const val MAGIC = 0x4d424231 // MBB1
        const val MAX_PAYLOAD_BYTES = 32_000_000L
        val bundleNamePattern = Regex("musicbrainz-bundle-[0-9a-f]{64}\\.bin")
    }
}
