package com.music.aria.data.catalog.metadata

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.PublicKey
import java.util.UUID
import com.music.aria.ui.CatalogDecisionTrace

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
        fun observe(reason: String, fields: Map<String, String> = emptyMap()) =
            CatalogDecisionTrace.observeCurrent("index_package", reason, fields)
        if (!isAuthorized()) {
            observe("not_authorized")
            return null
        }
        fun current() = (store.readCurrent(now, maxAge, isAuthorized)
            as? MusicBrainzManifestBundleAdmission.Available)?.manifest
        val existing = current()
        fun fallback(reason: String): MusicBrainzVerifiedManifest? {
            val chosen = existing?.takeIf { allowFallback && isAuthorized() && store.isCurrent(it.floor) }
            observe(if (chosen != null) "fallback_existing" else reason,
                mapOf("fallbackReason" to reason, "fallbackAvailable" to (chosen != null).toString()))
            return chosen
        }
        if (!isAuthorized()) {
            observe("revoked_after_current_manifest_read")
            return null
        }
        val manifestBytes = readMusicBrainzIndexFile(
            source, "manifest.bin", MusicBrainzCompactManifestVerifier.MAX_BYTES,
        ) ?: return fallback("manifest_missing_or_unreadable")
        if (!isAuthorized()) {
            observe("revoked_after_manifest_read")
            return null
        }
        val signature = readMusicBrainzIndexFile(source, "signature.der", 80)
            ?: return fallback("signature_missing_or_unreadable")
        if (!isAuthorized()) {
            observe("revoked_after_signature_read")
            return null
        }
        val verified = (MusicBrainzCompactManifestVerifier.verify(
            manifestBytes, signature, pinnedKey, store.currentFloor(), now, maxAge, isAuthorized,
        ) as? MusicBrainzManifestRead.Available)?.manifest
            ?: return fallback("signature_manifest_or_floor_rejected")
        if (expectedGeneration != null && verified.floor.generation != expectedGeneration)
            return fallback("generation_mismatch")
        if (expectedEntries != null && verified.entries.size != expectedEntries)
            return fallback("entry_count_mismatch")
        if (existing != null && existing.floor == verified.floor) {
            observe("current_floor_already_installed",
                mapOf("entryCount" to verified.entries.size.toString(),
                    "generation" to verified.floor.generation.toString()))
            return existing.takeIf { isAuthorized() && store.isCurrent(it.floor) }
        }
        val packageBytes = verified.entries.sumOf { it.sizeBytes.toLong() }
        if (packageBytes > 32_000_000L) return fallback("package_size_limit")
        val reusable = if (reuseInstalledShards)
            store.reusablePayloads(verified, now, maxAge, isAuthorized) else emptyMap()
        observe("verified_manifest_ready", mapOf(
            "entryCount" to verified.entries.size.toString(),
            "packageBytes" to packageBytes.toString(),
            "reusedShardCount" to reusable.size.toString(),
        ))
        val shards = ArrayList<ByteArray>(verified.entries.size)
        for ((index, entry) in verified.entries.withIndex()) {
            if (!isAuthorized()) {
                observe("revoked_during_shard_read", mapOf("shardIndex" to index.toString()))
                return null
            }
            val cached = reusable[entry.descriptor]
            val bytes = cached ?: readMusicBrainzIndexFile(source, "shard-$index.bin", entry.sizeBytes)
                ?: return fallback("shard_missing")
            if (bytes.size != entry.sizeBytes)
                return fallback("shard_size_mismatch")
            shards += bytes
        }
        if (!isAuthorized()) {
            observe("revoked_before_install")
            return null
        }
        val installed = store.install(
            manifestBytes, signature, shards, now, maxAge,
            allowInitialEnrollment = true, isAuthorized = isAuthorized,
        ) as? MusicBrainzManifestBundleAdmission.Available
        if (!isAuthorized()) {
            observe("revoked_during_install")
            return null
        }
        val result = installed?.manifest ?: if (allowFallback) current() else null
        val finalManifest = result?.takeIf { isAuthorized() && store.isCurrent(it.floor) }
        observe(when {
            installed != null && finalManifest != null -> "package_installed"
            finalManifest != null -> "install_rejected_existing_retained"
            else -> "install_rejected"
        }, mapOf("entryCount" to verified.entries.size.toString(),
            "shardCount" to shards.size.toString(),
            "generation" to verified.floor.generation.toString(),
            "fallbackAvailable" to (finalManifest != null && installed == null).toString()))
        return finalManifest
    }
}

/** Exact taxonomy lookup; a label is never a fallback for a known conflicting MBID. */
internal fun MusicBrainzVerifiedManifest.discoveryDescriptor(
    exactTag: String, nativeGenreMbid: UUID?, target: Int? = null,
): MusicBrainzCompactShardDescriptor? =
    entries.singleOrNull {
        it.descriptor.exactTag == exactTag &&
            (target == null || it.descriptor.target == target) &&
            (nativeGenreMbid == null || it.descriptor.genreMbid == nativeGenreMbid)
    }?.descriptor


/** Explain the absence without relaxing the exact signed scope. */
internal fun MusicBrainzVerifiedManifest.discoveryDescriptorMiss(
    exactTag: String, nativeGenreMbid: UUID?, target: Int? = null,
): String {
    val tagged = entries.filter { it.descriptor.exactTag == exactTag }
    if (tagged.isEmpty()) return "genre_not_in_manifest"
    val matched = tagged.filter { nativeGenreMbid == null || it.descriptor.genreMbid == nativeGenreMbid }
    if (matched.isEmpty()) return "genre_identity_mismatch"
    if (target != null && matched.none { it.descriptor.target == target }) return "target_not_in_manifest"
    return "ambiguous_descriptor"
}
