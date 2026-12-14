package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class ItunesGenreDiscoverySessionTest {
    private fun edition(id: Long, genre: String) = ItunesEditorialRelease(
        appleScopedId = "itunes:br:album:$id", appleCollectionId = id, storefront = "br",
        title = "Album $id", artistName = "Artist", artistId = 7,
        releaseDate = null, genre = genre, format = ItunesEditorialReleaseFormat.ALBUM,
        artworkUrl = null, trackCount = 2, tracks = emptyList(),
        musicBrainzReleaseGroupId = null, musicBrainzArtistId = null,
        musicBrainzRecordingIds = emptyMap(),
    )

    private fun policy(enabled: Boolean) = ProviderCapabilityPolicy(
        descriptors = listOf(BuiltInProviderDescriptors.itunes(ProviderReadiness.READY)),
        choices = mapOf(ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(
            ProviderChoice(BuiltInProviderKeys.ITUNES, enabled, 0),
        )),
    )

    @Test fun completedFrontierDoesNotProbeAgainWhenCooldownExpires() = runBlocking {
        val now = java.util.concurrent.atomic.AtomicLong(0)
        val requests = java.util.concurrent.atomic.AtomicInteger(0)
        val gate = ProviderPolicyGate(policy(true))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ItunesGenreDiscoverySession(scope, { gate },
            AppleNativeGenreSearchSource { _, _ ->
                requests.incrementAndGet()
                AppleEditorialLoad.Success(emptyList(), AppleEditorialReadState.COMPLETE)
            }, now::get)
        try {
            val seeds = listOf(edition(1, "Jazz"))
            session.load(seeds)
            withTimeout(5000) { session.evidence.first { it.isNotEmpty() } }
            assertEquals(1, requests.get())
            now.set(61_000)
            session.load(seeds)
            delay(100)
            assertEquals(1, requests.get())
        } finally {
            scope.cancel()
        }
    }

    @Test fun expiredFrontierCannotAuthorizeRoutesAndCanRestart() = runBlocking {
        var now = 0L
        val gate = ProviderPolicyGate(policy(true))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ItunesGenreDiscoverySession(scope, { gate },
            AppleNativeGenreSearchSource { _, _ ->
                AppleEditorialLoad.Success(listOf(edition(2, "Soul Jazz")), AppleEditorialReadState.COMPLETE)
            }, { now })
        try {
            val seeds = listOf(edition(1, "Jazz"))
            session.load(seeds)
            withTimeout(5000) { session.evidence.first { it.any { row -> row.appleCollectionId == 2L } } }
            assertTrue(session.currentEvidence().isNotEmpty())
            now = 5L * 60 * 60 * 1000
            assertTrue(session.currentEvidence().isEmpty())
            session.purgeRevoked()
            assertTrue(session.evidence.value.isEmpty())
            session.load(seeds)
            withTimeout(5000) { session.evidence.first { it.isNotEmpty() } }
            gate.replace(policy(false))
            assertTrue(session.currentEvidence().isEmpty())
            session.purgeRevoked()
            assertTrue(session.evidence.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }
}
