package com.music.aria.ui.screens

import androidx.room.Room
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.ExternalIdentityEntity
import com.music.aria.data.catalog.LocalRecordingIdentityEvidenceEntity
import com.music.aria.data.catalog.MediaAssetEntity
import com.music.aria.data.catalog.MediaAssetTagsEntity
import com.music.aria.data.catalog.RecordingEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
class CatalogLibraryLocalIdentityRepositoryTest {
    private val reference = CatalogLibraryTrackReference(
        "apple_music_web", "apple_music_web:br:song:123", "Magnetic", "ILLIT", 160_000L, "USABC2412345",
    )

    private suspend fun seed(db: CanonicalCatalogDatabase, id: String, code: String? = null) {
        val dao = db.catalogDao()
        dao.upsertRecording(RecordingEntity(id, "Magnetic", "ILLIT", 160_000L))
        dao.upsertMediaAsset(MediaAssetEntity(id + "-asset", id, "local-mediastore",
            id, "content://media/audio/$id", null, null, 10L, null))
        dao.upsertMediaAssetTags(MediaAssetTagsEntity(id + "-asset", null, null,
            localSourceFingerprint = "fp", localParsedFingerprint = "fp"))
        if (code != null) dao.insertLocalRecordingIdentityEvidence(listOf(
            LocalRecordingIdentityEvidenceEntity(id + "-asset", "isrc", code, "fp"),
        ))
    }

    @Test fun nativeReceiptResolvesAmsWithoutAnyMusicBrainzIdentity() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db,"native")
            val dao=db.catalogDao()
            val local=checkNotNull(dao.recordingById("native"))
            val asset=checkNotNull(dao.mediaAssetById("native-asset"))
            dao.upsertRecording(local.copy(id="ams-owner"))
            dao.upsertExternalIdentity(ExternalIdentityEntity("apple_music_web","recording",
                reference.externalId,"ams-owner"))
            val ledger=com.music.aria.download.A3AcquisitionLedger(object:com.music.aria.download.A3AcquisitionLedger.Store {
                private var raw:String?=null
                override fun read()=raw
                override fun commit(raw:String):Boolean { this.raw=raw;return true }
            })
            val id=java.util.UUID.randomUUID().toString()
            val target=com.music.aria.download.A3AcquisitionLedger.NativeTarget(
                "apple_music_web:br:album:456",reference.externalId,1,2)
            ledger.reserveAutomaticBatch(listOf(com.music.aria.download.A3AcquisitionLedger.AutomaticSlot(
                id,target.recordingIdentity,"ILLIT - Magnetic","SUPER REAL ME",nativeTarget=target)))
            for(phase in listOf(
                com.music.aria.download.A3AcquisitionLedger.Phase.SEARCHING,
                com.music.aria.download.A3AcquisitionLedger.Phase.AWAITING_SELECTION,
                com.music.aria.download.A3AcquisitionLedger.Phase.SELECTED,
                com.music.aria.download.A3AcquisitionLedger.Phase.TRANSFERRING,
                com.music.aria.download.A3AcquisitionLedger.Phase.STAGED,
                com.music.aria.download.A3AcquisitionLedger.Phase.PUBLISHING,
            ))ledger.advance(id,phase)
            val bytes=byteArrayOf(1,2,3)
            val digest=java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val row=ledger.available(id,asset.uri,bytes.size.toLong(),digest)
            val receipt=checkNotNull(com.music.aria.download.A4PublishedAudioReceipt.verify(ledger,row) {
                java.io.ByteArrayInputStream(bytes)
            })
            val fp=receipt.assetFingerprint
            dao.upsertMediaAssetTags(MediaAssetTagsEntity(asset.id,null,null,
                localSourceFingerprint=fp,localParsedFingerprint=fp))
            val hint=com.music.aria.download.A4AcquiredNativeRequestHint(target.albumKey,target.slotKey,
                "br",1,2,reference.isrc,com.music.aria.download.A4CatalogAcquisitionReference(
                    "Magnetic","ILLIT","SUPER REAL ME","ILLIT",160_000L,2,1,false,"EP","2024",null))
            val repo=CatalogLibraryLocalIdentityRepository(db)
            assertEquals("ams-owner",repo.trustedRecordingId(reference))
            assertTrue(!repo.persistNativeAcquiredAlias(ledger,receipt,asset.id,local,
                hint.copy(albumKey="apple_music_web:br:album:999")))
            assertTrue(repo.persistNativeAcquiredAlias(ledger,receipt,asset.id,local,hint))
            assertEquals("native",repo.trustedRecordingId(reference))
            assertTrue(dao.externalIdentitiesForEntity("musicbrainz","recording",local.id).isEmpty())
            assertEquals("ams-owner",dao.entityIdForExternalIdentity("apple_music_web","recording",reference.externalId))
            dao.upsertMediaAssetTags(MediaAssetTagsEntity(asset.id,null,null,
                localSourceFingerprint="changed"))
            assertEquals("ams-owner",repo.trustedRecordingId(reference))
        } finally { db.close() }
    }

    @Test fun receiptBackedAliasBridgesOnlyMetadataOwnerAndRevokesOnFileChange() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db,"acquired",reference.isrc)
            val dao=db.catalogDao()
            val mbid="e614e432-ca77-41c1-82c1-4e3a24ebbb0c"
            val local=dao.recordingById("acquired")!!
            val asset=dao.mediaAssetById("acquired-asset")!!
            dao.upsertRecording(local.copy(id="catalog-owner"))
            dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","recording",mbid,"catalog-owner"))
            val ledger=com.music.aria.download.A3AcquisitionLedger(object:com.music.aria.download.A3AcquisitionLedger.Store {
                private var raw:String?=null
                override fun read()=raw
                override fun commit(raw:String):Boolean { this.raw=raw;return true }
            })
            val id=java.util.UUID.randomUUID().toString()
            ledger.create(id)
            for(phase in listOf(
                com.music.aria.download.A3AcquisitionLedger.Phase.SEARCHING,
                com.music.aria.download.A3AcquisitionLedger.Phase.AWAITING_SELECTION,
                com.music.aria.download.A3AcquisitionLedger.Phase.SELECTED,
                com.music.aria.download.A3AcquisitionLedger.Phase.TRANSFERRING,
                com.music.aria.download.A3AcquisitionLedger.Phase.STAGED,
                com.music.aria.download.A3AcquisitionLedger.Phase.PUBLISHING,
            ))ledger.advance(id,phase)
            val bytes=byteArrayOf(1,2,3)
            val digest=java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val published=ledger.available(id,asset.uri,bytes.size.toLong(),digest)
            val receipt=com.music.aria.download.A4PublishedAudioReceipt.verify(ledger,published) {
                java.io.ByteArrayInputStream(bytes)
            }!!
            val repo=CatalogLibraryLocalIdentityRepository(db)
            val mb=reference.copy(providerKey="musicbrainz",externalId=mbid)
            // Without the receipt-backed marker the catalog-only owner is not replaced.
            assertNull(repo.trustedRecordingId(mb))
            assertEquals("catalog-owner",repo.trustedRecordingId(mb.copy(isrc=null)))
            assertTrue(!repo.persistAcquiredAlias(ledger,receipt,asset.id,"old",local,mbid,mb) { true })
            assertTrue(!repo.persistAcquiredAlias(ledger,receipt,asset.id,"fp",local,mbid,reference) { true })
            assertTrue(repo.persistAcquiredAlias(ledger,receipt,asset.id,"fp",local,mbid,mb) { true })
            assertEquals("acquired",repo.trustedRecordingId(mb))
            assertTrue(repo.persistAcquiredAlias(ledger,receipt,asset.id,"fp",local,mbid,reference) { true })
            assertEquals("acquired",repo.trustedRecordingId(reference))
            assertTrue(!repo.persistAcquiredAlias(ledger,receipt,asset.id,"fp",local,mbid,
                reference.copy(externalId="apple_music_web:br:song:999")) { false })
            assertEquals("catalog-owner",dao.entityIdForExternalIdentity("musicbrainz","recording",mbid))
            dao.upsertMediaAsset(asset.copy(id="owner-asset",recordingId="catalog-owner",sourceKey="owner",
                uri="content://media/audio/owner"))
            assertNull(repo.trustedRecordingId(mb))
            dao.upsertMediaAssetTags(MediaAssetTagsEntity(asset.id,null,null,
                localSourceFingerprint="changed"))
            assertNull(repo.trustedRecordingId(reference))
        } finally { db.close() }
    }

    @Test fun acquiredLocalRowsIgnoreCompetingOnlineReleaseMembership() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db,"acquired")
            val dao=db.catalogDao()
            val asset=dao.mediaAssetById("acquired-asset")!!
            dao.upsertRelease(com.music.aria.data.catalog.ReleaseEntity(
                "local-edition","SUPER REAL ME","ILLIT",null))
            dao.upsertExternalIdentity(ExternalIdentityEntity("local-tags","release",
                "acquired-edition:22222222-2222-4222-8222-222222222222","local-edition"))
            dao.upsertReleaseTrack(com.music.aria.data.catalog.ReleaseTrackEntity("local-edition","acquired",2))
            dao.upsertCatalogReleaseTrackSource(com.music.aria.data.catalog.CatalogReleaseTrackSourceEntity(
                "local-edition","acquired","local-tags"))
            // A recording may also occur on an online compilation. Local
            // library and asset-scoped playback must retain the acquired edition.
            dao.upsertRelease(com.music.aria.data.catalog.ReleaseEntity(
                "online-compilation","Unrelated compilation","Various Artists",null))
            dao.upsertReleaseTrack(com.music.aria.data.catalog.ReleaseTrackEntity(
                "online-compilation","acquired",9))
            dao.upsertCatalogReleaseTrackSource(com.music.aria.data.catalog.CatalogReleaseTrackSourceEntity(
                "online-compilation","acquired","musicbrainz"))
            for (rows in listOf(
                dao.localRows("local-mediastore","youtube","recording"),
                dao.localRowsByAssetIds("local-mediastore",listOf(asset.id)),
            )) {
                val row = rows.single { it.mediaAssetId == asset.id }
                assertEquals("SUPER REAL ME",row.albumTitle)
                assertEquals(2,row.trackNumber)
            }
        } finally { db.close() }
    }

    @Test fun catalogRequestInheritsKnownAliasesWithoutEmbeddedIds() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db,"acquired")
            val dao=db.catalogDao()
            val mbid="e614e432-ca77-41c1-82c1-4e3a24ebbb0c"
            val local=dao.recordingById("acquired")!!
            val asset=dao.mediaAssetById("acquired-asset")!!
            dao.upsertRecording(local.copy(id="catalog-owner"))
            dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","recording",mbid,"catalog-owner"))
            val hint=com.music.aria.download.A4AcquiredRequestHint(mbid,
                "22222222-2222-4222-8222-222222222222",
                "33333333-3333-4333-8333-333333333333",
                "44444444-4444-4444-8444-444444444444",true,
                "APPLE_MUSIC","apple_music_web:br:album:456","apple_music_web:br:song:123","br",
                com.music.aria.download.A4CatalogAcquisitionReference("Magnetic","ILLIT",
                    "SUPER REAL ME","ILLIT",160000L,2,1,false,"EP","2024",null))
            val ledger=com.music.aria.download.A3AcquisitionLedger(object:com.music.aria.download.A3AcquisitionLedger.Store {
                private var raw:String?=null
                override fun read()=raw
                override fun commit(raw:String):Boolean { this.raw=raw;return true }
            })
            val id=java.util.UUID.randomUUID().toString()
            ledger.reserveAutomaticBatch(listOf(com.music.aria.download.A3AcquisitionLedger.AutomaticSlot(
                id,hint.target().recordingIdentity,"ILLIT - Magnetic","SUPER REAL ME",
                canonicalTarget=hint.target())))
            for(phase in listOf(
                com.music.aria.download.A3AcquisitionLedger.Phase.SEARCHING,
                com.music.aria.download.A3AcquisitionLedger.Phase.AWAITING_SELECTION,
                com.music.aria.download.A3AcquisitionLedger.Phase.SELECTED,
                com.music.aria.download.A3AcquisitionLedger.Phase.TRANSFERRING,
                com.music.aria.download.A3AcquisitionLedger.Phase.STAGED,
                com.music.aria.download.A3AcquisitionLedger.Phase.PUBLISHING,
            ))ledger.advance(id,phase)
            val bytes=byteArrayOf(1,2,3)
            val digest=java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val published=ledger.available(id,asset.uri,bytes.size.toLong(),digest)
            val receipt=com.music.aria.download.A4PublishedAudioReceipt.verify(ledger,published) {
                java.io.ByteArrayInputStream(bytes)
            }!!
            val fp=receipt.assetFingerprint
            dao.upsertMediaAssetTags(MediaAssetTagsEntity(asset.id,null,null,
                localSourceFingerprint=fp,localParsedFingerprint=fp))
            val repo=CatalogLibraryLocalIdentityRepository(db)
            val mb=reference.copy(providerKey="musicbrainz",externalId=mbid,isrc=null)
            val ams=reference.copy(isrc=null)
            assertTrue(!repo.persistAcquiredAlias(ledger,receipt,asset.id,fp,local,mbid,mb) { true })
            assertTrue(!repo.persistAcquiredAlias(ledger,receipt,asset.id,fp,local,mbid,mb,
                requestHint=hint.copy(trackMbid=hint.groupMbid)) { true })
            assertTrue(repo.persistAcquiredAlias(ledger,receipt,asset.id,fp,local,mbid,mb,
                requestHint=hint) { true })
            assertEquals("acquired",repo.trustedRecordingId(mb))
            assertTrue(repo.persistAcquiredAlias(ledger,receipt,asset.id,fp,local,mbid,ams,
                requestHint=hint) { true })
            assertEquals("acquired",repo.trustedRecordingId(ams))
            // Metadata must be visible via the real local-edition projections,
            // without writing to the remote canonical release.
            dao.upsertRelease(com.music.aria.data.catalog.ReleaseEntity("local-edition","SUPER REAL ME","ILLIT",null))
            dao.upsertExternalIdentity(ExternalIdentityEntity("local-tags","release",
                "acquired-edition:"+hint.releaseMbid,"local-edition"))
            dao.upsertReleaseTrack(com.music.aria.data.catalog.ReleaseTrackEntity("local-edition","acquired",2))
            dao.upsertCatalogReleaseTrackSource(com.music.aria.data.catalog.CatalogReleaseTrackSourceEntity(
                "local-edition","acquired","local-tags"))
            val acquiredProof = dao.acquiredArtistReleaseEvidence(listOf("local-edition")).single()
            assertEquals("EP",acquiredProof.primaryType)
            assertEquals("2024",acquiredProof.firstReleaseDate)
            assertTrue(dao.acquiredArtistReleaseEvidence(listOf("unrelated-edition")).isEmpty())
            assertEquals("2024",dao.recordingReleaseDatesByIds(listOf("acquired")).single().releaseDate)
            assertEquals(1,dao.recordingDiscNumbersByIds(listOf("acquired")).single().discNumber)
            assertEquals("EP",dao.recordingReleaseGroupTypesByIds(listOf("acquired")).single().primaryType)
            assertTrue(dao.acquiredBibliographicEvidence(listOf("acquired")).any {
                it.kind=="acquired-bibliography:track-mbid" && it.externalId==hint.trackMbid
            })
            val cross=ams.copy(providerKey="itunes",externalId="itunes:br:track:999")
            assertTrue(repo.persistAcquiredAlias(ledger,receipt,asset.id,fp,local,mbid,cross,
                requestHint=hint,providerObservation=com.music.aria.download.A4ProviderIdentityObservation(
                    cross,"itunes:br:album:888","itunes:br:artist:777","123456789012")) { true })
            assertTrue(dao.acquiredBibliographicEvidence(listOf("acquired")).any {
                it.kind=="acquired-bibliography:itunes:album" && it.externalId=="itunes:br:album:888"
            })
            // Technical acquisition already admitted up to eight seconds;
            // do not make a second stricter identity gate for the same receipt.
            assertEquals("acquired",repo.trustedRecordingId(ams.copy(durationMs=166_000L)))
            assertNull(repo.trustedRecordingId(ams.copy(durationMs=170_000L)))
            assertTrue(dao.localRecordingIdentityEvidenceForAsset(asset.id).none {
                it.kind=="musicbrainz-recording" || it.kind=="isrc"
            })
            dao.upsertMediaAssetTags(MediaAssetTagsEntity(asset.id,null,null,
                localSourceFingerprint="replacement"))
            assertNull(repo.trustedRecordingId(ams))
            assertTrue(dao.acquiredBibliographicEvidence(listOf("acquired")).isEmpty())
            assertTrue(dao.acquiredArtistReleaseEvidence(listOf("local-edition")).isEmpty())
            assertNull(dao.recordingReleaseDatesByIds(listOf("acquired")).single().releaseDate)
            assertNull(dao.recordingDiscNumbersByIds(listOf("acquired")).single().discNumber)
            assertNull(dao.recordingReleaseGroupTypesByIds(listOf("acquired")).single().primaryType)
        } finally { db.close() }
    }

    @Test fun savedPlaylistResolvesLargeMembershipAndFreshAliasesInPlaybackOrder() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.catalogDao()
            val directIds = (0..1200).map { "recording-$it" }
            directIds.forEach { dao.upsertRecording(RecordingEntity(it, "Title", "Artist", 160_000L)) }
            val alias = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
            dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz", "recording", alias, directIds.last()))
            val membership = directIds.dropLast(1) + alias
            val mapped = canonicalSavedPlaylistRecordingIds(dao, membership)
            assertEquals(membership.size, mapped.size)
            assertEquals(directIds, resolveSavedPlaylistPlaybackIds(dao, membership))
            assertEquals(listOf(directIds.last()), resolveSavedPlaylistPlaybackIds(dao,
                playlistPlaybackSelection(membership, alias, true)!!))
            assertNull(resolveSavedPlaylistPlaybackIds(dao, listOf("missing")))
            dao.upsertRecording(RecordingEntity(alias, "Conflicting", "Artist", 160_000L))
            assertNull(resolveSavedPlaylistPlaybackIds(dao, listOf(alias)))
        } finally { db.close() }
    }

    @Test fun appleArtistClickAndHoldProjectionRetainsSourceEvidence() {
        val track = AppleEditorialTrackSearchRow(
            key = "itunes:track:123", title = "Track", artistName = "Artist",
            artworkUri = null, albumBrowseId = null, durationMs = 160_000L,
            hasAudioPreview = true, recordingIsrc = "USABC2412345",
            albumTitle = "Album", trackNumber = 7,
        )
        val projected = appleArtistNativeMetadataTrack(track)
        assertEquals(track.key, projected.key)
        assertEquals(track.albumTitle, projected.albumTitle)
        assertEquals(track.trackNumber, projected.trackNumber)
        assertEquals(track.recordingIsrc, projected.recordingIsrc)
        assertTrue(projected.hasAudioPreview)
    }

    @Test fun strongCodePersistsScopedAliasAndChangedFileRevokesIt() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording", reference.isrc)
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertNull(repo.trustedRecordingId(reference))
            assertEquals("recording", repo.resolveLocalRecordingId(reference))
            assertEquals("recording", CatalogLibraryLocalIdentityRepository(db).trustedRecordingId(
                reference.copy(title = "", artist = "", durationMs = null, isrc = null)))
            assertNull(repo.trustedRecordingId(reference.copy(title = "Magnetic (Live)")))
            // No fabricated global ExternalIdentity or canonical merge.
            assertNull(db.catalogDao().entityIdForExternalIdentity("apple_music_web", "recording", reference.externalId))
            db.catalogDao().upsertMediaAssetTags(MediaAssetTagsEntity("recording-asset", null, null,
                localSourceFingerprint = "changed"))
            assertNull(repo.trustedRecordingId(reference))
        } finally { db.close() }
    }

    @Test fun textFallbackDoesNotPersistAnAliasAndConflictingCodesReject() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording")
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertEquals("recording", repo.resolveLocalRecordingId(reference))
            assertNull(repo.trustedRecordingId(reference))
            db.catalogDao().insertLocalRecordingIdentityEvidence(listOf(
                LocalRecordingIdentityEvidenceEntity("recording-asset", "isrc", "GBABC2412345", "fp"),
            ))
            assertNull(repo.resolveLocalRecordingId(reference))
            assertTrue(db.catalogDao().localRecordingIdentityEvidence("verified-provider:apple_music_web",
                reference.externalId).isEmpty())
        } finally { db.close() }
    }

    @Test fun sharedIsrcAndContraryCanonicalAliasFailClosed() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "a", reference.isrc)
            seed(db, "b", reference.isrc)
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertNull(repo.resolveLocalRecordingId(reference))
            db.catalogDao().deleteLocalRecordingIdentityEvidence("b-asset")
            db.catalogDao().upsertExternalIdentity(ExternalIdentityEntity(
                "apple_music_web", "recording", "apple_music_web:br:song:999", "a"))
            assertNull(repo.resolveLocalRecordingId(reference))
        } finally { db.close() }
    }

    @Test fun duplicateLocalCopiesWithOneIsrcResolveToTheirSharedRecording() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording", reference.isrc)
            db.catalogDao().upsertMediaAsset(MediaAssetEntity("recording-copy", "recording",
                "local-mediastore", "copy", "content://media/audio/copy", null, null, 11L, null))
            db.catalogDao().upsertMediaAssetTags(MediaAssetTagsEntity("recording-copy", null, null,
                localSourceFingerprint = "fp-copy", localParsedFingerprint = "fp-copy"))
            db.catalogDao().insertLocalRecordingIdentityEvidence(listOf(
                LocalRecordingIdentityEvidenceEntity("recording-copy", "isrc", reference.isrc!!, "fp-copy"),
            ))
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertEquals("recording", repo.resolveLocalRecordingId(reference.copy(durationMs = null)))
            assertEquals("recording", repo.trustedRecordingId(reference))
            assertEquals(2, db.catalogDao().localRecordingIdentityEvidence(
                "verified-provider:apple_music_web", reference.externalId).size)
        } finally { db.close() }
    }

    @Test fun embeddedMbidCollisionAcrossDifferentLocalRecordingsFailsClosed() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "correct")
            seed(db, "wrong")
            val mbid = "e614e432-ca77-41c1-82c1-4e3a24ebbb0c"
            db.catalogDao().insertLocalRecordingIdentityEvidence(listOf(
                LocalRecordingIdentityEvidenceEntity("correct-asset", "musicbrainz-recording", mbid, "fp"),
                LocalRecordingIdentityEvidenceEntity("wrong-asset", "musicbrainz-recording", mbid, "fp"),
            ))
            val ref = CatalogLibraryTrackReference("musicbrainz", mbid, "Magnetic", "ILLIT", 160_000L)
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertNull(repo.verifyEmbeddedMusicBrainz(ref))
            assertTrue(db.catalogDao().localRecordingIdentityEvidence(
                "verified-provider:musicbrainz", mbid).isEmpty())
        } finally { db.close() }
    }

    @Test fun duplicateLocalCopiesWithOneMbidAreAcceptedAsOneRecording() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording")
            val mbid = "e614e432-ca77-41c1-82c1-4e3a24ebbb0c"
            db.catalogDao().upsertMediaAsset(MediaAssetEntity("recording-copy", "recording",
                "local-mediastore", "copy", "content://media/audio/copy", null, null, 11L, null))
            db.catalogDao().upsertMediaAssetTags(MediaAssetTagsEntity("recording-copy", null, null,
                localSourceFingerprint = "fp-copy", localParsedFingerprint = "fp-copy"))
            db.catalogDao().insertLocalRecordingIdentityEvidence(listOf(
                LocalRecordingIdentityEvidenceEntity("recording-asset", "musicbrainz-recording", mbid, "fp"),
                LocalRecordingIdentityEvidenceEntity("recording-copy", "musicbrainz-recording", mbid, "fp-copy"),
            ))
            val ref = CatalogLibraryTrackReference("musicbrainz", mbid, "Magnetic", "ILLIT", 160_000L)
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertEquals("recording", repo.verifyEmbeddedMusicBrainz(ref))
            assertEquals(2, db.catalogDao().localRecordingIdentityEvidence(
                "verified-provider:musicbrainz", mbid).size)
        } finally { db.close() }
    }

    @Test fun contradictoryIdentityTagsAcrossCopiesOfOneRecordingAreRejected() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording", "USABC2412345")
            db.catalogDao().upsertMediaAsset(MediaAssetEntity("recording-copy", "recording",
                "local-mediastore", "copy", "content://media/audio/copy", null, null, 11L, null))
            db.catalogDao().upsertMediaAssetTags(MediaAssetTagsEntity("recording-copy", null, null,
                localSourceFingerprint = "fp-copy", localParsedFingerprint = "fp-copy"))
            db.catalogDao().insertLocalRecordingIdentityEvidence(listOf(
                LocalRecordingIdentityEvidenceEntity("recording-copy", "isrc", "GBABC2412345", "fp-copy"),
            ))
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertNull(repo.resolveLocalRecordingId(reference.copy(isrc = "USABC2412345")))
            val mbid = "e614e432-ca77-41c1-82c1-4e3a24ebbb0c"
            db.catalogDao().insertLocalRecordingIdentityEvidence(listOf(
                LocalRecordingIdentityEvidenceEntity("recording-asset", "musicbrainz-recording", mbid, "fp"),
            ))
            db.catalogDao().insertLocalRecordingIdentityEvidence(listOf(
                LocalRecordingIdentityEvidenceEntity("recording-copy", "musicbrainz-recording",
                    "550e8400-e29b-41d4-a716-446655440000", "fp-copy"),
            ))
            assertNull(repo.verifyEmbeddedMusicBrainz(
                CatalogLibraryTrackReference("musicbrainz", mbid, "Magnetic", "ILLIT", 160_000L),
            ))
            assertTrue(db.catalogDao().localRecordingIdentityEvidence(
                "verified-provider:musicbrainz", mbid).isEmpty())
        } finally { db.close() }
    }

    @Test fun embeddedMbidAlsoRejectsAnIsrcClaimedByAnotherRecording() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "correct", "USABC2412345")
            seed(db, "other", "USABC2412345")
            val mbid = "e614e432-ca77-41c1-82c1-4e3a24ebbb0c"
            db.catalogDao().insertLocalRecordingIdentityEvidence(listOf(
                LocalRecordingIdentityEvidenceEntity("correct-asset", "musicbrainz-recording", mbid, "fp"),
            ))
            val ref = CatalogLibraryTrackReference(
                "musicbrainz", mbid, "Magnetic", "ILLIT", 160_000L, "USABC2412345",
            )
            assertNull(CatalogLibraryLocalIdentityRepository(db).verifyEmbeddedMusicBrainz(ref))
        } finally { db.close() }
    }

    @Test fun embeddedMbidNeedsExactCurrentCatalogMetadataBeforeBecomingPlayableLink() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "r")
            val mbid = "e614e432-ca77-41c1-82c1-4e3a24ebbb0c"
            val ref = reference.copy(providerKey = "musicbrainz", externalId = mbid, isrc = null)
            db.catalogDao().insertLocalRecordingIdentityEvidence(listOf(
                LocalRecordingIdentityEvidenceEntity("r-asset", "musicbrainz-recording", mbid, "fp"),
            ))
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertNull(repo.trustedRecordingId(ref))
            assertNull(repo.verifyEmbeddedMusicBrainz(ref.copy(title = "Magnetic (Live)")))
            assertEquals("r", repo.verifyEmbeddedMusicBrainz(ref))
            assertEquals("r", repo.trustedRecordingId(ref.copy(durationMs = null)))
            assertNull(repo.trustedRecordingId(ref.copy(title = "Magnetic (Live)")))
            // A source-owned playlist may omit duration. The embedded MBID,
            // exact title and artist still corroborate a unique local Recording.
            val noDuration = CatalogLibraryTrackReference("musicbrainz", mbid, "Magnetic", "ILLIT")
            assertEquals("r", CatalogLibraryLocalIdentityRepository(db).verifyEmbeddedMusicBrainz(noDuration))
            assertEquals("r", db.catalogDao().musicBrainzRecordingIds(listOf(mbid)).single().recordingId)
            assertEquals(listOf(mbid), db.catalogDao().musicBrainzRecordingMbidsWithPersonalAssets(
                listOf(mbid), listOf("local-mediastore")))
        } finally { db.close() }
    }

    @Test fun corroboratedStorefrontAliasesSurviveLookupWithoutFreshIsrc() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording", reference.isrc)
            val repo = CatalogLibraryLocalIdentityRepository(db)
            val second = reference.copy(externalId = "apple_music_web:us:song:456")
            assertEquals("recording", repo.resolveLocalRecordingId(reference))
            assertEquals("recording", repo.resolveLocalRecordingId(second))
            assertEquals("recording", repo.trustedRecordingId(reference.copy(
                title = "", artist = "", durationMs = null, isrc = null,
            )))
            assertEquals("recording", repo.trustedRecordingId(second.copy(isrc = null)))
            assertNull(repo.resolveLocalRecordingId(second.copy(
                externalId = "apple_music_web:gb:song:789", isrc = null,
            )))
            db.catalogDao().upsertMediaAssetTags(MediaAssetTagsEntity("recording-asset", null, null,
                localSourceFingerprint = "changed"))
            assertNull(repo.trustedRecordingId(reference))
            assertNull(repo.trustedRecordingId(second))
        } finally { db.close() }
    }

    @Test fun sparseVerifiedAliasIsRejectedWhenAnotherRecordingAcquiresItsIsrc() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "original", reference.isrc)
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertEquals("original", repo.resolveLocalRecordingId(reference))
            val sparse = reference.copy(title = "", artist = "", durationMs = null, isrc = null)
            assertEquals("original", repo.trustedRecordingId(sparse))
            seed(db, "collision", reference.isrc)
            assertNull(repo.trustedRecordingId(sparse))
            assertNull(repo.resolveLocalRecordingId(reference))
            db.catalogDao().deleteLocalRecordingIdentityEvidence("collision-asset")
            assertEquals("original", repo.trustedRecordingId(sparse))
        } finally { db.close() }
    }

    @Test fun typedMusicBrainzAliasCanBeCorroboratedByIsrcButNotByTextAlone() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording", reference.isrc)
            val repo = CatalogLibraryLocalIdentityRepository(db)
            val mb = reference.copy(providerKey = "musicbrainz",
                externalId = "e614e432-ca77-41c1-82c1-4e3a24ebbb0c")
            assertEquals("recording", repo.resolveLocalRecordingId(mb.copy(isrc = null)))
            assertNull(repo.trustedRecordingId(mb))
            assertEquals("recording", repo.resolveLocalRecordingId(mb))
            assertEquals("recording", repo.trustedRecordingId(mb.copy(isrc = null)))
            assertNull(repo.resolveLocalRecordingId(mb.copy(
                externalId = "550e8400-e29b-41d4-a716-446655440000",
            )))
        } finally { db.close() }
    }

    @Test fun reactiveFallbackNormalizesUnicodeAndWhitespaceButRejectsAmbiguousVersions() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "original")
            val dao = db.catalogDao()
            dao.upsertRecording(RecordingEntity("original", "Étoile  du soir", "BÉATRICE", 160_000L))
            val ref = reference.copy(title = "étoile du soir", artist = "Béatrice", isrc = null)
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertEquals("original", repo.resolveLocalRecordingId(ref))
            assertNull(repo.trustedRecordingId(ref))
            assertNull(repo.resolveLocalRecordingId(ref.copy(durationMs = null)))
            assertNull(repo.resolveLocalRecordingId(ref.copy(artist = "")))
            assertNull(repo.resolveLocalRecordingId(ref.copy(title = "Étoile du soir (Live)")))
            seed(db, "second")
            dao.upsertRecording(RecordingEntity("second", "étoile du soir", "Béatrice", 160_800L))
            assertNull(repo.resolveLocalRecordingId(ref))
        } finally { db.close() }
    }

    @Test fun trustedIdAcceptsSparseMetadataButRejectsSuppliedContradictions() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording", reference.isrc)
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertEquals("recording", repo.resolveLocalRecordingId(reference))
            assertEquals("recording", repo.trustedRecordingId(reference.copy(artist = "")))
            assertEquals("recording", repo.trustedRecordingId(reference.copy(title = "")))
            assertNull(repo.trustedRecordingId(reference.copy(title = "", artist = "Other")))
            assertNull(repo.trustedRecordingId(reference.copy(artist = "", durationMs = 180_000L)))
        } finally { db.close() }
    }
    @Test fun strongIdsAcceptUnknownLocalDurationButNotKnownContradictions() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording", reference.isrc)
            val dao = db.catalogDao()
            dao.upsertRecording(RecordingEntity("recording", "Magnetic", "ILLIT", null))
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertNull(repo.resolveLocalRecordingId(reference.copy(isrc = null)))
            assertEquals("recording", repo.resolveLocalRecordingId(reference))
            assertEquals("recording", repo.trustedRecordingId(reference))
            assertNull(repo.trustedRecordingId(reference.copy(title = "Magnetic (Live)")))
            dao.upsertRecording(RecordingEntity("recording", "Magnetic", "ILLIT", 180_000L))
            assertNull(repo.trustedRecordingId(reference))
        } finally { db.close() }
    }

    @Test fun embeddedMbidAcceptsUnknownLocalDurationButNotKnownContradictions() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording")
            val dao = db.catalogDao()
            val mbid = "12345678-1234-1234-1234-123456789abc"
            dao.upsertRecording(RecordingEntity("recording", "Magnetic", "ILLIT", null))
            dao.insertLocalRecordingIdentityEvidence(listOf(
                LocalRecordingIdentityEvidenceEntity("recording-asset", "musicbrainz-recording", mbid, "fp"),
            ))
            val ref = reference.copy(providerKey = "musicbrainz", externalId = mbid, isrc = null)
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertEquals("recording", repo.resolveLocalRecordingId(ref))
            assertEquals("recording", repo.trustedRecordingId(ref))
            assertNull(repo.trustedRecordingId(ref.copy(artist = "Other")))
            dao.upsertRecording(RecordingEntity("recording", "Magnetic", "ILLIT", 180_000L))
            assertNull(repo.trustedRecordingId(ref))
        } finally { db.close() }
    }

    @Test fun missingAlbumMembershipReportsAnActionableResolutionReason() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording")
            val reasons = mutableListOf<String>()
            val repo = CatalogLibraryLocalIdentityRepository(db) { reasons += it }
            val candidate = reference.copy(durationMs = null, isrc = null,
                albumTitle = "Catch Catch", trackNumber = 1)
            assertNull(repo.resolveLocalRecordingId(candidate))
            assertEquals("album_candidates_empty", reasons.single())
        } finally { db.close() }
    }

    @Test fun albumMembershipCorroboratesMissingDurationWithoutCreatingIdentity() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording")
            val dao = db.catalogDao()
            dao.upsertRelease(com.music.aria.data.catalog.ReleaseEntity(
                id = "album", title = "Exact Album", artistDisplay = "ILLIT", artworkUri = null))
            dao.upsertReleaseTrack(com.music.aria.data.catalog.ReleaseTrackEntity(
                releaseId = "album", recordingId = "recording", trackNumber = 2))
            dao.upsertCatalogReleaseTrackSource(com.music.aria.data.catalog.CatalogReleaseTrackSourceEntity(
                "album", "recording", "local-tags"))
            val repo = CatalogLibraryLocalIdentityRepository(db)
            val candidate = reference.copy(durationMs = null, isrc = null,
                albumTitle = "Exact Album", trackNumber = 2)
            assertEquals("recording", repo.resolveLocalRecordingId(candidate))
            assertNull(repo.trustedRecordingId(candidate))
            assertNull(repo.resolveLocalRecordingId(candidate.copy(albumTitle = "Other Album")))
            assertNull(repo.resolveLocalRecordingId(candidate.copy(trackNumber = 3)))
            assertNull(repo.resolveLocalRecordingId(candidate.copy(title = "Magnetic (Live)")))
            assertNull(repo.resolveLocalRecordingId(candidate.copy(durationMs = 180_000L)))
        } finally { db.close() }
    }

}
