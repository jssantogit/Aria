package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AmsRatedSongMetadataTest {
    private val cap = ProviderCapability.EDITORIAL_DISCOGRAPHY
    private val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
    private fun policy(enabled: Boolean) = ProviderCapabilityPolicy(
        listOf(ProviderDescriptor(key, setOf(cap), ProviderReadiness.READY)),
        mapOf(cap to listOf(ProviderChoice(key, enabled, 0))),
    )
    private fun song(id: String) =
        """{"id":"$id","type":"songs","attributes":{"name":"Song $id","artistName":"Rated Artist",
            "albumName":"Exact Album","genreNames":["K-Pop","Pop"],"durationInMillis":180000,
            "trackNumber":1,"discNumber":1,"url":"https://music.apple.com/br/album/exact/42?i=$id"}}"""

    @Test fun readsOnlyRatedPublicIDsInBatchesAndRetainsPartialResultOnThrottle() = runBlocking {
        val batches = mutableListOf<List<String>>()
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { capability, path, args ->
            assertEquals(cap, capability)
            assertEquals("/v1/catalog/br/songs", path)
            assertEquals(setOf("ids"), args.keys)
            val requested = args.getValue("ids").split(',')
            batches += requested
            if (batches.size == 3) throw AppleMusicWebHttpException(429)
            """{"data":[${requested.joinToString(",") { song(it) }}]}"""
        })
        val rows = collectAmsRatedSongMetadata(catalog, "br", (1..850).map(Int::toString))
        assertEquals(listOf(100, 100, 100), batches.map(List<String>::size))
        assertEquals((1..200).map(Int::toString).toSet(), rows.keys)
        assertEquals("42", rows["1"]?.albumId)
        assertEquals(listOf("K-Pop", "Pop"), rows["1"]?.genreNames)
    }

    @Test fun rejectsUnrequestedWrongKindAndDuplicateResourceIDsWithoutLosingEarlierBatch() = runBlocking {
        var calls = 0
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { _, _, _ ->
            val rows = when (++calls) {
                1 -> song("1")
                2 -> song("99999")
                3 -> song("201").replace("\"songs\"", "\"albums\"")
                else -> "${song("301")},${song("301")}"
            }
            """{"data":[$rows]}"""
        })
        assertEquals(setOf("1"), collectAmsRatedSongMetadata(catalog, "br", (1..400).map(Int::toString)).keys)
        assertEquals(4, calls)
    }

    @Test fun sameScopeCacheCoalescesPartialAndNeverLeaksAcrossLeaseGeneration() = runBlocking {
        val owner = ProviderPolicyGate(policy(true))
        var now = 0L
        val cache = AmsRatedSongMetadataCache { now }
        var calls = 0
        suspend fun request(ids: List<String>, network: Boolean = true) =
            cache.read(owner, { owner }, "br", ids, network) { missing ->
                calls++
                missing.filter { it != "2" }.associateWith { AppleMusicWebItem(it, AppleMusicWebKind.SONG, "br", it) }
            }
        assertEquals(setOf("1"), request(listOf("1", "2")).keys)
        assertTrue(request(listOf("2", "3"), network = false).isEmpty())
        assertEquals(setOf("1"), request(listOf("1", "2")).keys)
        assertEquals(1, calls)
        now = 60_001
        request(listOf("2"))
        assertEquals(2, calls)
        owner.replace(policy(false))
        assertTrue(request(listOf("1")).isEmpty())
        owner.replace(policy(true))
        assertTrue(request(listOf("1"), network = false).isEmpty())
        assertEquals(2, calls)
    }
}
