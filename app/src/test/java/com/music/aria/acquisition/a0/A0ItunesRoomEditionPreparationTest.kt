package com.music.aria.acquisition.a0

import androidx.room.Room
import com.music.aria.data.catalog.*
import com.music.aria.data.catalog.metadata.AppleAlbumEditionEvidence
import com.music.aria.data.catalog.metadata.AppleAlbumEditionEvidenceSource
import com.music.aria.data.catalog.metadata.ItunesAlbumLookupObservation
import com.music.aria.data.catalog.metadata.ItunesCatalogItem
import com.music.aria.data.catalog.metadata.ItunesCatalogItemType
import com.music.aria.data.catalog.metadata.ItunesCatalogResult
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogTrack
import com.music.aria.data.catalog.metadata.MusicBrainzReleaseJsonCompleteness
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCapabilityPolicy
import com.music.aria.data.providers.ProviderChoice
import com.music.aria.data.providers.ProviderDescriptor
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadiness
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
class A0ItunesRoomEditionPreparationTest {
    private val release = "541adf5a-48d4-4f7b-a7bb-afd3cea5af27"
    private val group = "529f87a1-1081-48a4-8ee1-3c08de229858"
    private val recordings = listOf(
        "e614e432-ca77-41c1-82c1-4e3a24ebbb0c",
        "3e619ba2-34f0-4649-83d8-05483e2fabe5",
    )
    private val trackIds = listOf(
        "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
        "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
    )
    private val titles = listOf("First", "Second")
    private val albumId = 101L

    private fun lookup(count: Int = 2): ItunesCatalogResult.Success {
        val album = ItunesCatalogItem(
            type = ItunesCatalogItemType.ALBUM, id = albumId, storefront = "br",
            title = "Fixture Album", artistName = "Fixture Artist", artistId = 99,
            collectionId = null, storeUrl = "https://music.apple.com/br/album/fixture/101",
            releaseDate = "2024-03-25", genre = null, durationMs = null,
            trackNumber = null, discNumber = null, upc = "8801234567890", trackCount = count,
        )
        val songs = titles.take(count).mapIndexed { index, title ->
            ItunesCatalogItem(
                type = ItunesCatalogItemType.TRACK, id = 201L + index, storefront = "br",
                title = title, artistName = "Fixture Artist", artistId = 99,
                collectionId = albumId, storeUrl = null, releaseDate = null, genre = null,
                durationMs = 120_000, trackNumber = index + 1, discNumber = 1,
            )
        }
        return ItunesCatalogResult.Success(
            items = listOf(album) + songs,
            albumLookupObservation = ItunesAlbumLookupObservation(
                declaredResults = count + 1, rawRows = count + 1, matchingSongRows = count,
                matchingNonSongRows = 0, foreignSongRows = 0, rejectedSongRows = 0,
                removedDuplicateOrDisputedSongs = 0,
            ),
        )
    }

    private fun mb(count: Int = 2) = MusicBrainzCatalogReleaseDetail(
        musicBrainzId = release, groupMbid = group, title = "Fixture Album",
        artistDisplay = "Fixture Artist", country = "KR", releaseDate = "2024-03-25",
        tracks = titles.take(count).mapIndexed { index, title ->
            MusicBrainzCatalogTrack(trackIds[index], recordings[index], title, 1, index + 1,
                120_000, artistDisplay = "Fixture Artist")
        },
        hasCompleteTracklist = true, status = "Official", barcode = "8801234567890",
        artistCreditNames = listOf("Fixture Artist"),
        completeness = MusicBrainzReleaseJsonCompleteness(true, true, true),
    )

    private fun policy(allowed: Boolean = true) = ProviderCapabilityPolicy(
        descriptors = listOf(
            ProviderDescriptor(BuiltInProviderKeys.ITUNES,
                setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY), ProviderReadiness.READY),
            ProviderDescriptor(BuiltInProviderKeys.MUSICBRAINZ,
                setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY, ProviderCapability.IDENTITY),
                ProviderReadiness.READY),
        ),
        choices = mapOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(
                ProviderChoice(BuiltInProviderKeys.ITUNES, allowed, 0),
                ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ, true, 1),
            ),
            ProviderCapability.IDENTITY to listOf(
                ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ, true, 0),
            ),
        ),
    )

    private fun session(gate: ProviderPolicyGate, current: () -> Boolean = { true }) =
        checkNotNull(A0ItunesNativeEditionProof.open(gate, "fixture-generation", current))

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
        titles.take(count).forEachIndexed { index, title ->
            val rec = "rec-$index"
            dao.upsertRecording(RecordingEntity(rec, title, "Fixture Artist", 120_000))
            dao.upsertExternalIdentity(ExternalIdentityEntity(
                "musicbrainz", "recording", recordings[index], rec))
            dao.upsertCatalogMusicBrainzTrack(CatalogMusicBrainzTrackEntity(
                trackMbid = trackIds[index], releaseId = "edition", recordingId = rec,
                mediumNumber = 1, trackNumber = index + 1, title = title,
                durationMs = 120_000, artistDisplay = "Fixture Artist",
            ))
        }
    }

    private suspend fun prepare(
        reader: A0MusicBrainzAcquisitionCatalogReader,
        session: A0ItunesNativeEditionProof,
        lookup: ItunesCatalogResult = lookup(),
        candidates: List<MusicBrainzCatalogReleaseDetail> = listOf(mb()),
        hydrateMissing: A0VerifiedEditionCacheHydrator? = null,
    ) = A0ItunesRoomEditionPreparation.prepare(
        session, reader, "br", albumId, lookup, candidates, true,
        hydrateMissing = hydrateMissing,
    )

    @Test fun completeSingleNativeEditionRemainsAnOpaqueExactPreview() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val reader = A0MusicBrainzAcquisitionCatalogReader(db.catalogDao())
            val gate = ProviderPolicyGate(policy())
            assertNull(prepare(reader,session(gate),lookup(1),listOf(mb(1))))
            assertNull(db.catalogDao().entityIdForExternalIdentity("musicbrainz","release",release))
            val preview = checkNotNull(prepare(reader,session(gate),lookup(1),listOf(mb(1)),
                hydrateMissing = A0VerifiedEditionCacheHydrator(db)))
            assertNotNull(db.catalogDao().entityIdForExternalIdentity("musicbrainz","release",release))
            assertEquals(1, preview.trackCount)
            assertFalse(preview.authorizesTransfer)
            assertFalse(preview.authorizesPublication)
            assertTrue(preview.revalidate(lookup(1),listOf(mb(1)),true))
            assertFalse(preview.revalidate(lookup(),listOf(mb()),true))
            assertFalse(preview.revalidate(lookup(1),listOf(mb(1)),true))
        } finally { db.close() }
    }

    @Test fun matchingTrackIdsCannotHideContradictoryLocalMetadata() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.catalogDao()
            populate(dao)
            val reader = A0MusicBrainzAcquisitionCatalogReader(dao)
            val gate = ProviderPolicyGate(policy())
            val before = checkNotNull(dao.catalogMusicBrainzTrack(trackIds[1]))
            for (changed in listOf(before.copy(title = "Wrong title"),
                before.copy(artistDisplay = "Wrong credit"), before.copy(durationMs = 120_001))) {
                dao.upsertCatalogMusicBrainzTrack(changed)
                assertNull(prepare(reader,session(gate)))
                dao.upsertCatalogMusicBrainzTrack(before)
            }
            val preview = checkNotNull(prepare(reader,session(gate)))
            val info = checkNotNull(dao.musicBrainzReleaseEnrichment("edition"))
            dao.upsertMusicBrainzReleaseEnrichment(info.copy(title = "Wrong edition"))
            assertFalse(preview.revalidate(lookup(),listOf(mb()),true))
            dao.upsertMusicBrainzReleaseEnrichment(info)
            assertFalse(preview.revalidate(lookup(),listOf(mb()),true))
            val incomplete = mb().copy(tracks = listOf(
                mb().tracks.first().copy(artistDisplay = null),mb().tracks.last()))
            assertNull(prepare(reader,session(gate),candidates=listOf(incomplete)))
        } finally { db.close() }
    }

    @Test fun ownedResolverRequiresCompleteNativeLookupBeforeDiscovery() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            populate(db.catalogDao())
            val reader = A0MusicBrainzAcquisitionCatalogReader(db.catalogDao())
            val gate = ProviderPolicyGate(policy(false))
            var lookups = 0
            var discoveries = 0
            var result = lookup().copy(possiblyTruncated = true)
            var complete = true
            val resolver = A0ItunesCatalogPreparation(reader,
                lookupAlbum = { id, market ->
                    assertEquals(albumId, id)
                    assertEquals("br", market)
                    lookups++
                    result
                },
                evidenceSource = AppleAlbumEditionEvidenceSource { album ->
                    assertEquals(albumId, album.appleCollectionId)
                    discoveries++
                    if (complete) AppleAlbumEditionEvidence(listOf(mb()), emptyList()) else null
                },
                gate = { gate })
            assertNull(resolver.prepare("br", albumId, "denied", { true }))
            assertEquals(0, lookups)
            assertEquals(0, discoveries)
            gate.replace(policy())
            assertNull(resolver.prepare("br", albumId, "truncated", { true }))
            assertEquals(1, lookups)
            assertEquals(0, discoveries)
            result = lookup()
            complete = false
            assertNull(resolver.prepare("br", albumId, "incomplete", { true }))
            assertEquals(2, lookups)
            assertEquals(1, discoveries)
            complete = true
            val preview = checkNotNull(resolver.prepare("br", albumId, "exact", { true }))
            assertEquals(2, preview.trackCount)
            assertFalse(preview.authorizesTransfer)
            assertFalse(preview.authorizesPublication)
            assertTrue(preview.revalidate())
            assertEquals(4, lookups)
            assertEquals(3, discoveries)
            gate.replace(policy(false))
            gate.replace(policy())
            assertFalse(preview.revalidate())
            assertEquals(4, lookups)
            assertEquals(3, discoveries)
        } finally { db.close() }
    }

    @Test fun independentReverseUpcIsNotAnInferredSourceFieldAndCannotChange() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            populate(db.catalogDao())
            val reader = A0MusicBrainzAcquisitionCatalogReader(db.catalogDao())
            val gate = ProviderPolicyGate(policy())
            val raw = lookup()
            val noUpc = raw.copy(items = raw.items.map { it.copy(upc = null) })
            var native = noUpc
            var verifiedUpc: String? = null
            var discoveries = 0
            val resolver = A0ItunesCatalogPreparation(reader,
                lookupAlbum = { _, _ -> native },
                evidenceSource = AppleAlbumEditionEvidenceSource { album ->
                    assertEquals(native.items.first().upc, album.upc)
                    discoveries++
                    AppleAlbumEditionEvidence(listOf(mb()), emptyList(), verifiedUpc)
                },
                gate = { gate })
            assertNull(resolver.prepare("br", albumId, "missing", { true }))
            verifiedUpc = "not-a-upc"
            assertNull(resolver.prepare("br", albumId, "malformed", { true }))
            verifiedUpc = "8801234567890"
            val preview = checkNotNull(resolver.prepare("br", albumId, "reverse", { true }))
            assertTrue(preview.revalidate())
            assertNull(noUpc.items.first().upc)
            verifiedUpc = null
            assertFalse(preview.revalidate())
            verifiedUpc = "8801234567890"
            assertFalse(preview.revalidate())
            assertEquals(5, discoveries)
            native = raw
            // Reverse proof must not silently replace a native UPC field.
            assertNull(resolver.prepare("br", albumId, "unexpected-reverse", { true }))
        } finally { db.close() }
    }

    @Test fun exactNativeAndLocalSlotsStayReadOnlyAndRevalidate() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.catalogDao()
            populate(dao)
            val reader = A0MusicBrainzAcquisitionCatalogReader(dao)
            val gate = ProviderPolicyGate(policy())
            val preview = checkNotNull(prepare(reader, session(gate)))
            assertEquals(2, preview.trackCount)
            assertFalse(preview.authorizesTransfer)
            assertFalse(preview.authorizesPublication)
            assertFalse(preview.javaClass.methods.any {
                java.util.List::class.java.isAssignableFrom(it.returnType)
            })
            assertTrue(preview.revalidate(lookup(), listOf(mb()), true))
            val track = checkNotNull(dao.catalogMusicBrainzTrack(trackIds[1]))
            dao.upsertCatalogMusicBrainzTrack(track.copy(trackNumber = 3))
            assertFalse(preview.revalidate(lookup(), listOf(mb()), true))
            dao.upsertCatalogMusicBrainzTrack(track)
            assertFalse(preview.revalidate(lookup(), listOf(mb()), true))
            assertNotNull(prepare(reader, session(gate)))
        } finally { db.close() }
    }

    @Test fun nativeQueueTicketRetainsExactSlotsAndRefreshesBeforeWorkerAdmission() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            populate(db.catalogDao())
            val reader = A0MusicBrainzAcquisitionCatalogReader(db.catalogDao())
            val gate = ProviderPolicyGate(policy())
            val quality = A0CanonicalAcquisitionIntent.QualityProfileSnapshot()
            val key = "itunes:br:album:101"
            var reads = 0
            val source = A0ItunesCatalogPreparation(reader,
                lookupAlbum = { _, _ -> reads++; lookup() },
                evidenceSource = AppleAlbumEditionEvidenceSource { AppleAlbumEditionEvidence(listOf(mb()), emptyList()) },
                gate = { gate })
            val resolver = A0NativeEditionPreparation { target,revision,profile,current ->
                assertEquals(A0NativeEditionPreparation.Target.Itunes("br",albumId),target)
                source.prepare("br",albumId,revision,current,profile)?.let {
                    A0NativeEditionPreparation.Observation(it.trackCount,it::nativeQueueSnapshot,
                        it::evidenceCurrent,it::revalidate)
                }
            }
            val preview = checkNotNull(resolver.prepare(key,true,quality,{true}))
            assertFalse(preview.authorizesTransfer)
            assertFalse(preview.javaClass.methods.any { it.returnType==A0NativeQueueAdmission::class.java })
            assertNull(resolver.prepareForQueue(key,false,quality,{true}))
            val ticket = checkNotNull(resolver.prepareForQueue(key,true,quality,{true}))
            assertEquals(2,ticket.trackCount)
            assertFalse(ticket.authorizesTransfer)
            assertFalse(ticket.authorizesPublication)
            var entries:List<com.music.aria.download.SoulseekBatchPlan.Entry>?=null
            assertTrue(ticket.enqueueThrough { slots,owner ->
                assertSame(ticket,owner)
                assertEquals(trackIds,slots.map { it.trackId })
                assertTrue(owner.allowsEnqueue(slots.map { it.copy() }))
                assertFalse(owner.allowsEnqueue(slots.reversed()))
                assertFalse(owner.allowsEnqueue(slots.dropLast(1)))
                assertFalse(owner.allowsEnqueue(slots.map { it.copy(prepared=null) }))
                entries=slots
                true
            })
            assertFalse(ticket.enqueueThrough { _,_ -> fail("Duplicate handoff"); false })
            assertFalse(ticket.isCurrent())
            assertEquals(2,reads)
            val captured=checkNotNull(entries)
            assertTrue(ticket.claim(captured.map { it.copy() }))
            assertEquals(3,reads)
            assertTrue(ticket.isCurrent())
            assertFalse(ticket.claim(captured))
            gate.replace(policy(false))
            gate.replace(policy())
            assertFalse(ticket.isCurrent())
            assertFalse(ticket.isCurrent())
            assertEquals(3,reads)
        } finally { db.close() }
    }

    @Test fun nativeQueueTicketNeverClaimsAChangedEditionOrRestoredPermission() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            populate(db.catalogDao())
            val reader=A0MusicBrainzAcquisitionCatalogReader(db.catalogDao())
            val gate=ProviderPolicyGate(policy())
            val quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot()
            var observed=lookup()
            var reads=0
            val source=A0ItunesCatalogPreparation(reader,
                lookupAlbum={_,_->reads++;observed},
                evidenceSource=AppleAlbumEditionEvidenceSource { AppleAlbumEditionEvidence(listOf(mb()),emptyList()) },
                gate={gate})
            suspend fun ticket()=checkNotNull(A0NativeEditionPreparation { _,revision,q,current ->
                source.prepare("br",albumId,revision,current,q)?.let {
                    A0NativeEditionPreparation.Observation(it.trackCount,it::nativeQueueSnapshot,
                        it::evidenceCurrent,it::revalidate)
                }
            }.prepareForQueue("itunes:br:album:101",true,quality,{true}))
            var slots=emptyList<com.music.aria.download.SoulseekBatchPlan.Entry>()
            val changed=ticket()
            assertTrue(changed.enqueueThrough { entries,_-> slots=entries;true })
            observed=lookup(1)
            assertFalse(changed.claim(slots))
            observed=lookup()
            assertFalse(changed.claim(slots))
            assertFalse(changed.isCurrent())
            val revoked=ticket()
            assertTrue(revoked.enqueueThrough { entries,_->slots=entries;true })
            val before=reads
            gate.replace(policy(false))
            gate.replace(policy())
            assertFalse(revoked.claim(slots))
            assertEquals(before,reads)
            assertFalse(revoked.isCurrent())
        } finally { db.close() }
    }

    @Test fun changedNativeTrackMbidCannotSelectAnotherLocalSlot() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.catalogDao()
            populate(dao)
            val reader = A0MusicBrainzAcquisitionCatalogReader(dao)
            val mb = mb()
            val wrong = mb.copy(tracks = listOf(
                mb.tracks.first().copy(trackMbid = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"),
                mb.tracks.last(),
            ))
            val gate = ProviderPolicyGate(policy())
            assertNull(prepare(reader, session(gate), candidates = listOf(wrong)))
            val preview = checkNotNull(prepare(reader, session(gate)))
            assertFalse(preview.revalidate(lookup(), listOf(wrong), true))
            assertFalse(preview.revalidate(lookup(), listOf(mb), true))
        } finally { db.close() }
    }

    @Test fun leaseRevocationAndNativeGenerationChangeCannotBeRestored() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            populate(db.catalogDao())
            val reader = A0MusicBrainzAcquisitionCatalogReader(db.catalogDao())
            val gate = ProviderPolicyGate(policy())
            val preview = checkNotNull(prepare(reader, session(gate)))
            gate.replace(policy(false))
            try {
                assertFalse(preview.revalidate(lookup(), listOf(mb()), true))
            } catch (_: CancellationException) {
                // The child read is cancelled on revocation; parent test survives.
            }
            gate.replace(policy())
            assertFalse(preview.revalidate(lookup(), listOf(mb()), true))
            var current = true
            val second = checkNotNull(prepare(reader, session(gate) { current }))
            current = false
            assertFalse(second.revalidate(lookup(), listOf(mb()), true))
            current = true
            assertFalse(second.revalidate(lookup(), listOf(mb()), true))
        } finally { db.close() }
    }
}
