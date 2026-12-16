package com.music.aria.acquisition.a0

import androidx.room.Room
import com.music.aria.data.catalog.*
import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebCatalog
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebTransport
import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
class A0AppleMusicCatalogPreparationTest {
    private val release = "541adf5a-48d4-4f7b-a7bb-afd3cea5af27"
    private val group = "529f87a1-1081-48a4-8ee1-3c08de229858"
    private val tracks = listOf("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
        "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb")
    private val recordings = listOf("e614e432-ca77-41c1-82c1-4e3a24ebbb0c",
        "3e619ba2-34f0-4649-83d8-05483e2fabe5")
    private val titles = listOf("First", "Second")
    private val barcode = "8801234567890"

    private fun policy(apple: Boolean = true) = ProviderCapabilityPolicy(
        descriptors = listOf(
            ProviderDescriptor(BuiltInProviderKeys.APPLE_MUSIC_WEB,
                setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY), ProviderReadiness.READY),
            ProviderDescriptor(BuiltInProviderKeys.MUSICBRAINZ,
                setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY, ProviderCapability.IDENTITY),
                ProviderReadiness.READY),
        ),
        choices = mapOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(
                ProviderChoice(BuiltInProviderKeys.APPLE_MUSIC_WEB, apple, 0),
                ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ, true, 1),
            ),
            ProviderCapability.IDENTITY to listOf(
                ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ, true, 0),
            ),
        ),
    )

    private fun mb() = MusicBrainzCatalogReleaseDetail(
        release, group, "Fixture Album", "Fixture Artist", "KR", "2024-03-25",
        titles.mapIndexed { i, title ->
            MusicBrainzCatalogTrack(tracks[i], recordings[i], title, 1, i + 1, 120_000,
                artistDisplay = "Fixture Artist")
        },
        hasCompleteTracklist = true, status = "Official", barcode = barcode,
        artistCreditNames = listOf("Fixture Artist"),
        completeness = MusicBrainzReleaseJsonCompleteness(true, true, true),
    )

    private fun hit(id: String = release) = MusicBrainzReleaseHit(
        id, "Fixture Album", "KR", "2024-03-25", "Fixture Artist",
        status = "Official", releaseGroupMbid = group,
    )

    private suspend fun populate(dao: CanonicalCatalogDao, count: Int = 2) {
        dao.upsertRelease(ReleaseEntity("edition", "Fixture Album", "Fixture Artist", null))
        dao.upsertCatalogReleaseGroup(
            CatalogReleaseGroupEntity("group", "Fixture Album", "Fixture Artist", "Album", null))
        dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz", "release", release, "edition"))
        dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz", "release-group", group, "group"))
        dao.upsertCatalogReleaseGroupEdition(CatalogReleaseGroupEditionEntity("group", "edition"))
        dao.upsertMusicBrainzReleaseEnrichment(MusicBrainzReleaseEnrichmentEntity(
            releaseId = "edition", mbid = release, title = "Fixture Album",
            artistDisplay = "Fixture Artist", releaseDate = null, country = null,
            status = "Official", fetchedAtEpochMs = 1L,
        ))
        titles.take(count).forEachIndexed { i, title ->
            val rec = "rec-$i"
            dao.upsertRecording(RecordingEntity(rec, title, "Fixture Artist", 120_000))
            dao.upsertExternalIdentity(ExternalIdentityEntity(
                "musicbrainz", "recording", recordings[i], rec))
            dao.upsertCatalogMusicBrainzTrack(CatalogMusicBrainzTrackEntity(
                trackMbid = tracks[i], releaseId = "edition", recordingId = rec,
                mediumNumber = 1, trackNumber = i + 1, title = title,
                durationMs = 120_000, artistDisplay = "Fixture Artist",
            ))
        }
    }

    private fun body(extra: Boolean = false, count: Int = 2): String {
        val rows = titles.take(count).mapIndexed { i, title ->
            """{"id":"${801 + i}","type":"songs","attributes":{
                "name":"$title","artistName":"Fixture Artist","albumId":"101",
                "discNumber":1,"trackNumber":${i + 1},"durationInMillis":120000}}"""
        }.joinToString(",")
        val unknown = if (extra) """,{"id":"999","type":"unknown"}""" else ""
        return """{"data":[{"id":"101","type":"albums","attributes":{
            "name":"Fixture Album","artistName":"Fixture Artist","upc":"$barcode",
            "releaseDate":"2024-03-25","trackCount":$count},
            "relationships":{"tracks":{"data":[$rows$unknown]}}}]}"""
    }

    @Test fun ownedDiscoveryChecksNativeCountsAndCompleteIndexBeforeGraphOrRoom() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.catalogDao()
            populate(dao)
            val gate = ProviderPolicyGate(policy(false))
            var appleCalls = 0
            var searchCalls = 0
            var graphCalls = 0
            var extra = true
            var hits = listOf(hit())
            var total = 2
            val resolver = A0AppleMusicCatalogPreparation(
                A0MusicBrainzAcquisitionCatalogReader(dao),
                catalog = AppleMusicWebCatalog(AppleMusicWebTransport { capability, path, _ ->
                    assertEquals(ProviderCapability.EDITORIAL_DISCOGRAPHY, capability)
                    assertEquals("/v1/catalog/br/albums/101", path)
                    appleCalls++
                    body(extra)
                }),
                searchPage = { upc, limit, offset ->
                    assertEquals(barcode, upc)
                    assertEquals(12, limit)
                    assertEquals(0, offset)
                    searchCalls++
                    MusicBrainzCatalogSearchResult.Success(MusicBrainzCatalogPage(hits, total, offset))
                },
                lookupRelease = { id ->
                    graphCalls++
                    MusicBrainzCatalogGraphResult.Success(mb().copy(musicBrainzId=id))
                },
                gate = { gate },
            )
            assertNull(resolver.prepare("br", "101", "denied", { true }))
            assertEquals(0, appleCalls)
            gate.replace(policy())
            assertNull(resolver.prepare("br", "101", "filtered", { true }))
            assertEquals(1, appleCalls)
            assertEquals(0, searchCalls)
            extra = false
            assertNull(resolver.prepare("br", "101", "incomplete", { true }))
            assertEquals(1, searchCalls)
            assertEquals(0, graphCalls)
            hits = listOf(hit(), hit("271b31f8-8ab6-483c-97d9-8f0fabb2d4f4"))
            assertNull(resolver.prepare("br", "101", "ambiguous", { true }))
            assertEquals(2, searchCalls)
            assertEquals(2, graphCalls)
            total = 1
            hits = listOf(hit())
            val preview = checkNotNull(resolver.prepare("br", "101", "exact", { true }))
            assertEquals(2, preview.trackCount)
            assertFalse(preview.authorizesTransfer)
            assertFalse(preview.authorizesPublication)
            assertTrue(preview.revalidate())
            assertEquals(4, graphCalls)
            val local = checkNotNull(dao.catalogMusicBrainzTrack(tracks[1]))
            // Same MBIDs/positions, conflicting millisecond evidence.
            dao.upsertCatalogMusicBrainzTrack(local.copy(durationMs = 120_001))
            assertFalse(preview.revalidate())
            dao.upsertCatalogMusicBrainzTrack(local)
            assertFalse(preview.revalidate())
            assertEquals(5, graphCalls)
        } finally { db.close() }
    }

    @Test fun completeSingleTrackNativeAlbumCanPrepareWithoutDowngrade() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val gate = ProviderPolicyGate(policy())
            assertNull(db.catalogDao().entityIdForExternalIdentity("musicbrainz","release",release))
            val observed = AppleMusicWebCatalog(AppleMusicWebTransport { _, _, _ -> body(count=1) })
                .albumOutcome("101", "br")
            assertNotNull("Native album rejected: $observed", A0AppleMusicSourceEditionProof.exactAlbum("br", "101", observed, true))
            val session = checkNotNull(A0AppleMusicNativeEditionProof.open(gate, "single", { true }))
            val gateway = com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebEditorialGateway(
                AppleMusicWebCatalog(AppleMusicWebTransport { _, _, _ -> body(count=1) }), gate)
            val gatewayRead = gateway.album("101", "br")
            assertTrue("Gateway refused: $gatewayRead", gatewayRead is ProviderCallResult.Success)
            val gatewayOutcome = (gatewayRead as ProviderCallResult.Success).value.outcome
            assertNotNull("Gateway native album rejected: $gatewayOutcome", session.exactAlbum("br", "101", gatewayOutcome))

            val resolver = A0AppleMusicCatalogPreparation(
                A0MusicBrainzAcquisitionCatalogReader(db.catalogDao()),
                catalog = AppleMusicWebCatalog(AppleMusicWebTransport { _, _, _ -> body(count=1) }),
                searchPage = { _, _, offset -> MusicBrainzCatalogSearchResult.Success(
                    MusicBrainzCatalogPage(listOf(hit()),1,offset)) },
                lookupRelease = { MusicBrainzCatalogGraphResult.Success(mb().copy(tracks=mb().tracks.take(1))) },
                gate = { gate },
                hydrateMissing = A0VerifiedEditionCacheHydrator(db),
            )
            val preview = checkNotNull(resolver.prepare("br","101","single",{true}))
            assertNotNull(db.catalogDao().entityIdForExternalIdentity("musicbrainz","release",release))
            assertEquals(1,preview.trackCount)
            assertFalse(preview.authorizesTransfer)
            assertFalse(preview.authorizesPublication)
            assertTrue(preview.revalidate())
        } finally { db.close() }
    }

    @Test fun revokedNativeGenerationNeverDispatchesAnotherRequest() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            populate(db.catalogDao())
            val gate = ProviderPolicyGate(policy())
            var requests = 0
            var current = true
            val resolver = A0AppleMusicCatalogPreparation(
                A0MusicBrainzAcquisitionCatalogReader(db.catalogDao()),
                catalog = AppleMusicWebCatalog(AppleMusicWebTransport { _, _, _ ->
                    requests++
                    body()
                }),
                searchPage = { _, _, offset ->
                    requests++
                    MusicBrainzCatalogSearchResult.Success(MusicBrainzCatalogPage(listOf(hit()), 1, offset))
                },
                lookupRelease = {
                    requests++
                    MusicBrainzCatalogGraphResult.Success(mb())
                },
                gate = { gate },
            )
            val first = checkNotNull(resolver.prepare("br", "101", "first", { current }))
            assertEquals(3, requests)
            current = false
            assertFalse(first.revalidate())
            current = true
            assertFalse(first.revalidate())
            assertEquals(3, requests)
            val second = checkNotNull(resolver.prepare("br", "101", "second", { true }))
            gate.replace(policy(false))
            gate.replace(policy())
            assertFalse(second.revalidate())
            assertEquals(6, requests)
        } finally { db.close() }
    }
}
