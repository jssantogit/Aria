package com.music.aria.data.catalog

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebCatalog
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebEditorialGateway
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebOutcome
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCachedReadAccess
import com.music.aria.data.providers.ProviderCallResult
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.ui.AppleMusicWebNativeCatalogSession
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class AmsSmartPlaylistCatalogRoomTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val access = ProviderCachedReadAccess.permissiveForUnitTests(
        BuiltInProviderKeys.APPLE_MUSIC_WEB, setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY),
    )

    private fun album(id: String = "41", market: String = "br", trackCount: Int = 2): AppleMusicWebAlbum {
        val title = "Fictional Release - EP"
        val credit = "Fictional Artist"
        val release = AppleMusicWebItem(
            id, AppleMusicWebKind.ALBUM, market, title, artistName = credit, artistId = "9", trackCount = trackCount,
            storeUrl = "https://music.apple.com/$market/album/ep/$id", genreNames = listOf("Album-only genre"),
            artworkUrl = "https://is1-ssl.mzstatic.com/image/picture/SECRET",
        )
        val first = AppleMusicWebItem(
            "101", AppleMusicWebKind.SONG, market, "Track One", artistName = credit, artistId = "9",
            albumName = title, discNumber = 1, trackNumber = 1, genreNames = listOf("Pop"),
            storeUrl = "https://music.apple.com/$market/album/ep/$id?i=101",
            previewUrl = "https://audio-ssl.itunes.apple.com/preview/audio.m4a?signature=SECRET",
        )
        val second = first.copy(
            id = "102", title = "Track Two", trackNumber = 2, albumId = id, previewUrl = null, storeUrl = null,
            genreNames = listOf("Jazz", "https://example.invalid/SECRET"),
        )
        val tracks = listOf(first, second) + (3..trackCount).map { position ->
            second.copy(id = (100 + position).toString(), title = "Track $position", trackNumber = position)
        }
        return AppleMusicWebAlbum(release, tracks,
            listOf(AppleMusicWebItem("9", AppleMusicWebKind.ARTIST, market, credit)), possiblyTruncated = false)
    }

    @Test fun verifiedAlbumKeepsOnlyPublicFactsAndExactGenreNarrowsWholeAlbumReads() = runTest {
        val db = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java).build()
        try {
            val catalog = AmsSmartPlaylistCatalog(db, access) { 1_000L }
            catalog.remember(album())
            catalog.remember(album("42", "us"))
            val result = catalog.read(exactGenre = " PoP ")
            val stored = result.albums.single()
            assertEquals("41", stored.identity.id)
            assertEquals(listOf("101", "102"), stored.tracks.map { it.id })
            assertEquals(listOf("Jazz"), stored.tracks.last().genreNames)
            assertEquals("41", stored.tracks.first().albumId) // Proved by the original song link.
            assertEquals(setOf("apple_music_web:br:song:101"), result.previewTrackIds)
            assertFalse(result.budgetExceeded)
            assertNull(stored.identity.artworkUrl)
            assertTrue(stored.tracks.all { it.previewUrl == null && it.storeUrl == null })
            assertEquals("42", catalog.read(storefront = "us").albums.single().identity.id)
            assertTrue(catalog.read(exactGenre = "Po").albums.isEmpty())
            assertTrue(catalog.read(exactGenre = "Album-only genre").albums.isEmpty())
            assertTrue(db.catalogDao().recordingsByIds(listOf("apple_music_web:br:song:101")).isEmpty())
            assertFalse(db.amsSmartPlaylistCatalogDao().payloads("br", listOf("41"), 192_000)
                .single().payload.contains("SECRET"))
        } finally { db.close() }
    }

    @Test fun manualRatingLookupUsesExactKnownMembershipAndRefusesDuplicateParents() = runTest {
        val db = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java).build()
        try {
            val index = AmsSmartPlaylistCatalog(db, access) { 1_000L }
            index.remember(album())
            index.remember(album("42", "us"))
            assertEquals("41", index.readKnownSongAlbum("br", "101").albums.single().identity.id)
            assertTrue(index.readKnownSongAlbum("br", "1").albums.isEmpty())
            assertEquals("42", index.readKnownSongAlbum("us", "101").albums.single().identity.id)
            assertEquals(setOf("apple_music_web:br:song:101"), index.readKnownSongAlbum("br", "101").previewTrackIds)
            index.remember(album("43"))
            assertTrue(index.readKnownSongAlbum("br", "101").albums.isEmpty())
        } finally { db.close() }
    }

    @Test fun onlyAdmittedCompleteNonContradictoryInventoriesAreRemembered() = runTest {
        val db = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java).build()
        try {
            val catalog = AmsSmartPlaylistCatalog(db, access) { 100L }
            val valid = album()
            catalog.remember(valid) { false }
            var checks = 0
            catalog.remember(valid) { ++checks == 1 } // Revoked before writes.
            catalog.remember(valid.copy(possiblyTruncated = true))
            catalog.remember(valid.copy(tracks = valid.tracks.take(1)))
            catalog.remember(valid.copy(tracks = listOf(valid.tracks.first(), valid.tracks.last().copy(trackNumber = 1))))
            catalog.remember(valid.copy(tracks = listOf(valid.tracks.first().copy(albumId = "999"), valid.tracks.last())))
            catalog.remember(valid.copy(tracks = listOf(valid.tracks.first().copy(
                storeUrl = "https://music.apple.com/br/album/wrong/999?i=101",
            ), valid.tracks.last())))
            catalog.remember(valid.copy(tracks = listOf(valid.tracks.first().copy(storefront = "us"), valid.tracks.last())))
            catalog.remember(valid.copy(tracks = listOf(valid.tracks.first().copy(artistId = "unsafe"), valid.tracks.last())))
            catalog.remember(valid.copy(tracks = listOf(valid.tracks.first().copy(
                albumName = "https://example.invalid/not-edition-evidence",
            ), valid.tracks.last())))
            assertTrue(catalog.read().albums.isEmpty())
        } finally { db.close() }
    }

    @Test fun nativeDetailAndRatingProofPassivelyFeedTheSameIndex() = runTest {
        val db = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java).build()
        try {
            val catalog = AmsSmartPlaylistCatalog(db, access) { 100L }
            var networkReads = 0
            val gateway = AppleMusicWebCatalog { _, path, _ ->
                assertEquals("/v1/catalog/br/albums/41", path)
                networkReads++
                """{"data":[{"id":"41","type":"albums","attributes":{
                       "name":"Fictional Release - EP","artistName":"Fictional Artist","trackCount":2},
                    "relationships":{"artists":{"data":[{"id":"9","type":"artists","attributes":{"name":"Fictional Artist"}}]},
                        "tracks":{"data":[{"id":"101","type":"songs","attributes":{"name":"Track One",
                           "artistName":"Fictional Artist","albumId":"41","albumName":"Fictional Release - EP",
                           "discNumber":1,"trackNumber":1,"genreNames":["Jazz"]}},
                         {"id":"102","type":"songs","attributes":{"name":"Track Two",
                           "artistName":"Fictional Artist","albumId":"41","albumName":"Fictional Release - EP",
                           "discNumber":1,"trackNumber":2}}]}}}]}"""
            }
            val native = AppleMusicWebNativeCatalogSession(
                currentGate = access::currentGateOrNull,
                captureSmartAlbum = { album, current -> catalog.remember(album, current) },
                createGateway = { AppleMusicWebEditorialGateway(gateway, it) },
            )
            val detail = native.detail("apple_music_web:br:album:41")
            assertTrue(detail is ProviderCallResult.Success && detail.value is AppleMusicWebOutcome.Complete)
            assertEquals("41", catalog.read("Jazz").albums.single().identity.id)
            assertNotNull(native.ratingAlbumProof("apple_music_web:br:album:41"))
            assertEquals(1, catalog.read().albums.size)
            assertEquals(2, networkReads) // Only the two requested native paths ran; the index never fetched.
        } finally { db.close() }
    }

    @Test fun readCapAndRetentionApplyBeforeDecodingAndRemoveIndexedGenresWithTheirAlbums() = runTest {
        val db = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java).build()
        try {
            var now = 1L
            val catalog = AmsSmartPlaylistCatalog(db, access) { now }
            val tracksPerAlbum = 8
            repeat(AmsSmartPlaylistCatalog.MAX_STORED_ALBUMS + 1) { index ->
                now++
                catalog.remember(album((1000 + index).toString(), trackCount = tracksPerAlbum))
            }
            val dao = db.amsSmartPlaylistCatalogDao()
            assertEquals(AmsSmartPlaylistCatalog.MAX_STORED_ALBUMS, dao.retentionHeaders(300).size)
            assertFalse(dao.headersForGenre("br", "pop", 0, now, 300).any { it.albumId == "1000" })
            val result = catalog.read("pop")
            assertEquals(AmsSmartPlaylistCatalog.MAX_READ_TRACKS / tracksPerAlbum, result.albums.size)
            assertTrue(result.budgetExceeded)
            assertEquals((1000 + AmsSmartPlaylistCatalog.MAX_STORED_ALBUMS).toString(), result.albums.first().identity.id)
            now += 31L * 86_400_000L
            assertTrue(catalog.read().albums.isEmpty())
        } finally { db.close() }
    }

    @Test fun migrationAddsEmptyAmsTablesWithoutTouchingCanonicalRecords() = runTest {
        val name = "aria-ams-cache-migration-${System.nanoTime()}.db"
        var db = Room.databaseBuilder(context, CanonicalCatalogDatabase::class.java, name).build()
        try {
            db.catalogDao().upsertRecording(RecordingEntity("existing", "Existing", "Existing Artist", 99L))
            db.openHelper.writableDatabase.execSQL("DROP TABLE catalog_ams_smart_genre")
            db.openHelper.writableDatabase.execSQL("DROP TABLE catalog_ams_smart_album")
            db.openHelper.writableDatabase.version = 19
            db.close()
            db = Room.databaseBuilder(context, CanonicalCatalogDatabase::class.java, name)
                .addMigrations(CanonicalCatalogDatabase.MIGRATION_19_20).build()
            assertEquals("Existing", db.catalogDao().recordingById("existing")?.title)
            assertTrue(db.amsSmartPlaylistCatalogDao().retentionHeaders(20).isEmpty())
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
