package com.music.aria

import com.music.aria.data.catalog.metadata.MusicBrainzCompactShardDescriptor
import com.music.aria.data.catalog.metadata.BoundedMusicBrainzTransport
import com.music.aria.data.catalog.metadata.MusicBrainzClient
import com.music.aria.data.catalog.metadata.MusicBrainzManifestBundleAdmission
import com.music.aria.data.catalog.metadata.MusicBrainzRateLimiter
import com.music.aria.data.catalog.metadata.MusicBrainzShardResolutionStatus
import com.music.aria.data.catalog.metadata.MUSICBRAINZ_BOUNDED_RESPONSE_MAX_BYTES
import com.music.aria.data.catalog.metadata.MusicBrainzDurableBundleStore
import com.music.aria.data.catalog.metadata.MusicBrainzShardLookupAdapter
import com.music.aria.data.catalog.metadata.MusicBrainzSignedShardSessionResult
import com.music.aria.data.catalog.metadata.MusicBrainzTransport
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCapabilityPolicy
import com.music.aria.data.providers.ProviderCapabilityRegistry
import com.music.aria.data.providers.ProviderChoice
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadiness
import com.music.aria.ui.MusicBrainzIndexGenreDiscoveryLeaseSession
import com.music.aria.ui.MusicBrainzIndexGenreDiscoveryRequest
import com.music.aria.ui.MusicBrainzIndexGenreDiscoverySession
import com.music.aria.ui.acquireMusicBrainzIndexGenreDiscoveryLease
import com.music.aria.ui.MusicBrainzInstalledIndexDiscoveryCoordinator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.security.Signature
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.Properties
import java.security.spec.ECGenParameterSpec
import java.util.UUID

class MusicBrainzInstalledIndexDiscoveryCoordinatorTest {
    private val unusedTransport = object : MusicBrainzTransport {
        override suspend fun get(
            path: String,
            parameters: Map<String, String>,
            userAgent: String,
        ): String = error("coordinator fail-closed test must not issue network requests")
    }
    private fun unusedAdapter() = MusicBrainzShardLookupAdapter(
        authorizedMusicBrainzClient(unusedTransport),
    )
    private val mb = BuiltInProviderKeys.MUSICBRAINZ
    private val request = MusicBrainzIndexGenreDiscoveryRequest(
        route = "mb:jazz-fusion",
        generation = 7,
        descriptor = MusicBrainzCompactShardDescriptor(
            UUID(1L, 2L), "jazz fusion", 1_800_000_000L, 12, "a".repeat(64),
        ),
    )
    private fun store(directory: java.nio.file.Path): MusicBrainzDurableBundleStore {
        val key = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        return MusicBrainzDurableBundleStore(directory, key.public)
    }

    @Test fun registryCapabilityBlocksIndexBeforeAnyDiskOrNetworkRead() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("mb-coordinator-policy")
        try {
            val entries = ProviderCapabilityRegistry.inventory()
            val descriptors = ProviderCapabilityRegistry.descriptorsFrom(entries)
            val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
                descriptors = descriptors,
                choices = mapOf(
                    ProviderCapability.CATALOG_SEARCH to listOf(ProviderChoice(mb, true, 0)),
                    ProviderCapability.COMMUNITY_DISCOVERY to listOf(ProviderChoice(mb, true, 0)),
                ),
            ))
            val coordinator = MusicBrainzInstalledIndexDiscoveryCoordinator(
                store(directory), unusedAdapter(), { gate },
                clock = { 1_800_000_000L }, maxSnapshotAgeSeconds = 86_400,
            )
            val result = coordinator.resolve(request, activeRequest = { request })
            assertNull(result)
            assertTrue(java.nio.file.Files.list(directory).use { it.count() == 0L })
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun staleRouteGenerationBlocksIndexBeforeAnyDiskOrNetworkRead() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("mb-coordinator-route")
        try {
            val capabilities = setOf(ProviderCapability.CATALOG_SEARCH, ProviderCapability.COMMUNITY_DISCOVERY)
            val descriptor = com.music.aria.data.providers.ProviderDescriptor(
                mb, capabilities, readiness = ProviderReadiness.READY,
            )
            val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
                descriptors = listOf(descriptor),
                choices = mapOf(
                    ProviderCapability.CATALOG_SEARCH to listOf(ProviderChoice(mb, true, 0)),
                    ProviderCapability.COMMUNITY_DISCOVERY to listOf(ProviderChoice(mb, true, 0)),
                ),
            ))
            val coordinator = MusicBrainzInstalledIndexDiscoveryCoordinator(
                store(directory), unusedAdapter(), { gate },
                clock = { 1_800_000_000L }, maxSnapshotAgeSeconds = 86_400,
            )
            assertNull(coordinator.resolve(request, activeRequest = { request.copy(generation = 8) }))
            assertTrue(java.nio.file.Files.list(directory).use { it.findAny().isEmpty })
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
    @Test fun heldIndexSessionIsRejectedWhenRuntimePolicyGateInstanceChanges() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("mb-coordinator-gate-replaced")
        try {
            fun readyGate(): ProviderPolicyGate {
                val descriptor = com.music.aria.data.providers.ProviderDescriptor(
                    mb,
                    setOf(ProviderCapability.CATALOG_SEARCH, ProviderCapability.COMMUNITY_DISCOVERY),
                    readiness = ProviderReadiness.READY,
                )
                return ProviderPolicyGate(ProviderCapabilityPolicy(
                    descriptors = listOf(descriptor),
                    choices = mapOf(
                        ProviderCapability.CATALOG_SEARCH to listOf(ProviderChoice(mb, true, 0)),
                        ProviderCapability.COMMUNITY_DISCOVERY to listOf(ProviderChoice(mb, true, 0)),
                    ),
                ))
            }
            val oldGate = readyGate()
            val newGate = readyGate()
            val lease = requireNotNull(acquireMusicBrainzIndexGenreDiscoveryLease(oldGate))
            val state = MusicBrainzIndexGenreDiscoveryLeaseSession(
                MusicBrainzIndexGenreDiscoverySession(
                    request,
                    MusicBrainzSignedShardSessionResult.GenerationUnavailableOrSuperseded,
                ),
                lease,
                oldGate,
            )
            val coordinator = MusicBrainzInstalledIndexDiscoveryCoordinator(
                store(directory), unusedAdapter(), { newGate },
                clock = { 1_800_000_000L }, maxSnapshotAgeSeconds = 86_400,
            )
            assertNull(coordinator.currentResolution(
                state, activeRequest = { request }, maxLiveProofAgeSeconds = 300,
            ))
            assertNull(coordinator.currentResolution(
                state, activeRequest = { request.copy(generation = 8) }, maxLiveProofAgeSeconds = 300,
            ))
            assertTrue(java.nio.file.Files.list(directory).use { it.count() == 0L })
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun installedCoordinatorResolvesOneAuthenticatedCandidateWithExplicitCommunityLease() = runBlocking {
        val properties = Properties().apply {
            requireNotNull(MusicBrainzCompactManifestTest::class.java.getResourceAsStream("/musicbrainz-compact-shard-synthetic.properties"))
                .use { load(it) }
        }
        println("MB_POSITIVE_PHASE fixture-loaded")
        val shardBytes = Base64.getDecoder().decode(properties.getProperty("payload_base64"))
        val genre = UUID.fromString(properties.getProperty("genre_mbid"))
        val tag = properties.getProperty("exact_tag")
        val snapshot = properties.getProperty("snapshot").toLong()
        val now = snapshot + 60L
        val digest = MessageDigest.getInstance("SHA-256").digest(shardBytes)
        val key = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val manifest = ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { out ->
                out.write("ARIAMBMF".toByteArray(Charsets.US_ASCII))
                out.writeShort(1)
                out.writeLong(2L)
                out.writeLong(snapshot)
                out.writeShort(1)
                out.writeLong(genre.mostSignificantBits)
                out.writeLong(genre.leastSignificantBits)
                val tagBytes = tag.toByteArray(Charsets.UTF_8)
                out.writeShort(tagBytes.size)
                out.write(tagBytes)
                out.writeShort(12)
                out.writeInt(shardBytes.size)
                out.write(digest)
            }
        }.toByteArray()
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(key.private)
        signer.update(manifest)
        val signature = signer.sign()
        println("MB_POSITIVE_PHASE manifest-signed")
        val directory = java.nio.file.Files.createTempDirectory("mb-coordinator-positive")
        try {
            val store = MusicBrainzDurableBundleStore(directory, key.public)
            val installed = store.install(manifest, signature, listOf(shardBytes), now, 3600L, true) { true }
                as MusicBrainzManifestBundleAdmission.Available
            println("MB_POSITIVE_PHASE bundle-installed")
            val descriptor = installed.manifest.entries.single().descriptor
            val candidates = installed.shards.single().shard.candidates.associateBy { it.recordingMbid }
            val releaseId = UUID(0x5000L, Long.MIN_VALUE + 1L)
            val releaseGroupId = UUID(0x5000L, Long.MIN_VALUE + 2L)
            val trackId = UUID(0x5000L, Long.MIN_VALUE + 3L)
            val calls = mutableListOf<String>()
            var lastRecording: UUID? = null
            val transport = object : MusicBrainzTransport, BoundedMusicBrainzTransport {
                override suspend fun get(
                    path: String,
                    parameters: Map<String, String>,
                    userAgent: String,
                ): String = error("unbounded MusicBrainz transport must never be used")
                override suspend fun getLimited(
                    path: String,
                    parameters: Map<String, String>,
                    userAgent: String,
                    maxResponseBytes: Long,
                ): String {
                    assertEquals(MUSICBRAINZ_BOUNDED_RESPONSE_MAX_BYTES, maxResponseBytes)
                    calls += path
                    if (path.startsWith("recording/")) {
                        val id = UUID.fromString(path.removePrefix("recording/"))
                        lastRecording = id
                        val candidate = requireNotNull(candidates[id])
                        val credits = candidate.orderedArtistMbids.joinToString(
                            separator = ",", prefix = "[", postfix = "]",
                        ) { artistId ->
                            val name = "Artist ${artistId.toString().take(8)}"
                            """{"name":"$name","artist":{"id":"$artistId","name":"$name"}}"""
                        }
                        return """{"id":"$id","title":"Synthetic Song","video":false,"tags":[{"name":"$tag","count":${candidate.netVotes}}],"artist-credit":$credits,"releases":[{"id":"$releaseId","status":"Official","release-group":{"id":"$releaseGroupId","primary-type":"Album"}}]}"""
                    }
                    if (path == "release/$releaseId") {
                        val id = requireNotNull(lastRecording)
                        return """{"id":"$releaseId","status":"Official","release-group":{"id":"$releaseGroupId","primary-type":"Album"},"media":[{"format":"CD","track-count":1,"tracks":[{"id":"$trackId","title":"Synthetic Song","position":1,"recording":{"id":"$id"}}]}]}"""
                    }
                    error("unexpected MusicBrainz request: $path")
                }
            }
            fun readyGate() = ProviderPolicyGate(ProviderCapabilityPolicy(
                descriptors = listOf(com.music.aria.data.providers.ProviderDescriptor(
                    mb,
                    setOf(ProviderCapability.CATALOG_SEARCH, ProviderCapability.COMMUNITY_DISCOVERY),
                    readiness = ProviderReadiness.READY,
                )),
                choices = mapOf(
                    ProviderCapability.CATALOG_SEARCH to listOf(ProviderChoice(mb, true, 0)),
                    ProviderCapability.COMMUNITY_DISCOVERY to listOf(ProviderChoice(mb, true, 0)),
                ),
            ))
            var currentGate = readyGate()
            val client = MusicBrainzClient(
                transport = transport,
                rateLimiter = MusicBrainzRateLimiter(delayMillis = {}),
                admission = { currentGate },
            )
            val coordinator = MusicBrainzInstalledIndexDiscoveryCoordinator(
                store,
                MusicBrainzShardLookupAdapter(client, clock = { now }),
                { currentGate },
                clock = { now },
                maxSnapshotAgeSeconds = 3600L,
            )
            val request = MusicBrainzIndexGenreDiscoveryRequest("mb:$tag", 11L, descriptor)
            var activeRequest: MusicBrainzIndexGenreDiscoveryRequest? = request
            println("MB_POSITIVE_PHASE coordinator-ready")
            val state = requireNotNull(coordinator.resolve(
                request,
                activeRequest = { activeRequest },
                limit = 1,
                maxLookups = 1,
            ))
            println("MB_POSITIVE_PHASE resolve-returned")
            val signed = state.session.signed as MusicBrainzSignedShardSessionResult.Resolved
            assertEquals(MusicBrainzShardResolutionStatus.TARGET_REACHED, signed.result.status)
            assertEquals(descriptor, signed.descriptor)
            println("MB_POSITIVE_PHASE current-resolution-start")
            val projected = requireNotNull(coordinator.currentResolution(
                state,
                activeRequest = { activeRequest },
                nowEpochSeconds = now,
                maxLiveProofAgeSeconds = 300L,
            ))
            assertEquals(MusicBrainzShardResolutionStatus.TARGET_REACHED, projected.status)
            assertEquals(1, projected.candidates.size)
            println("MB_POSITIVE_PHASE projected calls=${calls.size}")
            assertEquals(2, calls.size)
            assertTrue(calls.first().startsWith("recording/"))
            assertEquals("release/$releaseId", calls.last())
            activeRequest = request.copy(generation = 12L)
            assertNull(coordinator.currentResolution(
                state, activeRequest = { activeRequest }, nowEpochSeconds = now, maxLiveProofAgeSeconds = 300L,
            ))
            activeRequest = request
            currentGate = readyGate()
            assertNull(coordinator.currentResolution(
                state, activeRequest = { activeRequest }, nowEpochSeconds = now, maxLiveProofAgeSeconds = 300L,
            ))
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

}
