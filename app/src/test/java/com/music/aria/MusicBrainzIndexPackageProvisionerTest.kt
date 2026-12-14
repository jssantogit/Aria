package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.CatalogDecisionTrace
import com.music.aria.ui.CatalogEditorialSurface
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Properties
import java.util.UUID

class MusicBrainzIndexPackageProvisionerTest {
    private val fixture = Properties().apply {
        requireNotNull(MusicBrainzCompactManifestTest::class.java
            .getResourceAsStream("/musicbrainz-compact-shard-synthetic.properties")).use { load(it) }
    }
    private val shard = Base64.getDecoder().decode(fixture.getProperty("payload_base64"))
    private val genre = UUID.fromString(fixture.getProperty("genre_mbid"))
    private val tag = fixture.getProperty("exact_tag")
    private val snapshot = fixture.getProperty("snapshot").toLong()
    private val now = snapshot + 60L

    private fun key() = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    private fun signedPackage(key: KeyPair, generation: Long): Map<String, ByteArray> {
        val manifest = ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { out ->
                out.write("ARIAMBMF".toByteArray(Charsets.US_ASCII))
                out.writeShort(1)
                out.writeLong(generation)
                out.writeLong(snapshot)
                out.writeShort(1)
                out.writeLong(genre.mostSignificantBits)
                out.writeLong(genre.leastSignificantBits)
                val tagBytes = tag.toByteArray(Charsets.UTF_8)
                out.writeShort(tagBytes.size)
                out.write(tagBytes)
                out.writeShort(12)
                out.writeInt(shard.size)
                out.write(MessageDigest.getInstance("SHA-256").digest(shard))
            }
        }.toByteArray()
        val signature = Signature.getInstance("SHA256withECDSA").apply {
            initSign(key.private)
            update(manifest)
        }.sign()
        return mapOf("manifest.bin" to manifest, "signature.der" to signature, "shard-0.bin" to shard)
    }

    @Test fun noReadBeforePermissionAndOnlyExactSignedPackageCanEnroll() {
        val directory = Files.createTempDirectory("mb-package-permission")
        try {
            val trusted = key()
            val store = MusicBrainzDurableBundleStore(directory, trusted.public)
            var files = signedPackage(key(), 2)
            val reads = mutableListOf<String>()
            val source = MusicBrainzIndexPackageSource { name ->
                reads += name
                files[name]?.let(::ByteArrayInputStream)
            }
            val provisioner = MusicBrainzIndexPackageProvisioner(store, trusted.public, source)
            assertNull(provisioner.currentManifest(now, 3600L) { false })
            assertTrue(reads.isEmpty())
            assertTrue(Files.list(directory).use { it.count() == 0L })
            assertNull(provisioner.currentManifest(now, 3600L) { true })
            assertFalse("Unauthenticated manifest must not cause shard reads", "shard-0.bin" in reads)
            files = signedPackage(trusted, 2)
            val installed = requireNotNull(provisioner.currentManifest(now, 3600L) { true })
            assertEquals(2L, installed.floor.generation)
            assertEquals(installed.floor, store.currentFloor())
            assertNotNull(installed.discoveryDescriptor(tag, genre))
            assertNotNull(installed.discoveryDescriptor(tag, null))
            assertNull(installed.discoveryDescriptor(tag, UUID(9, 9)))
            assertNull(installed.discoveryDescriptor("different tag", genre))
            assertNull(installed.discoveryDescriptor(tag, genre, 24))
            assertEquals("genre_not_in_manifest", installed.discoveryDescriptorMiss("different tag", genre))
            assertEquals("genre_identity_mismatch", installed.discoveryDescriptorMiss(tag, UUID(9, 9)))
            assertEquals("target_not_in_manifest", installed.discoveryDescriptorMiss(tag, genre, 24))
            assertEquals(installed.floor, store.tryCurrentFloor())
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun discoveryDescriptorAcceptsOneAdaptiveTargetAndRejectsAmbiguity() {
        val digestHex=MessageDigest.getInstance("SHA-256").digest(shard)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val floor=MusicBrainzManifestFloor(2,snapshot,"0".repeat(64))
        fun entry(target:Int)=MusicBrainzManifestEntry(
            MusicBrainzCompactShardDescriptor(genre,tag,snapshot,target,digestHex),shard.size,
        )
        val target48=MusicBrainzVerifiedManifest(floor,listOf(entry(48)))
        assertEquals(48,target48.discoveryDescriptor(tag,genre)?.target)
        assertNull(target48.discoveryDescriptor(tag,genre,12))
        assertEquals("target_not_in_manifest",target48.discoveryDescriptorMiss(tag,genre,12))
        val ambiguous=MusicBrainzVerifiedManifest(floor,listOf(entry(12),entry(48)))
        assertNull(ambiguous.discoveryDescriptor(tag,genre))
        assertEquals("ambiguous_descriptor",ambiguous.discoveryDescriptorMiss(tag,genre))
        assertEquals(12,ambiguous.discoveryDescriptor(tag,genre,12)?.target)
        assertEquals(48,ambiguous.discoveryDescriptor(tag,genre,48)?.target)
    }

    @Test fun packageProvisionerSeparatesMissingManifestFromMissingSignatureInTrace() = runBlocking {
        val old = CatalogDecisionTrace.sink
        val events = mutableListOf<Map<String, String>>()
        CatalogDecisionTrace.sink = object : CatalogDecisionTrace.Sink {
            override fun enabled() = true
            override fun detailEnabled() = true
            override fun record(fields: Map<String, String>) { events += fields }
        }
        val directory = Files.createTempDirectory("mb-package-trace")
        try {
            val trusted = key()
            val store = MusicBrainzDurableBundleStore(directory, trusted.public)
            val missingManifest = MusicBrainzIndexPackageProvisioner(
                store, trusted.public, MusicBrainzIndexPackageSource { null },
            )
            val firstFlow = CatalogDecisionTrace.begin(
                BuiltInProviderKeys.MUSICBRAINZ, CatalogEditorialSurface.GENRE,
                "index_refresh", tag,
            )!!
            CatalogDecisionTrace.within(firstFlow) {
                assertNull(missingManifest.currentManifest(now, 3600L) { true })
            }
            assertTrue(events.any {
                it["stage"] == "index_package" && it["reason"] == "manifest_missing_or_unreadable"
            })

            events.clear()
            val files = signedPackage(trusted, 2) - "signature.der"
            val missingSignature = MusicBrainzIndexPackageProvisioner(
                store, trusted.public, MusicBrainzIndexPackageSource { files[it]?.let(::ByteArrayInputStream) },
            )
            val secondFlow = CatalogDecisionTrace.begin(
                BuiltInProviderKeys.MUSICBRAINZ, CatalogEditorialSurface.GENRE,
                "index_refresh", tag,
            )!!
            CatalogDecisionTrace.within(secondFlow) {
                assertNull(missingSignature.currentManifest(now, 3600L) { true })
            }
            assertTrue(events.any {
                it["stage"] == "index_package" && it["reason"] == "signature_missing_or_unreadable"
            })
        } finally {
            CatalogDecisionTrace.sink = old
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun installedBundleTraceDistinguishesMissingFloorCorruptionAndRevocation() = runBlocking {
        val old = CatalogDecisionTrace.sink
        val reasons = mutableListOf<String>()
        val directory = Files.createTempDirectory("mb-bundle-trace")
        CatalogDecisionTrace.sink = object : CatalogDecisionTrace.Sink {
            override fun enabled() = true
            override fun record(fields: Map<String, String>) {
                if (fields["stage"] == "index_bundle_read") fields["reason"]?.let { reasons += it }
            }
        }
        try {
            val trusted = key()
            val store = MusicBrainzDurableBundleStore(directory, trusted.public)
            val flow = requireNotNull(CatalogDecisionTrace.begin(
                BuiltInProviderKeys.MUSICBRAINZ, CatalogEditorialSurface.GENRE, "index_refresh", tag,
            ))
            CatalogDecisionTrace.within(flow) {
                assertNull(store.readCurrent(now, 3600L) { false })
                assertNull(store.readCurrent(now, 3600L) { true })
                assertEquals(listOf("not_authorized", "floor_unavailable"), reasons)
                val files = signedPackage(trusted, 2)
                val installed = requireNotNull(MusicBrainzIndexPackageProvisioner(
                    store, trusted.public, MusicBrainzIndexPackageSource { files[it]?.let(::ByteArrayInputStream) },
                ).currentManifest(now, 3600L) { true })
                reasons.clear()
                assertNotNull(store.readCurrent(now, 3600L) { true })
                val bundle = directory.resolve("musicbrainz-bundle-${installed.floor.manifestSha256}.bin")
                Files.write(bundle, byteArrayOf(0, 0, 0, 0))
                assertNull(store.readCurrent(now, 3600L) { true })
                assertEquals(installed.floor, store.currentFloor())
                Files.delete(bundle)
                assertNull(store.readCurrent(now, 3600L) { true })
                assertNull(store.readCurrent(now, 3600L) { false })
                assertEquals(listOf("verified", "invalid_bundle_header", "storage_io_failure",
                    "not_authorized"), reasons)
            }
        } finally {
            CatalogDecisionTrace.sink = old
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun corruptUpdateRollbackAndRotationRetainDurableFloor() {
        val directory = Files.createTempDirectory("mb-package-rotation")
        try {
            val first = key()
            var files = signedPackage(first, 2)
            val source = MusicBrainzIndexPackageSource { files[it]?.let(::ByteArrayInputStream) }
            val store = MusicBrainzDurableBundleStore(directory, first.public)
            val provisioner = MusicBrainzIndexPackageProvisioner(store, first.public, source)
            val initial = requireNotNull(provisioner.currentManifest(now, 3600L) { true })
            files = signedPackage(first, 3) + ("shard-0.bin" to shard.copyOf().apply {
                this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte()
            })
            assertEquals(initial.floor, provisioner.currentManifest(now, 3600L) { true }?.floor)
            files = signedPackage(first, 1)
            assertEquals(initial.floor, provisioner.currentManifest(now, 3600L) { true }?.floor)
            val rotated = key()
            val rotatedStore = MusicBrainzDurableBundleStore(directory, rotated.public)
            val rotatedProvisioner = MusicBrainzIndexPackageProvisioner(rotatedStore, rotated.public, source)
            assertNull(rotatedProvisioner.currentManifest(now, 3600L) { true })
            assertEquals(initial.floor, rotatedStore.currentFloor())
            files = signedPackage(rotated, 3)
            assertEquals(3L, rotatedProvisioner.currentManifest(now, 3600L) { true }?.floor?.generation)
            assertEquals(3L, rotatedStore.currentFloor()?.generation)
            assertNull(rotatedProvisioner.currentManifest(now + 3601L, 3600L) { true })
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun remoteGenerationRequiresExactSignedScopeAndReusesIdenticalShard() {
        val directory = Files.createTempDirectory("mb-remote-reuse")
        try {
            val trusted = key()
            val store = MusicBrainzDurableBundleStore(directory, trusted.public)
            var files = signedPackage(trusted, 2)
            val reads = mutableListOf<String>()
            val source = MusicBrainzIndexPackageSource { name ->
                reads += name
                files[name]?.let(::ByteArrayInputStream)
            }
            val initial = MusicBrainzIndexPackageProvisioner(store, trusted.public, source)
                .currentManifest(now, Long.MAX_VALUE) { true }
            assertEquals(2L, initial?.floor?.generation)
            files = signedPackage(trusted, 3)
            reads.clear()
            assertNull(MusicBrainzIndexPackageProvisioner(
                store, trusted.public, source, expectedGeneration = 4, expectedEntries = 1,
                allowFallback = false, reuseInstalledShards = true,
            ).currentManifest(now, Long.MAX_VALUE) { true })
            assertFalse("shard-0.bin" in reads)
            assertEquals(2L, store.currentFloor()?.generation)
            reads.clear()
            files = files - "shard-0.bin"
            val upgraded = MusicBrainzIndexPackageProvisioner(
                store, trusted.public, source, expectedGeneration = 3, expectedEntries = 1,
                allowFallback = false, reuseInstalledShards = true,
            ).currentManifest(now + 90L * 86400, Long.MAX_VALUE) { true }
            assertEquals(3L, upgraded?.floor?.generation)
            assertFalse("shard-0.bin" in reads)
            assertNotNull(store.readCurrent(now + 90L * 86400, Long.MAX_VALUE) { true })
            assertNull(store.readCurrent(snapshot - 1, Long.MAX_VALUE) { true })
        } finally { directory.toFile().deleteRecursively() }
    }

    @Test fun remoteCheckFailureRetainsFloorAndRetriesWithoutDailyThrottle() {
        val directory = Files.createTempDirectory("mb-remote-retry")
        try {
            val trusted = key()
            val store = MusicBrainzDurableBundleStore(directory, trusted.public)
            val files = signedPackage(trusted, 2)
            val source = MusicBrainzIndexPackageSource { files[it]?.let(::ByteArrayInputStream) }
            val updater = MusicBrainzIndexUpdateCoordinator(store, trusted.public)
            var calls = 0
            fun discover(): AriaIndexReleaseClient.Release? {
                calls++
                return if (calls == 1) null else AriaIndexReleaseClient.Release(2, 1, source)
            }
            assertNull(updater.refresh(now, Long.MAX_VALUE, 0, 1, { false }, ::discover))
            assertEquals(0, calls)
            assertNull(updater.refresh(now, Long.MAX_VALUE, 0, 1, { true }, ::discover))
            assertNull(updater.refresh(now, Long.MAX_VALUE, 1, 1, { true }, ::discover))
            assertEquals(1, calls)
            val installed = updater.refresh(now, Long.MAX_VALUE, 900_000, 1, { true }, ::discover)
            assertEquals(2L, installed?.floor?.generation)
            assertEquals(2, calls)
            assertNull(updater.refresh(now, Long.MAX_VALUE, 900_001, 1, { true }, ::discover))
            assertEquals(2, calls)
            assertNotNull(updater.refresh(now, Long.MAX_VALUE, 900_002, 2, { true }, ::discover))
            assertEquals(3, calls)
            assertEquals(installed?.floor, store.currentFloor())
        } finally { directory.toFile().deleteRecursively() }
    }

    @Test fun remoteRollbackAndRevocationPreserveCommittedGeneration() {
        val directory = Files.createTempDirectory("mb-remote-revocation")
        try {
            val trusted = key()
            val store = MusicBrainzDurableBundleStore(directory, trusted.public)
            val local = signedPackage(trusted, 2)
            val initial = requireNotNull(MusicBrainzIndexPackageProvisioner(
                store, trusted.public,
                MusicBrainzIndexPackageSource { local[it]?.let(::ByteArrayInputStream) },
            ).currentManifest(now, Long.MAX_VALUE) { true })
            val updater = MusicBrainzIndexUpdateCoordinator(store, trusted.public)
            val reads = mutableListOf<String>()
            var authorized = true
            var remote = signedPackage(trusted, 1)
            val source = MusicBrainzIndexPackageSource { name ->
                reads += name
                remote[name]?.let(::ByteArrayInputStream)
            }
            assertNull(updater.refresh(now, Long.MAX_VALUE, 0, 1, { authorized }) {
                AriaIndexReleaseClient.Release(1, 1, source)
            })
            assertTrue("Rollback must not open release assets", reads.isEmpty())
            assertEquals(initial.floor, store.currentFloor())

            remote = signedPackage(trusted, 3)
            val revokingSource = MusicBrainzIndexPackageSource { name ->
                reads += name
                if (name == "signature.der") authorized = false
                remote[name]?.let(::ByteArrayInputStream)
            }
            assertNull(updater.refresh(now, Long.MAX_VALUE, 900_000, 1, { authorized }) {
                AriaIndexReleaseClient.Release(3, 1, revokingSource)
            })
            assertEquals(listOf("manifest.bin", "signature.der"), reads)
            assertEquals(initial.floor, store.currentFloor())

            // Replacing the credential starts a new attempt independently of the old cooldown.
            authorized = true
            reads.clear()
            val upgraded = updater.refresh(now, Long.MAX_VALUE, 900_001, 2, { authorized }) {
                AriaIndexReleaseClient.Release(3, 1, source)
            }
            assertEquals(3L, upgraded?.floor?.generation)
            assertEquals(upgraded?.floor, store.currentFloor())
            assertNotNull(store.readCurrent(now, Long.MAX_VALUE) { true })
        } finally { directory.toFile().deleteRecursively() }
    }

    @Test fun boundedSourceAndP256TrustAnchorRejectUnexpectedInputs() {
        val source = MusicBrainzIndexPackageSource { ByteArrayInputStream(ByteArray(9)) }
        assertNull(readMusicBrainzIndexFile(source, "signature.der", 8))
        assertEquals(9, readMusicBrainzIndexFile(source, "signature.der", 9)?.size)
        assertNull(decodeMusicBrainzIndexTrustKey(ByteArray(8)))
        val trusted = key()
        assertArrayEquals(trusted.public.encoded, decodeMusicBrainzIndexTrustKey(trusted.public.encoded)?.encoded)
        val wrongCurve = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp384r1"))
        }.generateKeyPair()
        assertNull(decodeMusicBrainzIndexTrustKey(wrongCurve.public.encoded))
    }
}
