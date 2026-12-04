package com.music.aria

import com.music.aria.data.catalog.metadata.MusicBrainzCompactShardDescriptor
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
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
                store(directory), MusicBrainzShardLookupAdapter(), { gate },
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

}
