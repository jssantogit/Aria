package com.music.aria.data.catalog.metadata

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.PublicKey
import java.util.UUID

/** The package is data only. Its source is never allowed to supply the trust key. */
internal fun interface MusicBrainzIndexPackageSource {
    fun open(name: String): InputStream?
}

internal fun readMusicBrainzIndexFile(
    source: MusicBrainzIndexPackageSource, name: String, maxBytes: Int,
): ByteArray? {
    if (maxBytes <= 0) return null
    return try {
        source.open(name)?.use { input ->
            val output = ByteArrayOutputStream(minOf(maxBytes, 8192))
            val buffer = ByteArray(8192)
            var count = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0 || read > maxBytes - count) return null
                output.write(buffer, 0, read)
                count += read
            }
            output.toByteArray().takeIf { it.isNotEmpty() }
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

/**
 * Verify the signed package before reading any declared shard; publish via the
 * existing transactional installer only. A missing, damaged or stale update
 * cannot overwrite an authenticated current generation. Enrollment requires
 * a key pinned independently by the caller and explicit community admission.
 */
internal class MusicBrainzIndexPackageProvisioner(
    private val store: MusicBrainzDurableBundleStore,
    private val pinnedKey: PublicKey,
    private val source: MusicBrainzIndexPackageSource,
    private val expectedGeneration: Long? = null,
    private val expectedEntries: Int? = null,
    private val allowFallback: Boolean = true,
    private val reuseInstalledShards: Boolean = false,
) {
    fun currentManifest(
        now: Long, maxAge: Long, isAuthorized: () -> Boolean,
    ): MusicBrainzVerifiedManifest? {
        if (!isAuthorized()) return null
        fun current() = (store.readCurrent(now, maxAge, isAuthorized)
            as? MusicBrainzManifestBundleAdmission.Available)?.manifest
        val existing = current()
        fun fallback() = existing?.takeIf { allowFallback && isAuthorized() && store.isCurrent(it.floor) }
        if (!isAuthorized()) return null
        val manifestBytes = readMusicBrainzIndexFile(
            source, "manifest.bin", MusicBrainzCompactManifestVerifier.MAX_BYTES,
        ) ?: return fallback()
        if (!isAuthorized()) return null
        val signature = readMusicBrainzIndexFile(source, "signature.der", 80)
            ?: return fallback()
        val verified = (MusicBrainzCompactManifestVerifier.verify(
            manifestBytes, signature, pinnedKey, store.currentFloor(), now, maxAge, isAuthorized,
        ) as? MusicBrainzManifestRead.Available)?.manifest
            ?: return fallback()
        if ((expectedGeneration != null && verified.floor.generation != expectedGeneration) ||
            (expectedEntries != null && verified.entries.size != expectedEntries)) return fallback()
        if (existing != null && existing.floor == verified.floor)
            return existing.takeIf { isAuthorized() && store.isCurrent(it.floor) }
        if (verified.entries.sumOf { it.sizeBytes.toLong() } > 32_000_000L)
            return fallback()
        val reusable = if (reuseInstalledShards) store.reusablePayloads(verified, now, maxAge, isAuthorized)
            else emptyMap()
        val shards = ArrayList<ByteArray>(verified.entries.size)
        for ((index, entry) in verified.entries.withIndex()) {
            if (!isAuthorized()) return null
            val bytes = reusable[entry.descriptor] ?: readMusicBrainzIndexFile(source, "shard-$index.bin", entry.sizeBytes)
            if (bytes == null || bytes.size != entry.sizeBytes)
                return fallback()
            shards += bytes
        }
        if (!isAuthorized()) return null
        val installed = store.install(
            manifestBytes, signature, shards, now, maxAge,
            allowInitialEnrollment = true, isAuthorized = isAuthorized,
        ) as? MusicBrainzManifestBundleAdmission.Available
        val result = installed?.manifest ?: if (allowFallback) current() else null
        return result?.takeIf { isAuthorized() && store.isCurrent(it.floor) }
    }
}

/** Exact taxonomy lookup; a label is never a fallback for a known conflicting MBID. */
internal fun MusicBrainzVerifiedManifest.discoveryDescriptor(
    exactTag: String, nativeGenreMbid: UUID?, target: Int = 12,
): MusicBrainzCompactShardDescriptor? =
    entries.singleOrNull {
        it.descriptor.exactTag == exactTag && it.descriptor.target == target &&
            (nativeGenreMbid == null || it.descriptor.genreMbid == nativeGenreMbid)
    }?.descriptor


/** Explain the absence without relaxing the exact signed scope. */
internal fun MusicBrainzVerifiedManifest.discoveryDescriptorMiss(
    exactTag: String, nativeGenreMbid: UUID?, target: Int = 12,
): String {
    val tagged = entries.filter { it.descriptor.exactTag == exactTag }
    if (tagged.isEmpty()) return "genre_not_in_manifest"
    val matched = tagged.filter { nativeGenreMbid == null || it.descriptor.genreMbid == nativeGenreMbid }
    if (matched.isEmpty()) return "genre_identity_mismatch"
    if (matched.none { it.descriptor.target == target }) return "target_not_in_manifest"
    return "ambiguous_descriptor"
}
