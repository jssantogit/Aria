package com.music.aria

import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.BuiltInProviderDescriptors
import com.music.aria.data.providers.PolicyGuardedCoverArtArchiveTransport
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCapabilityPolicy
import com.music.aria.data.providers.ProviderChoice
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadiness
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.awaitCancellation
import com.music.aria.data.catalog.metadata.CoverArtSize
import com.music.aria.data.catalog.metadata.CoverArtArchive
import com.music.aria.data.catalog.metadata.CoverArtArchiveResponse
import com.music.aria.data.catalog.metadata.CoverArtArchiveTransport
import com.music.aria.data.catalog.metadata.MusicBrainzCoverArtCacheEntry
import com.music.aria.data.catalog.metadata.MusicBrainzCoverArtStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.Assert.assertFalse
import com.music.aria.ui.CatalogDecisionTrace

class CoverArtArchiveFallbackTest {
    @Test fun publicCoverDiagnosticsDistinguishCacheAbsenceAndTransientFailure() = runBlocking {
        val events = mutableListOf<Map<String, String>>()
        val prior = CatalogDecisionTrace.sink
        CatalogDecisionTrace.sink = object : CatalogDecisionTrace.Sink {
            override fun enabled() = true
            override fun record(fields: Map<String, String>) { events += fields }
        }
        try {
            for ((status, expected, cached) in listOf(
                Triple(200, "found", "positive_cache_hit"),
                Triple(404, "missing", "negative_cache_hit"),
                Triple(503, "unavailable", null),
            )) {
                events.clear()
                var requests = 0
                val archive = CoverArtArchive(object : CoverArtArchiveTransport {
                    override suspend fun get(path: String): CoverArtArchiveResponse {
                        requests++
                        return CoverArtArchiveResponse(status, if (status == 200)
                            """{"images":[{"front":true,"approved":true,"types":["Front"],"image":"https://archive.org/front.jpg"}]}"""
                            else null)
                    }
                })
                val flows = (1..2).map {
                    requireNotNull(CatalogDecisionTrace.begin(
                        BuiltInProviderKeys.MUSICBRAINZ, null, "archive_shelf_artwork",
                    ))
                }
                for (flow in flows) {
                    CatalogDecisionTrace.within(flow) {
                        archive.findPublicGroupFront(group)
                    }
                }
                val outcomes = events.filter { it["stage"] == "cover_lookup_result" }
                assertEquals(listOf(expected, expected), outcomes.map { it["reason"] })
                assertEquals(flows.map { it.id }, outcomes.map { it["catalogFlow"] })
                assertEquals(if (cached == null) 2 else 1, requests)
                val admissions = events.filter { it["reason"] == "network_admitted" }
                assertEquals(requests, admissions.size)
                assertEquals(true, admissions.all { it["count_queue_wait_ms"]?.toLongOrNull() != null })
                if (cached != null) assertEquals(1, events.count { it["reason"] == cached })
                assertFalse(events.toString().contains(group))
                assertFalse(events.toString().contains("https://archive.org"))
            }
        } finally {
            CatalogDecisionTrace.sink = prior
        }
    }

    @Test fun malformedPublicImageArrayDoesNotPoisonNegativeCache() = runBlocking {
        var requests = 0
        val archive = CoverArtArchive(object : CoverArtArchiveTransport {
            override suspend fun get(path: String): CoverArtArchiveResponse {
                requests++
                return CoverArtArchiveResponse(200, if (requests == 1)
                    """{"images":[null,17]}"""
                    else """{"images":[null,{"front":true,"approved":true,"types":["Front"],"image":"https://archive.org/recovered.jpg"}]}""")
            }
        })
        assertNull(archive.findPublicGroupFront(group))
        assertEquals("https://archive.org/recovered.jpg", archive.findPublicGroupFront(group))
        assertEquals("https://archive.org/recovered.jpg", archive.findPublicGroupFront(group))
        assertEquals(2, requests)
    }

    @Test fun publicGroupThumbnailAndHeroShareVerifiedFrontEvidence() = runBlocking {
        var requests = 0
        val archive = CoverArtArchive(object : CoverArtArchiveTransport {
            override suspend fun get(path: String): CoverArtArchiveResponse {
                requests++
                assertEquals("release-group/$group", path)
                return CoverArtArchiveResponse(200, """{"images":[
                    {"front":true,"approved":true,"types":["Front"],"thumbnails":{
                        "500":"https://archive.org/group-500.jpg",
                        "1200":"https://archive.org/group-1200.jpg"}}
                ]}""")
            }
        })
        assertEquals("https://archive.org/group-500.jpg",
            archive.findPublicGroupFront(group, CoverArtSize.THUMBNAIL))
        assertEquals("https://archive.org/group-1200.jpg", archive.findPublicGroupFront(group))
        assertEquals(1, requests)
    }

    @Test fun cachedPublicCoverDoesNotWaitForOccupiedNetworkWorker() = runBlocking {
        val permits = kotlinx.coroutines.sync.Semaphore(1)
        var requests = 0
        val archive = CoverArtArchive(object : CoverArtArchiveTransport {
            override suspend fun get(path: String): CoverArtArchiveResponse {
                requests++
                return CoverArtArchiveResponse(200, """{"images":[
                    {"front":true,"approved":true,"types":["Front"],"image":"https://archive.org/front.jpg"}
                ]}""")
            }
        }, networkPermits = permits)
        assertEquals("https://archive.org/front.jpg", archive.findPublicGroupFront(group))
        permits.acquire()
        try {
            assertEquals("https://archive.org/front.jpg", withTimeout(1000L) {
                archive.findPublicGroupFront(group, CoverArtSize.THUMBNAIL)
            })
        } finally {
            permits.release()
        }
        assertEquals(1, requests)
    }

    @Test fun queuedPublicCoverRechecksOriginalAuthorizationBeforeNetwork() = runBlocking {
        val permits = kotlinx.coroutines.sync.Semaphore(1)
        var requests = 0
        var authorized = true
        val archive = CoverArtArchive(object : CoverArtArchiveTransport {
            override suspend fun get(path: String): CoverArtArchiveResponse {
                requests++
                return CoverArtArchiveResponse(404, null)
            }
        }, networkPermits = permits)
        permits.acquire()
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            archive.findPublicGroupFront(group, CoverArtSize.THUMBNAIL) { authorized }
        }
        authorized = false
        permits.release()
        assertNull(withTimeout(1000L) { pending.await() })
        assertEquals(0, requests)
        authorized = true
        assertNull(archive.findPublicGroupFront(group, CoverArtSize.THUMBNAIL) { authorized })
        assertEquals(1, requests)
    }

    @Test fun revokedRequestCannotPersistPositiveOrNegativeCoverEvidence() = runBlocking {
        for (status in listOf(200, 404)) {
            var authorized = true
            var requests = 0
            val writes = mutableListOf<MusicBrainzCoverArtCacheEntry>()
            val archive = CoverArtArchive(
                transport = object : CoverArtArchiveTransport {
                    override suspend fun get(path: String): CoverArtArchiveResponse {
                        requests++
                        if (requests == 1) authorized = false
                        return CoverArtArchiveResponse(status, if (status == 200)
                            """{"images":[{"front":true,"approved":true,"types":["Front"],"image":"https://archive.org/front.jpg"}]}"""
                            else null)
                    }
                },
                store = object : MusicBrainzCoverArtStore {
                    override suspend fun read(type: String, mbid: String) =
                        writes.lastOrNull { it.entityType == type && it.mbid == mbid }
                    override suspend fun write(value: MusicBrainzCoverArtCacheEntry) {
                        writes += value
                    }
                },
            )
            assertNull(archive.findPublicGroupFront(group) { authorized })
            assertEquals(0, writes.size)
            authorized = true
            assertEquals(if (status == 200) "https://archive.org/front.jpg" else null,
                archive.findPublicGroupFront(group) { authorized })
            assertEquals(2, requests)
            assertEquals(1, writes.size)
        }
    }

    @Test fun publicGroupFrontDoesNotReadLegacyCoversOrAdmitUnapprovedOrPosterArt() = runBlocking {
        val readTypes = mutableListOf<String>()
        val writes = mutableListOf<MusicBrainzCoverArtCacheEntry>()
        val transport = object : CoverArtArchiveTransport {
            override suspend fun get(path: String): CoverArtArchiveResponse {
                assertEquals("release-group/$group", path)
                return CoverArtArchiveResponse(200, """{"images":[
                  {"front":true,"approved":true,"types":["Poster"],"image":"https://coverartarchive.org/poster.jpg"},
                  {"front":true,"types":["Front"],"image":"https://coverartarchive.org/unapproved.jpg"},
                  {"front":true,"approved":true,"types":["Front"],"image":"https://coverartarchive.org/verified.jpg"}
                ]}""")
            }
        }
        val archive = CoverArtArchive(transport, object : MusicBrainzCoverArtStore {
            override suspend fun read(type: String, mbid: String): MusicBrainzCoverArtCacheEntry? {
                readTypes += type
                return MusicBrainzCoverArtCacheEntry(
                    "release-group", mbid, "https://coverartarchive.org/legacy.jpg", 1000L,
                )
            }
            override suspend fun write(value: MusicBrainzCoverArtCacheEntry) { writes += value }
        }, nowEpochMs = { 1001L })
        assertEquals("https://coverartarchive.org/verified.jpg", archive.findPublicGroupFront(group))
        assertEquals(listOf("public-release-group"), readTypes)
        assertEquals("public-release-group", writes.single().entityType)
        assertEquals("release-group:public-front-v1",
            com.music.aria.data.catalog.metadata.verifiedFrontCacheType(writes.single().entityType))
        assertNull(archive.findPublicGroupFront("not-an-id"))
    }

    @Test fun revokedArchiveCannotPublishPreviouslyVerifiedCachedArtwork(): Unit = runBlocking {
        val key = BuiltInProviderKeys.COVER_ART_ARCHIVE
        fun policy(enabled: Boolean) = ProviderCapabilityPolicy(
            descriptors = listOf(BuiltInProviderDescriptors.coverArtArchive()),
            choices = mapOf(ProviderCapability.RELEASE_ARTWORK to listOf(
                ProviderChoice(key, enabled, 0),
            )),
        )
        val gate = ProviderPolicyGate(policy(true))
        var networkCalls = 0
        var cacheReads = 0
        val archive = CoverArtArchive(
            transport = PolicyGuardedCoverArtArchiveTransport(
                delegate = object : CoverArtArchiveTransport {
                    override suspend fun get(path: String): CoverArtArchiveResponse {
                        networkCalls++
                        return CoverArtArchiveResponse(500, null)
                    }
                },
                gateProvider = { gate },
            ),
            store = object : MusicBrainzCoverArtStore {
                override suspend fun read(type: String, mbid: String): MusicBrainzCoverArtCacheEntry? {
                    cacheReads++
                    return MusicBrainzCoverArtCacheEntry(
                        "verified-artist-group", mbid,
                        "https://coverartarchive.org/release-group/$mbid/front-250",
                        1_000L,
                    )
                }
                override suspend fun readVerifiedGroupFronts(mbids: List<String>) =
                    mbids.mapNotNull { read("verified-artist-group", it) }
                override suspend fun write(value: MusicBrainzCoverArtCacheEntry) = Unit
            },
            nowEpochMs = { 1_001L },
        )
        assertEquals(
            "https://coverartarchive.org/release-group/$group/front-250",
            archive.cachedVerifiedGroupCover(group),
        )
        gate.replace(policy(false))
        assertNull(archive.cachedVerifiedGroupCover(group))
        assertEquals(emptyMap<String, String>(), archive.cachedVerifiedGroupCovers(listOf(group)))
        assertNull(archive.findCover(release, group))
        assertEquals(1, cacheReads)
        assertEquals(0, networkCalls)
    }

    @Test fun revokedArchiveCancelsInFlightHttpWithoutGroupFallback(): Unit = runBlocking {
        val key = BuiltInProviderKeys.COVER_ART_ARCHIVE
        fun policy(enabled: Boolean) = ProviderCapabilityPolicy(
            descriptors = listOf(BuiltInProviderDescriptors.coverArtArchive()),
            choices = mapOf(ProviderCapability.RELEASE_ARTWORK to listOf(
                ProviderChoice(key, enabled, 0),
            )),
        )
        val gate = ProviderPolicyGate(policy(true))
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        var calls = 0
        val archive = CoverArtArchive(
            transport = PolicyGuardedCoverArtArchiveTransport(
                delegate = object : CoverArtArchiveTransport {
                    override suspend fun get(path: String): CoverArtArchiveResponse {
                        calls++
                        started.complete(Unit)
                        try { awaitCancellation() }
                        finally { cancelled.complete(Unit) }
                    }
                },
                gateProvider = { gate },
            ),
        )
        val request = async { archive.findCover(release, group) }
        withTimeout(2_000) { started.await() }
        gate.replace(policy(false))
        withTimeout(2_000) { cancelled.await() }
        assertNull(withTimeout(2_000) { request.await() })
        assertEquals(1, calls)
    }

    @Test fun stalledCoverApiRequestIsBoundedAndMayRecoverOnRetry() = runBlocking {
        var calls = 0
        val archive = CoverArtArchive(
            transport = object : CoverArtArchiveTransport {
                override suspend fun get(path: String): CoverArtArchiveResponse {
                    calls++
                    if (calls == 1) kotlinx.coroutines.delay(120L)
                    return CoverArtArchiveResponse(200,
                        """{"images":[{"front":true,"types":["Front"],
                        "image":"https://archive.org/recovered-cover.jpg"}]}""")
                }
            },
            requestTimeoutMs = 20L,
        )
        assertNull(archive.findCover(release, null))
        assertEquals("https://archive.org/recovered-cover.jpg",
            archive.findCover(release, null))
        assertEquals(2, calls)
    }

    @Test fun exactRecordingCandidateGetsBoundedExtraTimeWithoutChangingOrdinaryReleaseBudget() = runBlocking {
        var calls = 0
        var allowed = true
        val archive = CoverArtArchive(
            transport = object : CoverArtArchiveTransport {
                override suspend fun get(path: String): CoverArtArchiveResponse {
                    calls++
                    assertEquals("release/$release", path)
                    kotlinx.coroutines.delay(150L)
                    return CoverArtArchiveResponse(200,
                        """{"images":[{"front":true,"approved":true,"types":["Front"],"image":"https://archive.org/recording-front.jpg"}]}""")
                }
            },
            requestTimeoutMs = 20L,
            recordingRequestTimeoutMs = 1000L,
        )
        assertNull(archive.findPublicReleaseFront(release))
        assertEquals("https://archive.org/recording-front.jpg",
            archive.findPublicRecordingReleaseFront(release) { allowed })
        allowed = false
        assertNull(archive.findPublicRecordingReleaseFront(release) { allowed })
        assertEquals(2, calls)
    }

    @Test fun release503DoesNotSilentlyReplaceEditionCoverWithGroupArtwork() = runBlocking {
        val requests = mutableListOf<String>()
        var releaseRecovered = false
        val cover = CoverArtArchive(transport = object : CoverArtArchiveTransport {
            override suspend fun get(path: String): CoverArtArchiveResponse {
                requests += path
                return when {
                    path.startsWith("release-group/") -> CoverArtArchiveResponse(
                        200, """{"images":[{"front":true,"image":"https://archive.org/group.jpg"}]}""",
                    )
                    !releaseRecovered -> CoverArtArchiveResponse(503, null)
                    else -> CoverArtArchiveResponse(
                        200, """{"images":[{"front":true,"image":"https://archive.org/edition.jpg"}]}""",
                    )
                }
            }
        })
        assertNull(cover.findCover(release, group))
        assertEquals(listOf("release/$release"), requests)
        releaseRecovered = true
        assertEquals("https://archive.org/edition.jpg", cover.findCover(release, group))
        assertEquals(listOf("release/$release", "release/$release"), requests)
    }

    private val release = "541adf5a-48d4-4f7b-a7bb-afd3cea5af27"
    private val group = "529f87a1-1081-48a4-8ee1-3c08de229858"

    @Test fun release404FallsBackToSameGroupWithPositiveAndNegativeCaching() = runBlocking {
        val requests = mutableListOf<String>()
        val saved = mutableMapOf<Pair<String, String>, MusicBrainzCoverArtCacheEntry>()
        val store = object : MusicBrainzCoverArtStore {
            override suspend fun read(type: String, mbid: String) = saved[type to mbid]
            override suspend fun write(value: MusicBrainzCoverArtCacheEntry) {
                saved[value.entityType to value.mbid] = value
            }
        }
        val cover = CoverArtArchive(
            transport = object : CoverArtArchiveTransport {
                override suspend fun get(path: String): CoverArtArchiveResponse {
                    requests += path
                    return if (path.startsWith("release/")) CoverArtArchiveResponse(404, null)
                    else CoverArtArchiveResponse(200, """{"images":[
                        {"front":false,"thumbnails":{"250":"https://archive.org/back.jpg"}},
                        {"front":true,"thumbnails":{"250":"https://coverartarchive.org/release-group/$group/front-250"}}
                    ]}""")
                }
            },
            store = store,
            nowEpochMs = { 1000L },
        )
        val expected = "https://coverartarchive.org/release-group/$group/front-250"
        assertEquals(expected, cover.findCover(release, group))
        assertEquals(expected, cover.findCover(release, group))
        assertEquals(listOf("release/$release", "release-group/$group"), requests)
        assertNull(saved["release" to release]?.artworkUri)
        assertEquals(expected, saved["release-group" to group]?.artworkUri)
    }

    @Test fun failuresAreNotNegativeCachedAndUnsafeUrlsAreIgnored() = runBlocking {
        val requests = mutableListOf<String>()
        val cover = CoverArtArchive(
            transport = object : CoverArtArchiveTransport {
                override suspend fun get(path: String): CoverArtArchiveResponse {
                    requests += path
                    return if (requests.size == 1) CoverArtArchiveResponse(503, null)
                    else CoverArtArchiveResponse(200, """{"images":[
                        {"front":true,"thumbnails":{"250":"http://evil.example/cover.jpg"}}
                    ]}""")
                }
            },
        )
        assertNull(cover.findCover(release, null))
        assertNull(cover.findCover(release, null))
        assertEquals(2, requests.size)
        assertNull(cover.findCover("invalid", group))
        assertEquals(2, requests.size)
    }

    @Test fun unsafeEditionArtworkIsTransientFailureAndNeverTriggersGroupFallback() = runBlocking {
        val requests = mutableListOf<String>()
        val cover = CoverArtArchive(transport = object : CoverArtArchiveTransport {
            override suspend fun get(path: String): CoverArtArchiveResponse {
                requests += path
                return when {
                    path.startsWith("release-group/") -> CoverArtArchiveResponse(
                        200, """{"images":[{"front":true,"image":"https://archive.org/group.jpg"}]}""",
                    )
                    else -> CoverArtArchiveResponse(
                        200, """{"images":[{"front":true,"image":"http://unsafe.invalid/edition.jpg"}]}""",
                    )
                }
            }
        })
        assertNull(cover.findCover(release, group))
        assertNull(cover.findCover(release, group))
        assertEquals(listOf("release/$release", "release/$release"), requests)
    }


    @Test fun untrustedCachedCoverNeverBypassesArtworkUrlValidation() = runBlocking {
        val stored = mutableMapOf(
            ("release" to release) to MusicBrainzCoverArtCacheEntry(
                "release", release, "https://untrusted.invalid/cover.jpg", 1000L,
            ),
        )
        var requests = 0
        val cover = CoverArtArchive(
            transport = object : CoverArtArchiveTransport {
                override suspend fun get(path: String): CoverArtArchiveResponse {
                    requests++
                    return CoverArtArchiveResponse(
                        200, """{"images":[{"front":true,"image":"https://archive.org/valid.jpg"}]}""",
                    )
                }
            },
            store = object : MusicBrainzCoverArtStore {
                override suspend fun read(type: String, mbid: String) = stored[type to mbid]
                override suspend fun write(value: MusicBrainzCoverArtCacheEntry) {
                    stored[value.entityType to value.mbid] = value
                }
            },
            nowEpochMs = { 1001L },
        )
        assertEquals("https://archive.org/valid.jpg", cover.findCover(release, group))
        assertEquals(1, requests)
    }

    @Test fun posterOrTrackImageMarkedAsFrontIsNotAnAlbumSleeve() = runBlocking {
        val cover = CoverArtArchive(transport = object : CoverArtArchiveTransport {
            override suspend fun get(path: String) = CoverArtArchiveResponse(
                200, """{"images":[
                    {"front":true,"types":["Poster"],"approved":true,
                     "image":"https://archive.org/promotional-video-poster.jpg"},
                    {"front":true,"types":["Front"],"approved":true,
                     "image":"https://archive.org/official-audio-cover.jpg"}
                ]}""",
            )
        })
        assertEquals("https://archive.org/official-audio-cover.jpg", cover.findCover(release, null))
    }

    @Test fun explicitlyUnapprovedFrontIsNotPromotedAsCover() = runBlocking {
        val cover = CoverArtArchive(transport = object : CoverArtArchiveTransport {
            override suspend fun get(path: String) = CoverArtArchiveResponse(
                200, """{"images":[{"front":true,"types":["Front"],"approved":false,
                    "image":"https://archive.org/unapproved-art.jpg"}]}""",
            )
        })
        assertNull(cover.findCover(release, null))
    }

    @Test fun chooses1200Over250AndNormalizesTrustedCaaHttpToHttps() = runBlocking {
        val cover = CoverArtArchive(transport = object : CoverArtArchiveTransport {
            override suspend fun get(path: String) = CoverArtArchiveResponse(
                200, """{"images":[{"front":true,"thumbnails":{
                    "250":"http://coverartarchive.org/release/$release/art-250.jpg",
                    "500":"http://coverartarchive.org/release/$release/art-500.jpg",
                    "1200":"http://coverartarchive.org/release/$release/art-1200.jpg"
                }}]}""",
            )
        })
        assertEquals("https://coverartarchive.org/release/$release/art-1200.jpg",
            cover.findCover(release, null))
    }

    @Test fun strictFrontPolicyUsesSeparatePersistentKeysFromLegacyCoverCache() {
        assertEquals("release:front-v3",
            com.music.aria.data.catalog.metadata.verifiedFrontCacheType("release"))
        assertEquals("release-group:front-v2",
            com.music.aria.data.catalog.metadata.verifiedFrontCacheType("release-group"))
        assertEquals("release-group:front-v5",
            com.music.aria.data.catalog.metadata.verifiedFrontCacheType("verified-artist-group"))
    }

    @Test fun oldFrontCacheCannotBlockNewPolicyAndNewCacheIsReusable() = runBlocking {
        val oldTime = 1_792_886_400_000L
        val now = 1_793_000_000_000L
        val oldKey = "release" to release
        val freshKey = com.music.aria.data.catalog.metadata.verifiedFrontCacheType("release") to release
        val storeRows = mutableMapOf(
            oldKey to MusicBrainzCoverArtCacheEntry(
                "release", release, "https://archive.org/old-video-still.jpg", oldTime,
            ),
        )
        var calls = 0
        val cover = CoverArtArchive(
            transport = object : CoverArtArchiveTransport {
                override suspend fun get(path: String): CoverArtArchiveResponse {
                    calls++
                    return CoverArtArchiveResponse(200,
                        """{"images":[
                            {"front":true,"types":["Poster"],"image":"https://archive.org/still.jpg"},
                            {"front":true,"types":["Front"],"approved":true,
                             "image":"https://archive.org/official-sleeve.jpg"}
                        ]}""")
                }
            },
            store = object : MusicBrainzCoverArtStore {
                override suspend fun read(type: String, mbid: String) =
                    storeRows[com.music.aria.data.catalog.metadata.verifiedFrontCacheType(type) to mbid]
                override suspend fun write(value: MusicBrainzCoverArtCacheEntry) {
                    storeRows[com.music.aria.data.catalog.metadata.verifiedFrontCacheType(value.entityType) to value.mbid] = value
                }
            },
            nowEpochMs = { now },
        )
        assertEquals("https://archive.org/official-sleeve.jpg", cover.findCover(release, null))
        assertEquals("https://archive.org/official-sleeve.jpg", cover.findCover(release, null))
        assertEquals(1, calls)
        assertEquals("https://archive.org/old-video-still.jpg", storeRows[oldKey]?.artworkUri)
        assertEquals("https://archive.org/official-sleeve.jpg", storeRows[freshKey]?.artworkUri)
    }

    @Test fun old250pxRoomCacheCanBeUpgradedWithoutTrustingTextMatches() = runBlocking {
        val entries = mutableMapOf(
            ("release" to release) to MusicBrainzCoverArtCacheEntry(
                "release", release,
                "https://coverartarchive.org/release/$release/art-250.jpg", 1000L,
            )
        )
        var calls = 0
        val cover = CoverArtArchive(
            transport = object : CoverArtArchiveTransport {
                override suspend fun get(path: String): CoverArtArchiveResponse {
                    calls++
                    return CoverArtArchiveResponse(200, """{"images":[{"front":true,
                        "thumbnails":{"1200":"https://coverartarchive.org/release/$release/art-1200.jpg"}
                    }]}""")
                }
            },
            store = object : MusicBrainzCoverArtStore {
                override suspend fun read(type: String, mbid: String) = entries[type to mbid]
                override suspend fun write(value: MusicBrainzCoverArtCacheEntry) {
                    entries[value.entityType to value.mbid] = value
                }
            },
            nowEpochMs = { 8L * 60 * 60 * 1000 + 1100L },
        )
        assertEquals("https://coverartarchive.org/release/$release/art-1200.jpg",
            cover.findCover(release, null))
        assertEquals(1, calls)
    }


    @Test fun repeatedRequestsReuseFreshSmallCoverInsteadOfRefetchingForever() = runBlocking {
        var calls = 0
        val cache = mutableMapOf<Pair<String, String>, MusicBrainzCoverArtCacheEntry>()
        val cover = CoverArtArchive(
            transport = object : CoverArtArchiveTransport {
                override suspend fun get(path: String): CoverArtArchiveResponse {
                    calls++
                    return CoverArtArchiveResponse(200,
                        """{"images":[{"front":true,"types":["Front"],"approved":true,
                            "thumbnails":{"250":"https://coverartarchive.org/release/$release/front-250.jpg"}}]}""")
                }
            },
            store = object : MusicBrainzCoverArtStore {
                override suspend fun read(type: String, mbid: String) = cache[type to mbid]
                override suspend fun write(value: MusicBrainzCoverArtCacheEntry) {
                    cache[value.entityType to value.mbid] = value
                }
            },
            nowEpochMs = { 50_000L },
        )
        val uri = "https://coverartarchive.org/release/$release/front-250.jpg"
        assertEquals(uri, cover.findCover(release, null))
        assertEquals(uri, cover.findCover(release, null))
        assertEquals(1, calls)
    }

    @Test fun concurrentlyRequestedSameReleaseSharesOneArtworkLookup() = runBlocking {
        val releaseStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseContinue = kotlinx.coroutines.CompletableDeferred<Unit>()
        var calls = 0
        val cover = CoverArtArchive(transport = object : CoverArtArchiveTransport {
            override suspend fun get(path: String): CoverArtArchiveResponse {
                calls++
                releaseStarted.complete(Unit)
                releaseContinue.await()
                return CoverArtArchiveResponse(200,
                    """{"images":[{"front":true,"types":["Front"],"approved":true,
                        "image":"https://archive.org/shared-front.jpg"}]}""")
            }
        })
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            cover.findCover(release, null)
        }
        releaseStarted.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            cover.findCover(release, null)
        }
        assertEquals(1, calls)
        releaseContinue.complete(Unit)
        assertEquals("https://archive.org/shared-front.jpg", first.await())
        assertEquals("https://archive.org/shared-front.jpg", second.await())
        assertEquals(1, calls)
    }

    @Test fun frontPosterMixedTypeCannotBeUsedAsAlbumCover() = runBlocking {
        val cover = CoverArtArchive(transport = object : CoverArtArchiveTransport {
            override suspend fun get(path: String) = CoverArtArchiveResponse(
                200, """{"images":[
                    {"front":true,"types":["Poster","Front"],"approved":true,
                     "image":"https://archive.org/video-poster.jpg"},
                    {"front":true,"types":["Front"],"approved":true,
                     "image":"https://archive.org/actual-release-cover.jpg"}
                ]}""",
            )
        })
        assertEquals("https://archive.org/actual-release-cover.jpg", cover.findCover(release, null))
    }

    @Test fun thumbnailAndHeroReuseSameApprovedImageEvidenceWithoutExtraNetwork() = runBlocking {
        val releaseId = release
        var calls = 0
        val cached = mutableMapOf<Pair<String,String>, MusicBrainzCoverArtCacheEntry>()
        val store = object : MusicBrainzCoverArtStore {
            override suspend fun read(type: String, mbid: String) = cached[type to mbid]
            override suspend fun write(value: MusicBrainzCoverArtCacheEntry) {
                cached[value.entityType to value.mbid] = value
            }
        }
        val cover = CoverArtArchive(
            transport = object : CoverArtArchiveTransport {
                override suspend fun get(path: String): CoverArtArchiveResponse {
                    calls++
                    return CoverArtArchiveResponse(200, """{"images":[
                        {"front":true,"types":["Front"],"approved":true,
                         "thumbnails":{"500":"https://coverartarchive.org/release/$releaseId/front-500",
                                       "1200":"https://coverartarchive.org/release/$releaseId/front-1200"}}
                    ]}""")
                }
            }, store = store,
        )
        assertEquals("https://coverartarchive.org/release/$releaseId/front-500",
            cover.findCover(releaseId, null, CoverArtSize.THUMBNAIL))
        assertEquals("https://coverartarchive.org/release/$releaseId/front-1200",
            cover.findCover(releaseId, null, CoverArtSize.HERO))
        assertEquals(1, calls)
        assertEquals("https://coverartarchive.org/release/$releaseId/front-500",
            cached["release" to releaseId]?.thumbnailUri)
    }


    @Test fun verifiedGroupCacheNeverReadsLegacyAlternateEditionArtworkOrCallsCAA() = runBlocking {
        val now = 1_793_034_000_000L
        val records = mutableMapOf(
            "release-group:front-v2" to MusicBrainzCoverArtCacheEntry(
                "release-group", group, "https://archive.org/old-video.jpg", now,
            ),
            "release-group:front-v3" to MusicBrainzCoverArtCacheEntry(
                "release-group", group, "https://archive.org/unverified-direct-shortcut.jpg", now,
            ),
        )
        var network = 0
        val store = object : MusicBrainzCoverArtStore {
            override suspend fun read(type: String, mbid: String): MusicBrainzCoverArtCacheEntry? =
                records[com.music.aria.data.catalog.metadata.verifiedFrontCacheType(type)]
            override suspend fun write(value: MusicBrainzCoverArtCacheEntry) {
                records[com.music.aria.data.catalog.metadata.verifiedFrontCacheType(value.entityType)] = value
            }
        }
        val cover = CoverArtArchive(
            transport = object : CoverArtArchiveTransport {
                override suspend fun get(path: String): CoverArtArchiveResponse {
                    network++
                    error("V5 cache probe must not make a request")
                }
            },
            store = store, nowEpochMs = { now + 1000L },
        )
        assertNull(cover.cachedVerifiedGroupCover(group))
        // Generic group fallback is not evidence for an Official edition;
        // it must never write into the verified front-v3 artist namespace.
        assertEquals("release-group:front-v2",
            com.music.aria.data.catalog.metadata.verifiedFrontCacheType("release-group"))
        records["release-group:front-v4"] = MusicBrainzCoverArtCacheEntry(
            "release-group", group, "https://archive.org/old-package.jpg", now,
        )
        assertNull("Pre-versioned group artwork may contain a TWICE alternate sleeve",
            cover.cachedVerifiedGroupCover(group))
        records["release-group:front-v5"] = MusicBrainzCoverArtCacheEntry(
            "verified-artist-group", group,
            "https://archive.org/official-1200.jpg", now,
            "https://archive.org/official-500.jpg",
        )
        assertEquals("https://archive.org/official-500.jpg",
            cover.cachedVerifiedGroupCover(group, CoverArtSize.THUMBNAIL))
        assertEquals("https://archive.org/official-1200.jpg",
            cover.cachedVerifiedGroupCover(group, CoverArtSize.HERO))
        assertEquals(0, network)
        records["release-group:front-v5"] = MusicBrainzCoverArtCacheEntry(
            "verified-artist-group", group, null, now,
            "https://coverartarchive.org/release/$release/front-500",
        )
        assertEquals("https://coverartarchive.org/release/$release/front-500",
            cover.cachedVerifiedGroupCover(group, CoverArtSize.THUMBNAIL))
        assertNull("A 500px shortcut cannot pretend to be high-quality hero art",
            cover.cachedVerifiedGroupCover(group, CoverArtSize.HERO))
        assertEquals(0, network)
    }

    @Test fun genericGroupFallbackCannotPoisonOfficialArtistFrontCache() = runBlocking {
        val now = 1_793_034_000_000L
        val rows = mutableMapOf<String, MusicBrainzCoverArtCacheEntry>()
        val cover = CoverArtArchive(
            transport = object : CoverArtArchiveTransport {
                override suspend fun get(path: String) = CoverArtArchiveResponse(200,
                    """{"images":[{"front":true,"types":["Front"],"approved":true,
                        "image":"https://archive.org/video-misclassified-front.jpg"}]}""")
            },
            store = object : MusicBrainzCoverArtStore {
                override suspend fun read(type: String, mbid: String) =
                    rows[com.music.aria.data.catalog.metadata.verifiedFrontCacheType(type)]
                override suspend fun write(value: MusicBrainzCoverArtCacheEntry) {
                    rows[com.music.aria.data.catalog.metadata.verifiedFrontCacheType(value.entityType)] =
                        value
                }
            },
            nowEpochMs = { now },
        )
        assertEquals("https://archive.org/video-misclassified-front.jpg",
            cover.findCover(null, group))
        assertEquals("https://archive.org/video-misclassified-front.jpg",
            rows["release-group:front-v2"]?.artworkUri)
        assertNull(rows["release-group:front-v5"])
        assertNull(cover.cachedVerifiedGroupCover(group))
    }

    @Test fun staleOrUntrustedGroupV5ArtworkCannotBeRenderedAsVerified() = runBlocking {
        val now = 1_793_034_000_000L
        var entry = MusicBrainzCoverArtCacheEntry(
            "release-group", group, "https://evil.invalid/wrong.jpg", now,
        )
        val cover = CoverArtArchive(
            store = object : MusicBrainzCoverArtStore {
                override suspend fun read(type: String, mbid: String) = entry
                override suspend fun write(value: MusicBrainzCoverArtCacheEntry) { entry = value }
            },
            nowEpochMs = { now },
        )
        assertNull(cover.cachedVerifiedGroupCover(group))
        entry = entry.copy(artworkUri = "https://archive.org/correct.jpg",
            fetchedAtEpochMs = now - 32L * 24 * 60 * 60 * 1000)
        assertNull(cover.cachedVerifiedGroupCover(group))
    }


    @Test fun explicitlyApprovedFrontBeatsAmbiguousUnreviewedFront() = runBlocking {
        val cover = CoverArtArchive(transport = object : CoverArtArchiveTransport {
            override suspend fun get(path: String) = CoverArtArchiveResponse(200,
                """{"images":[
                    {"front":true,"image":"https://archive.org/ambiguous-video-still.jpg"},
                    {"front":true,"types":["Front"],"approved":true,
                     "thumbnails":{"500":"https://archive.org/verified-sleeve-500.jpg",
                                   "1200":"https://archive.org/verified-sleeve-1200.jpg"}}
                ]}""")
        })
        assertEquals("https://archive.org/verified-sleeve-500.jpg",
            cover.findCover(release, null, CoverArtSize.THUMBNAIL))
        assertEquals("https://archive.org/verified-sleeve-1200.jpg",
            cover.findCover(release, null, CoverArtSize.HERO))
    }

    @Test fun oldDirectFrontShortcutCacheMustNotRemainTrustedAsOfficialSleeve() = runBlocking {
        val now = 1_793_034_000_000L
        val staleShortcut = MusicBrainzCoverArtCacheEntry(
            "verified-artist-group", group, null, now,
            "https://coverartarchive.org/release/$release/front-500",
        )
        val cover = CoverArtArchive(
            store = object : MusicBrainzCoverArtStore {
                override suspend fun read(type: String, mbid: String): MusicBrainzCoverArtCacheEntry? =
                    if (com.music.aria.data.catalog.metadata.verifiedFrontCacheType(type) ==
                        "release-group:front-v3") staleShortcut else null
                override suspend fun write(value: MusicBrainzCoverArtCacheEntry) = Unit
            }, nowEpochMs = { now + 100L },
        )
        assertNull(cover.cachedVerifiedGroupCover(group))
    }


    @Test fun batchCachedOfficialGroupFrontsUseOneReadAndExcludeExpiredOrUnsafeArtwork() = runBlocking {
        val now = 35L * 24 * 60 * 60 * 1_000
        val safe = group
        val expired = "11111111-1111-4111-8111-111111111111"
        val unsafe = "22222222-2222-4222-8222-222222222222"
        var batchReads = 0
        var individualReads = 0
        val entries = mapOf(
            safe to MusicBrainzCoverArtCacheEntry(
                "verified-artist-group", safe,
                "https://archive.org/hero.jpg", now - 1_000L,
                "https://archive.org/thumb-500.jpg",
            ),
            expired to MusicBrainzCoverArtCacheEntry(
                "verified-artist-group", expired,
                "https://archive.org/stale.jpg", now - 31L * 24 * 60 * 60 * 1_000,
            ),
            unsafe to MusicBrainzCoverArtCacheEntry(
                "verified-artist-group", unsafe,
                "https://untrusted.example/unsafe.jpg", now - 1_000L,
            ),
        )
        val store = object : MusicBrainzCoverArtStore {
            override suspend fun read(type: String, mbid: String): MusicBrainzCoverArtCacheEntry? {
                individualReads++
                return entries[mbid]
            }
            override suspend fun readVerifiedGroupFronts(
                mbids: List<String>,
            ): List<MusicBrainzCoverArtCacheEntry> {
                batchReads++
                assertEquals(listOf(safe, expired, unsafe), mbids)
                return mbids.mapNotNull(entries::get)
            }
            override suspend fun write(value: MusicBrainzCoverArtCacheEntry) = Unit
        }
        val archive = CoverArtArchive(store = store, nowEpochMs = { now })
        val visible = listOf(safe, expired, unsafe, "invalid mbid", safe)
        assertEquals(
            mapOf(safe to "https://archive.org/thumb-500.jpg"),
            archive.cachedVerifiedGroupCovers(visible, CoverArtSize.THUMBNAIL),
        )
        assertEquals(1, batchReads)
        assertEquals(0, individualReads)
    }

    @Test fun cancellingOneScreenCannotCancelOtherScreenWaitingForSameCover() =
        runBlocking {
            val ownerEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
            var networkRequests = 0
            val archive = CoverArtArchive(
                transport = object : CoverArtArchiveTransport {
                    override suspend fun get(path: String): CoverArtArchiveResponse {
                        networkRequests++
                        if (networkRequests == 1) {
                            ownerEntered.complete(Unit)
                            kotlinx.coroutines.awaitCancellation()
                        }
                        return CoverArtArchiveResponse(200,
                            """{"images":[{"front":true,"types":["Front"],
                            "image":"https://archive.org/recovered-shared-cover.jpg"}]}""",
                        )
                    }
                },
            )
            val owner = async(start = CoroutineStart.UNDISPATCHED) {
                archive.findCover(release, null)
            }
            ownerEntered.await()
            val nextScreen = async(start = CoroutineStart.UNDISPATCHED) {
                archive.findCover(release, null)
            }
            owner.cancel()
            owner.join()
            assertEquals(
                "https://archive.org/recovered-shared-cover.jpg",
                kotlinx.coroutines.withTimeout(5000L) { nextScreen.await() },
            )
            assertEquals(2, networkRequests)
        }
    @Test fun verifiedGroupCacheRechecksRequestAuthorizationBeforeAndAfterRoomRead() = runBlocking {
        val now = 10_000L
        val entry = MusicBrainzCoverArtCacheEntry(
            "verified-artist-group", group, "https://archive.org/front.jpg", now,
        )
        var authorized = true
        var reads = 0
        val archive = CoverArtArchive(
            store = object : MusicBrainzCoverArtStore {
                override suspend fun read(type: String, mbid: String): MusicBrainzCoverArtCacheEntry? {
                    reads++
                    authorized = false
                    return entry
                }
                override suspend fun write(value: MusicBrainzCoverArtCacheEntry) = Unit
            },
            nowEpochMs = { now + 1L },
        )
        assertNull(archive.cachedVerifiedGroupCover(group) { false })
        assertEquals(0, reads)
        assertNull(archive.cachedVerifiedGroupCover(group) { authorized })
        assertEquals(1, reads)
    }

}
