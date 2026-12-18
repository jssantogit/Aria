package com.music.aria.ui.screens

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.music.aria.data.catalog.AmsSmartPlaylistCatalog
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.data.listening.SMART_PLAYLIST_ONLINE_SOURCE
import com.music.aria.data.listening.SmartPlaylistRule
import com.music.aria.data.listening.SmartPlaylistRuleField
import com.music.aria.data.listening.SmartPlaylistRuleJoin
import com.music.aria.data.listening.SmartPlaylistRuleOperator
import com.music.aria.data.listening.SmartPlaylistV2Query
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCachedReadAccess
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.stats.ParsedRatings
import com.music.aria.data.stats.PortableRating
import com.music.aria.data.stats.RatingsBackup
import com.music.aria.data.stats.RatingsBackupFormat
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class AmsSmartPlaylistRoomTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val access = ProviderCachedReadAccess.permissiveForUnitTests(
        BuiltInProviderKeys.APPLE_MUSIC_WEB, setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY),
    )
    private val query = SmartPlaylistV2Query(
        SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(SmartPlaylistRuleField.SOURCE_KIND,
                SmartPlaylistRuleOperator.EQUAL, textValue = SMART_PLAYLIST_ONLINE_SOURCE),
            SmartPlaylistRule.Comparison(SmartPlaylistRuleField.GENRE,
                SmartPlaylistRuleOperator.EQUAL, textValue = "K-pop"),
            SmartPlaylistRule.Comparison(SmartPlaylistRuleField.EXPLICIT_RATING,
                SmartPlaylistRuleOperator.EQUAL, value = 5.0),
        )), limit = 1000,
    )
    private val archiveFolder = "Music/Example/K-pop/Fixture Artist/Fixture Release"

    private fun album(): AppleMusicWebAlbum {
        val release = AppleMusicWebItem("33", AppleMusicWebKind.ALBUM, "br", "Fixture Release",
            artistName = "Fixture Artist", artistId = "77", trackCount = 3, genreNames = listOf("K-pop"))
        fun song(id: Int, name: String, position: Int, genres: List<String>) =
            AppleMusicWebItem(id.toString(), AppleMusicWebKind.SONG, "br", name,
                artistName = "Fixture Artist", artistId = "77", albumId = "33",
                albumName = release.title, durationMillis = 216000,
                discNumber = 1, trackNumber = position, genreNames = genres,
                previewUrl = "https://audio-ssl.itunes.apple.com/preview/fixture.m4a")
        return AppleMusicWebAlbum(release,
            listOf(song(101, "Island", 1, listOf("K-pop")), song(102, "Mountain", 2, emptyList()),
                song(103, "Baseline", 3, listOf("K-pop"))),
            listOf(AppleMusicWebItem("77", AppleMusicWebKind.ARTIST, "br", "Fixture Artist")), false)
    }

    @Test fun noLocalAudioVerifiedAdmissionPromotesThenGenreAndStarsUseOnlyNativeNotes() = runTest {
        val catalogDb = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java).build()
        val listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java).build()
        try {
            var now = 42L
            val index = AmsSmartPlaylistCatalog(catalogDb, access) { now }
            val emptyLocalIndex = RatingsBackupFormat.LocalIndex(emptyList())
            val data = ParsedRatings(listOf(
                PortableRating("RECORDING", 5.0, paths = listOf("$archiveFolder/01 Island.mp3")),
                PortableRating("RECORDING", 5.0, paths = listOf("$archiveFolder/02 Mountain.mp3")),
                PortableRating("RECORDING", 4.0, paths = listOf("$archiveFolder/03 Baseline.mp3")),
            ), symfonium = true)
            val summary = RatingsBackup.apply(listening, data, emptyLocalIndex)
            assertEquals(3, summary.catalogPrepared)
            assertEquals(0, summary.imported)
            val album = album()
            index.remember(album)
            suspend fun preview() = previewAmsSmartPlaylist(context, query, index, listening, catalogDb,
                currentGate = access::currentGateOrNull)
            assertTrue(preview().isEmpty()) // Read does not project or write prepared notes.
            assertEquals(3, promoteAmsPreparedRatings(context, listOf(album), { true }, listening, catalogDb).saved)
            val member = preview().single()
            assertEquals("apple_music_web:br:song:101", member.reference.externalId)
            assertEquals(member.reference.externalId, member.ratingId)
            assertEquals(member.reference.externalId, member.preview?.videoId)
            assertNull(member.preview?.localUri)
            assertEquals(5.0, listening.recordingRatingDao().current(member.ratingId)?.ratingValue)
            assertFalse(listening.preparedCatalogRatingDao().hasAnyPending())
            assertTrue(catalogDb.catalogDao().recordingsByIds(listOf(member.ratingId)).isEmpty())

            // The transient catalog expires, but a read-only re-evaluation
            // still finds durable rated metadata joined to the native score.
            now += 32L * 24 * 60 * 60 * 1000
            assertTrue(index.read().albums.isEmpty())
            assertEquals(member.reference.externalId, preview().single().reference.externalId)
            assertEquals(3, listening.amsRatedCatalogTrackDao().count())
            assertEquals(1, listening.recordingRatingDao().history(member.ratingId).size)

            withContext(Dispatchers.Default) {
                val updates = Channel<Unit>(Channel.UNLIMITED)
                val watch = launch { amsSmartPlaylistEvidenceChanges(listening).collect { updates.send(it) } }
                try {
                    withTimeout(5_000) { updates.receive() } // Observer installed.
                    listening.recordingRatingDao().clearRating(member.ratingId, 200)
                    withTimeout(5_000) { updates.receive() }
                    assertTrue(preview().isEmpty()) // same queried rule, after socket-free invalidation.
                    assertEquals(2, listening.amsRatedCatalogTrackDao().count())
                } finally { watch.cancel(); updates.close() }
            }
            val repeat = RatingsBackup.apply(listening, data, emptyLocalIndex)
            assertEquals(0, repeat.catalogPrepared)
            assertEquals(3, repeat.catalogAlreadyPrepared)
            assertEquals(0, promoteAmsPreparedRatings(context, listOf(album), { true }, listening, catalogDb).saved)
            assertTrue(preview().isEmpty())
            assertNull(listening.recordingRatingDao().current(member.ratingId))
        } finally { listening.close(); catalogDb.close() }
    }

    @Test fun coldContainsReviewMaterializesVerifiedRatingsWithoutWarmingAnyAlbum() = runTest {
        val catalogDb = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java).build()
        val listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java).build()
        try {
            val index = AmsSmartPlaylistCatalog(catalogDb, access) { 42L }
            val original = album()
            val clearTrack = original.tracks.first().copy(id = "104", title = "Cove", trackNumber = 4)
            val album = original.copy(identity = original.identity.copy(trackCount = 4),
                tracks = original.tracks + clearTrack)
            val data = ParsedRatings(listOf(
                PortableRating("RECORDING", 5.0, paths = listOf("$archiveFolder/01 Island.mp3")),
                PortableRating("RECORDING", 5.0, paths = listOf("$archiveFolder/02 Mountain.mp3")),
                PortableRating("RECORDING", 4.0, paths = listOf("$archiveFolder/03 Baseline.mp3")),
                PortableRating("RECORDING", 5.0, paths = listOf("$archiveFolder/04 Cove.mp3")),
            ), symfonium = true)
            assertEquals(4, RatingsBackup.apply(listening, data,
                RatingsBackupFormat.LocalIndex(emptyList())).catalogPrepared)
            assertTrue(index.read().albums.isEmpty())
            listening.recordingRatingDao().setRating(clearTrack.scopedId, 3.0, 1)
            listening.recordingRatingDao().clearRating(clearTrack.scopedId, 2)
            val rule = query.rules as SmartPlaylistRule.Group
            val contains = query.copy(rules = rule.copy(children = rule.children.map { condition ->
                if (condition is SmartPlaylistRule.Comparison && condition.field == SmartPlaylistRuleField.GENRE)
                    condition.copy(operator = SmartPlaylistRuleOperator.CONTAINS)
                else condition
            }))
            val refresh = AmsPlaylistRatingRefresh { 42L }
            var reads = 0
            val discovery: AmsRatedAlbumDiscovery = { _, market, genre, choose ->
                reads++
                assertEquals("br", market)
                assertEquals("k-pop", genre)
                assertEquals(listOf("33"), choose(listOf(album.tracks.first(),
                    album.tracks.first().copy(id = "205", storefront = "us", albumId = "34"))))
                listOf(album)
            }
            suspend fun preview(network: Boolean = true) = previewAmsSmartPlaylist(
                context, contains, index, listening, catalogDb, currentGate = access::currentGateOrNull,
                ratingDiscovery = discovery, ratingRefresh = refresh, allowRatingDiscovery = network,
            )
            assertTrue(preview(network = false).isEmpty()) // No cached genre/ratings to find.
            val row = preview().single()
            assertEquals(album.tracks.first().scopedId, row.reference.externalId)
            assertEquals(5.0, listening.recordingRatingDao().current(row.ratingId)?.ratingValue)
            assertNull(listening.recordingRatingDao().current(clearTrack.scopedId))
            assertEquals(5.0, listening.recordingRatingDao().current(album.tracks[1].scopedId)?.ratingValue)
            assertTrue(index.read().albums.isEmpty()) // Durable limited anchors, not warmed browsing cache.
            assertEquals(row.ratingId, preview().single().ratingId)
            assertEquals(1, reads)
        } finally { listening.close(); catalogDb.close() }
    }

    @Test fun receiptAndNativeWriteRollbackTogetherAndManualWinsAfterProof() = runTest {
        val listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java).build()
        try {
            val pending = listening.preparedCatalogRatingDao()
            val path = "$archiveFolder/01 Island.mp3"
            val note = requireNotNull(SymfoniumCatalogRatingEvidence.fromVerifiedPath(path, 5.0))
            pending.insert(listOf(note))
            val source = "apple_music_web:br:song:101"
            val claim = AmsPreparedRatingPromotion(source, "canonical-reviewed", note)
            var checks = 0
            val revoked = runCatching {
                applyAmsPreparedRatingPromotions(listening, listOf(claim), { ++checks < 3 }, nowMs = 101)
            }
            assertTrue(revoked.exceptionOrNull() is AmsPromotionSourceExpired)
            assertEquals(listOf(note), pending.findByKeys(listOf(note.matchKey)))
            assertTrue(pending.receiptsByKeys(listOf(note.matchKey)).isEmpty())
            assertNull(listening.recordingRatingDao().current("canonical-reviewed"))

            val collision = claim.copy(sourceId = "apple_music_web:br:song:102", canonicalId = null)
            val ambiguous = applyAmsPreparedRatingPromotions(listening, listOf(claim, collision), { true })
            assertEquals(AmsPreparedRatingPromotionResult(0, 0), ambiguous)
            assertEquals(listOf(note), pending.findByKeys(listOf(note.matchKey)))

            // Manual edit saved after the evidence was computed must beat it.
            listening.recordingRatingDao().setRating(source, 3.0, 100)
            val shadowed = applyAmsPreparedRatingPromotions(listening, listOf(claim), { true })
            assertEquals(AmsPreparedRatingPromotionResult(0, 1), shadowed)
            assertEquals(3.0, listening.recordingRatingDao().current(source)?.ratingValue)
            assertNull(listening.recordingRatingDao().current("canonical-reviewed"))
            assertFalse(pending.hasAnyPending())
        } finally { listening.close() }
    }

    @Test fun v6ToV7PreservesPendingEvidenceAndCurrentNativeRatings() = runTest {
        val name = "ams-promotion-migration-" + java.util.UUID.randomUUID()
        val note = requireNotNull(SymfoniumCatalogRatingEvidence.fromVerifiedPath(
            "$archiveFolder/01 Island.mp3", 5.0,
        ))
        try {
            val listening = Room.databaseBuilder(context, ListeningEventDatabase::class.java, name).build()
            try {
                listening.preparedCatalogRatingDao().insert(listOf(note))
                listening.recordingRatingDao().setRating("retained-native", 4.0, 100)
            } finally {
                listening.close()
            }
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE)
                .use { sqlite ->
                    sqlite.execSQL("DROP TABLE prepared_catalog_rating_receipt")
                    sqlite.execSQL("DROP TABLE ams_rated_catalog_track")
                    sqlite.version = 6
                }
            val migrated = Room.databaseBuilder(context, ListeningEventDatabase::class.java, name)
                .addMigrations(ListeningEventDatabase.MIGRATION_6_7).build()
            try {
                val dao = migrated.preparedCatalogRatingDao()
                assertEquals(listOf(note), dao.findByKeys(listOf(note.matchKey)))
                assertTrue(dao.receiptsByKeys(listOf(note.matchKey)).isEmpty())
                assertEquals(4.0, migrated.recordingRatingDao().current("retained-native")?.ratingValue)
            } finally {
                migrated.close()
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun queueSlicesFromClickedPositionBeforeCappingAndSingleQueueDoesNotAppend() {
        val ordered = (1..1000).toList()
        val start = onlinePlaylistQueueWindow(ordered, 170, includeFollowing = true, shuffle = false)!!
        assertTrue(start.limited)
        assertEquals((171..670).toList(), start.rows)
        assertEquals(listOf(620), onlinePlaylistQueueWindow(ordered, 619,
            includeFollowing = false, shuffle = false)?.rows)
        assertNull(onlinePlaylistQueueWindow(ordered, -1, includeFollowing = true, shuffle = false))
    }
}
