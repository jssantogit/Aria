package com.music.aria.data.stats

import android.Manifest
import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.ExternalIdentityEntity
import com.music.aria.data.catalog.MediaAssetEntity
import com.music.aria.data.catalog.RecordingEntity
import com.music.aria.data.catalog.RatingBackupLocalRow
import com.music.aria.data.LocalMediaRepository
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebCatalog
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.ui.AppleMusicWebNativeDetail
import com.music.aria.ui.screens.amsDetailRatingReference
import com.music.aria.ui.screens.appleMusicWebAsSharedDetail
import com.music.aria.ui.screens.project
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.data.listening.RoomRecordingRatingStore
import com.music.aria.ui.screens.CatalogLibraryLocalIdentityRepository
import com.music.aria.ui.screens.CatalogLibraryTrackReference
import com.music.aria.ui.screens.MY_RATINGS_VISIBLE_LIMIT
import com.music.aria.ui.screens.PreparedAmsRatingProjection
import java.net.URLEncoder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class RatingsBackupRoomTest {
    @Test fun importWritesCanonicalRatingsAndHistoryAndIsIdempotent() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ListeningEventDatabase::class.java).build()
        try {
            val path = "Music/Artist/Album/01 Song.mp3"
            val index = RatingsBackupFormat.LocalIndex(listOf(RatingBackupLocalRow("r", "/sdcard/$path", "a", "Album")))
            val data = ParsedRatings(listOf(
                PortableRating("RECORDING", 4.5, paths = listOf(path)),
                PortableRating("ALBUM", 3.0, paths = listOf(path), albumTitle = "Album"),
                PortableRating("RECORDING", 5.0, paths = listOf("Music/missing.mp3")),
            ))
            assertEquals(RatingsBackup.Summary(2, 0, 0, 1), RatingsBackup.apply(db, data, index, 100L))
            assertEquals(4.5, db.recordingRatingDao().current("r")!!.ratingValue, 0.0)
            assertEquals(3.0, db.canonicalEntityRatingDao().current("ALBUM", "a")!!.ratingValue, 0.0)
            assertEquals(1, db.recordingRatingDao().history("r").size)
            assertEquals(RatingsBackup.Summary(0, 2, 0, 1), RatingsBackup.apply(db, data, index, 200L))
            assertEquals(1, db.recordingRatingDao().history("r").size)
            val exported = RatingsBackup.snapshot(db, index)
            assertEquals(listOf(4.5, 3.0), exported.map { it.value })
            assertEquals(exported, RatingsBackupFormat.decode(RatingsBackupFormat.encode(exported)).ratings)
            db.recordingRatingDao().clearRating("r", 300L)
            assertEquals(RatingsBackup.Summary(0, 1, 1, 1), RatingsBackup.apply(db, data, index, 400L))
            assertNull(db.recordingRatingDao().current("r"))
        } finally {
            db.close()
        }
    }

    @Test fun localIdentityRefreshRespectsPermissionAndSingleFlightNotProviderToggle() {
        assertEquals(true, shouldRefreshLocalRatingIndex(hasStoragePermission = true, indexComplete = false))
        assertEquals(false, shouldRefreshLocalRatingIndex(hasStoragePermission = false, indexComplete = false))
        assertEquals(false, shouldRefreshLocalRatingIndex(hasStoragePermission = true, indexComplete = true))
    }

    @Test fun unresolvedImportCanBeRetriedAfterLocalIndexBecomesAvailable() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ListeningEventDatabase::class.java).build()
        try {
            val path = "Music/Artist/Album/song.mp3"
            val ratings = ParsedRatings(listOf(PortableRating("RECORDING", 4.5, paths = listOf(path))))
            val noLocalProviderIndex = RatingsBackupFormat.LocalIndex(emptyList())
            assertEquals(RatingsBackup.Summary(0, 0, 0, 1),
                RatingsBackup.apply(db, ratings, noLocalProviderIndex, 100L))
            assertNull(db.recordingRatingDao().current("recording"))
            val populatedIndex = RatingsBackupFormat.LocalIndex(
                listOf(RatingBackupLocalRow("recording", path, null, null)),
            )
            assertEquals(RatingsBackup.Summary(1, 0, 0, 0),
                RatingsBackup.apply(db, ratings, populatedIndex, 200L))
            assertEquals(RatingsBackup.Summary(0, 1, 0, 0),
                RatingsBackup.apply(db, ratings, populatedIndex, 300L))
            assertEquals(1, db.recordingRatingDao().history("recording").size)
        } finally {
            db.close()
        }
    }

    @Test fun importedLibraryLargerThanLegacyVisibleLimitIsNotTruncated() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ListeningEventDatabase::class.java).build()
        try {
            val rows = (1..556).map { RatingBackupLocalRow("recording-$it", "Music/song-$it.mp3", null, null) }
            val index = RatingsBackupFormat.LocalIndex(rows)
            val ratings = rows.map { PortableRating("RECORDING", 4.5, paths = listOf(it.path)) }
            assertEquals(556, RatingsBackup.apply(db, ParsedRatings(ratings), index).imported)
            val visible = RoomRecordingRatingStore(db.recordingRatingDao())
                .observeRatedRecordings(MY_RATINGS_VISIBLE_LIMIT).first()
            assertEquals(556, visible.items.size)
            assertEquals(false, visible.hasMore)
        } finally {
            db.close()
        }
    }

    @Test fun verifiedSymfoniumPathProjectsExistingRatingToAmsWithoutLinkingPlayback() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java).build()
        val catalog = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java).build()
        try {
            val path = "Music/Test/Library/Rock/Test Artist/Test Album/03 Test Track.mp3"
            val document = URLEncoder.encode("primary:$path", "UTF-8").replace("+", "%20")
            val backup = """[{"providerId":6,"providerUuid":"synthetic","songs":[
                {"externalId":"content://com.android.externalstorage.documents/tree/primary%3AMusic/document/$document","file":"$path","userRating":9}
                ],"albums":[],"artists":[],"genres":[]}]"""
            val dao = catalog.catalogDao()
            suspend fun seed(id: String, artist: String = "Unknown Artist") {
                dao.upsertRecording(RecordingEntity(id, "03 Test Track", artist, 160_000L))
                dao.upsertMediaAsset(MediaAssetEntity("$id-file", id, "local-mediastore", id,
                    "content://media/audio/$id", "/storage/emulated/0/$path", null, 10L, null))
            }
            seed("local")
            val parsed = RatingsBackupFormat.decode(backup)
            val index = RatingsBackupFormat.LocalIndex(dao.ratingBackupLocalRows())
            assertEquals(1, RatingsBackup.apply(listening, parsed, index, 100L).imported)
            assertEquals(1, RatingsBackup.apply(listening, parsed, index, 200L).unchanged)

            val repo = CatalogLibraryLocalIdentityRepository(catalog)
            val reference = CatalogLibraryTrackReference(
                "apple_music_web", "apple_music_web:br:song:123", "Test Track", "Test Artist",
                durationMs = 160_000L, albumTitle = "Test Album", trackNumber = 3,
            )
            assertNull(repo.resolveCollection(listOf(reference)).single())
            val resolved = repo.resolveAmsRatingCollection(listOf(reference)).single()!!
            assertEquals("local", resolved)
            assertEquals(4.5, listening.recordingRatingDao().current(resolved)!!.ratingValue, 0.0)
            assertEquals(1, listening.recordingRatingDao().history("local").size)
            assertNull(dao.entityIdForExternalIdentity("apple_music_web", "recording", reference.externalId))
            assertNull(repo.resolveAmsRatingCollection(listOf(reference.copy(albumTitle = null))).single())
            assertNull(repo.resolveAmsRatingCollection(listOf(reference.copy(durationMs = 180_000L))).single())

            // A different known provider identity disallows fallback even when
            // there is only one path candidate with an already-imported rating.
            dao.upsertRecording(RecordingEntity("other", "Other Track", "Test Artist", 160_000L))
            dao.upsertExternalIdentity(ExternalIdentityEntity(
                "apple_music_web", "recording", reference.externalId, "other",
            ))
            assertNull(repo.resolveAmsRatingCollection(listOf(reference)).single())
            val unclaimed = reference.copy(externalId = "apple_music_web:br:song:456")
            seed("duplicate")
            assertNull(repo.resolveAmsRatingCollection(listOf(unclaimed)).single())
            assertEquals(4.5, listening.recordingRatingDao().current("local")!!.ratingValue, 0.0)
        } finally {
            catalog.close()
            listening.close()
        }
    }

    @Test fun productionRestorePreparesAmsRatingsWithPermissionDeniedAndNoMediaStore() = runTest {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).denyPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        assertFalse(LocalMediaRepository.hasStoragePermission(context))
        val listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java).build()
        val catalog = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java).build()
        try {
            val path = "Music/Library/Rock/Test Artist/Test Album - EP/Disc 2/03 24 Hours.mp3"
            val document = URLEncoder.encode("primary:$path", "UTF-8").replace("+", "%20")
            val backup = """[{"providerId":6,"providerUuid":"synthetic","songs":[
                {"externalId":"content://com.android.externalstorage.documents/tree/primary%3AMusic/document/$document","file":"$path","userRating":9}
                ],"albums":[],"artists":[],"genres":[]}]"""
            val parsed = RatingsBackupFormat.decode(backup)
            assertTrue(catalog.catalogDao().ratingBackupLocalRows().isEmpty())
            val restored = RatingsBackup.restore(context, parsed, catalog = catalog, listening = listening)
            assertEquals(RatingsBackup.Summary(0, 0, 0, 1, catalogPrepared = 1, catalogPending = 1), restored)
            val reimport = RatingsBackup.restore(context, parsed, catalog = catalog, listening = listening)
            assertEquals(RatingsBackup.Summary(0, 0, 0, 1, catalogAlreadyPrepared = 1, catalogPending = 1), reimport)

            // The AMS native album endpoint may omit the song's albumName
            // because the containing edition supplies it. Exercise its real
            // decoder, detail adapter and rating-reference mapper, not a hand-built ref.
            suspend fun albumReference(songAlbumFields: String): CatalogLibraryTrackReference {
                val source = AppleMusicWebCatalog { capability, requestPath, _ ->
                    assertEquals(ProviderCapability.EDITORIAL_DISCOGRAPHY, capability)
                    assertEquals("/v1/catalog/br/albums/987", requestPath)
                    """{"data":[{"id":"987","type":"albums",
                        "attributes":{"name":"Test Album - EP","artistName":"Test Artist","trackCount":1},
                        "relationships":{"tracks":{"data":[{"id":"123","type":"songs","attributes":{
                            "name":"24 Hours","artistName":"Test Artist","trackNumber":3,"discNumber":2
                            $songAlbumFields
                        }}]}}}]}"""
                }.album("987", "br")
                val page = requireNotNull(appleMusicWebAsSharedDetail(
                    source.identity.scopedId, AppleMusicWebNativeDetail.Album(source),
                ))
                return requireNotNull(amsDetailRatingReference(page.metadataTracks.single()))
            }
            val reference = albumReference("")
            assertEquals("Test Album - EP", reference.albumTitle)
            assertEquals(3, reference.trackNumber)
            assertEquals(2, reference.discNumber)
            val resolver = CatalogLibraryLocalIdentityRepository(catalog)
            val dao = listening.preparedCatalogRatingDao()
            val recordingRatings = listening.recordingRatingDao()
            suspend fun project(vararg refs: CatalogLibraryTrackReference): Map<String, Double> {
                val sources = refs.toList()
                val pending = PreparedAmsRatingProjection.observe(sources, dao::observe).first()
                val state = sources.map { it.externalId }.zip(resolver.resolveAmsRatingEvidence(sources)).toMap()
                val explicit = recordingRatings.observeExplicitRatingIds().first().toSet()
                return PreparedAmsRatingProjection.project(sources, state, pending, explicit).ratings
            }
            assertEquals(mapOf(reference.externalId to 4.5), project(reference))
            assertTrue(project(albumReference(""","albumName":"Test Album - Deluxe" """)).isEmpty())
            assertTrue(project(albumReference(""","albumId":"888" """)).isEmpty())
            assertTrue(project(albumReference(""","url":"https://music.apple.com/br/album/test/888?i=123" """)).isEmpty())
            assertTrue(project(reference.copy(albumTitle = "Test Album")).isEmpty())
            assertTrue(project(reference.copy(trackNumber = 4)).isEmpty())
            assertTrue(project(reference.copy(discNumber = 1)).isEmpty())
            assertTrue(project(reference, reference.copy(externalId = "apple_music_web:br:song:456")).isEmpty())
            assertNull(recordingRatings.current(reference.externalId))
            assertNull(catalog.catalogDao().entityIdForExternalIdentity("apple_music_web", "recording", reference.externalId))
            assertNull(resolver.resolveCollection(listOf(reference)).single())
            assertTrue(catalog.catalogDao().ratingBackupLocalRows().isEmpty())

            recordingRatings.setRating(reference.externalId, 2.0, 300L)
            assertTrue(project(reference).isEmpty())
            assertEquals(2.0, recordingRatings.current(reference.externalId)!!.ratingValue, 0.0)
            recordingRatings.clearRating(reference.externalId, 400L)
            assertTrue(project(reference).isEmpty())
            assertNull(recordingRatings.current(reference.externalId))

            val conflicting = reference.copy(externalId = "apple_music_web:br:song:456")
            catalog.catalogDao().upsertRecording(RecordingEntity("other", "Different Track", "Test Artist", null))
            catalog.catalogDao().upsertExternalIdentity(ExternalIdentityEntity(
                "apple_music_web", "recording", conflicting.externalId, "other",
            ))
            assertTrue(project(conflicting).isEmpty())
        } finally {
            catalog.close()
            listening.close()
        }
    }

    @Test fun verifiedAmsAlbumCanProjectPreparedRatingsThroughCompleteFolderAlias() = runTest {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).denyPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        assertFalse(LocalMediaRepository.hasStoragePermission(context))
        val listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java).build()
        val catalog = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java).build()
        try {
            fun backupSong(genre: String, position: Int, title: String, rating: Int): String {
                val path = "Music/$genre/Synthetic Artist/Synthetic Release/0$position $title.mp3"
                val doc = URLEncoder.encode("primary:$path", "UTF-8").replace("+", "%20")
                return """{"externalId":"content://com.android.externalstorage.documents/tree/primary%3AMusic/document/$doc","file":"$path","userRating":$rating}"""
            }
            fun restoreInput(vararg folders: String): ParsedRatings {
                val songs = folders.flatMap { genre -> listOf(
                    backupSong(genre, 1, "First", 9),
                    backupSong(genre, 2, "Second", 0),
                    backupSong(genre, 3, "Third", 7),
                ) }.joinToString(",")
                return RatingsBackupFormat.decode("""[{"providerId":6,"providerUuid":"synthetic",
                    "songs":[$songs],"albums":[],"artists":[],"genres":[]}]""")
            }
            val restored = RatingsBackup.restore(context, restoreInput("Pop"), catalog = catalog, listening = listening)
            assertEquals(2, restored.catalogPrepared)
            assertEquals(0, restored.imported)
            fun song(id: Int, title: String, position: Int) = """{"id":"$id","type":"songs",
                "attributes":{"name":"$title","artistName":"Synthetic Artist","albumId":"987",
                    "albumName":"Synthetic Release","trackNumber":$position,"discNumber":1}}"""
            suspend fun sourceFor(title: String, vararg tracks: String) = AppleMusicWebCatalog { capability, path, _ ->
                assertEquals(ProviderCapability.EDITORIAL_DISCOGRAPHY, capability)
                assertEquals("/v1/catalog/br/albums/987", path)
                """{"data":[{"id":"987","type":"albums","attributes":{
                    "name":"$title","artistName":"Synthetic Artist","trackCount":${tracks.size}},
                    "relationships":{"artists":{"data":[{"id":"44","type":"artists","attributes":{"name":"Synthetic Artist"}}]},
                    "tracks":{"data":[${tracks.joinToString(",")}]}}}]}"""
            }.album("987", "br").let { album -> requireNotNull(appleMusicWebAsSharedDetail(
                album.identity.scopedId, AppleMusicWebNativeDetail.Album(album),
            )) }
            suspend fun projectPage(page: com.music.aria.ui.screens.AppleSharedDetail): Map<String, Double> {
                val release = page.amsPreparedReleaseRating ?: return emptyMap()
                val refs = page.metadataTracks.mapNotNull(::amsDetailRatingReference)
                val resolver = CatalogLibraryLocalIdentityRepository(catalog)
                val scores = listening.preparedCatalogRatingDao()
                val membership = listening.preparedCatalogReleaseDao()
                return release.project(
                    refs, membership.observe(release.lookupKey).first(), membership.observe(release.exactLookupKey).first(),
                    PreparedAmsRatingProjection.observe(refs, scores::observe).first(),
                    PreparedAmsRatingProjection.observe(refs.map { it.copy(albumTitle = release.folderTitle) }, scores::observe).first(),
                    refs.map { it.externalId }.zip(resolver.resolveAmsRatingEvidence(refs)).toMap(),
                    listening.recordingRatingDao().observeExplicitRatingIds().first().toSet(),
                )
            }
            val decorated = "Synthetic Artist 2nd EP 'Synthetic Release'"
            val first = song(101, "First", 1)
            val second = song(102, "Second", 2)
            val third = song(103, "Third", 3)
            val page = sourceFor(decorated, first, second, third)
            assertEquals(mapOf("apple_music_web:br:song:101" to 4.5, "apple_music_web:br:song:103" to 3.5), projectPage(page))
            assertTrue(projectPage(sourceFor(decorated, song(102, "Second", 1), song(101, "First", 2), third)).isEmpty())
            assertTrue(projectPage(sourceFor("Synthetic Release (Deluxe) - EP", first, second, third)).isEmpty())
            assertTrue(projectPage(sourceFor(decorated, first, second)).isEmpty())
            assertTrue(projectPage(sourceFor(decorated, first, second, third, song(104, "Instrumental", 4))).isEmpty())
            val recording = listening.recordingRatingDao()
            recording.setRating("apple_music_web:br:song:101", 2.0, 10)
            recording.clearRating("apple_music_web:br:song:101", 20)
            assertEquals(mapOf("apple_music_web:br:song:103" to 3.5), projectPage(page))
            RatingsBackup.restore(context, restoreInput("Pop", "Other Folder"), catalog = catalog, listening = listening)
            assertTrue(projectPage(page).isEmpty())
            assertTrue(catalog.catalogDao().ratingBackupLocalRows().isEmpty())
            assertNull(catalog.catalogDao().entityIdForExternalIdentity("apple_music_web", "recording", "apple_music_web:br:song:103"))
        } finally {
            catalog.close()
            listening.close()
        }
    }

    @Test fun preparedRatingMigrationPreservesExistingCanonicalScoreAndHistory() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val name = "ratings-migration-" + java.util.UUID.randomUUID()
        try {
            val current = Room.databaseBuilder(context, ListeningEventDatabase::class.java, name).build()
            try {
                current.recordingRatingDao().setRating("retained", 3.5, 100L)
            } finally {
                current.close()
            }
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { v4 ->
                v4.execSQL("DROP TABLE prepared_catalog_rating")
                v4.execSQL("DROP TABLE prepared_catalog_release")
                v4.execSQL("DROP TABLE prepared_catalog_rating_receipt")
                v4.execSQL("DROP TABLE ams_rated_catalog_track")
                v4.version = 4
            }
            val migrated = Room.databaseBuilder(context, ListeningEventDatabase::class.java, name)
                .addMigrations(ListeningEventDatabase.MIGRATION_4_5, ListeningEventDatabase.MIGRATION_5_6,
                    ListeningEventDatabase.MIGRATION_6_7).build()
            try {
                val recording = migrated.recordingRatingDao().current("retained")!!
                assertEquals(3.5, recording.ratingValue, 0.0)
                assertEquals(1, migrated.recordingRatingDao().history("retained").size)
                assertTrue(migrated.preparedCatalogRatingDao().observe(listOf("unused")).first().isEmpty())
            } finally {
                migrated.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun conflictingSourcesAndExistingRatingArePreserved() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ListeningEventDatabase::class.java).build()
        try {
            val path = "Music/01.mp3"
            val index = RatingsBackupFormat.LocalIndex(listOf(RatingBackupLocalRow("r", path, null, null)))
            val data = PortableRating("RECORDING", 5.0, paths = listOf(path))
            assertEquals(RatingsBackup.Summary(0, 0, 2, 0), RatingsBackup.apply(db,
                ParsedRatings(listOf(data, data.copy(value = 2.0))), index))
            assertNull(db.recordingRatingDao().current("r"))
            db.recordingRatingDao().setRating("r", 3.0, 10L)
            assertEquals(RatingsBackup.Summary(0, 0, 1, 0), RatingsBackup.apply(db, ParsedRatings(listOf(data)), index))
            assertEquals(3.0, db.recordingRatingDao().current("r")!!.ratingValue, 0.0)
        } finally {
            db.close()
        }
    }
}
