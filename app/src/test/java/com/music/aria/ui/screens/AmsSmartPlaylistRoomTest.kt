package com.music.aria.ui.screens

import android.Manifest
import android.app.Application
import com.music.aria.data.LocalMediaRepository
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.music.aria.data.catalog.AmsSmartPlaylistCatalog
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.ExternalIdentityEntity
import com.music.aria.data.catalog.RecordingEntity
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
import com.music.aria.data.stats.linkAmsRatingsDuringRestore
import com.music.aria.data.stats.searchUnknownAmsRestoreReleases
import com.music.aria.data.stats.AmsRestoreCursor
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebPage
import java.net.URLEncoder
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
import org.robolectric.Shadows.shadowOf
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

    @Test fun coldRatingFirstFindsNativeManualAndLinkedImportThenAppliesTheWholeRule() = runTest {
        val catalogDb = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java).build()
        val listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java).build()
        try {
            val index = AmsSmartPlaylistCatalog(catalogDb, access) { 42L }
            val base = album()
            val imported = base.tracks.first()
            val noGenre = base.tracks[1]
            val low = base.tracks[2]
            val manual = low.copy(id = "104", title = "Manual Harbor", trackNumber = 4)
            val clear = manual.copy(id = "105", title = "Cleared Cape", trackNumber = 5)
            val unrated = manual.copy(id = "106", title = "Unrated Shore", trackNumber = 6)
            val art = "https://is1-ssl.mzstatic.com/image/thumb/Music1/v4/aa/bb/art.jpg/{w}x{h}bb.jpg"
            val available = listOf(imported, noGenre, low, manual, clear, unrated).map { it.copy(artworkUrl = art) }
            val dao = listening.recordingRatingDao()
            val prepared = requireNotNull(SymfoniumCatalogRatingEvidence.fromVerifiedPath(
                "$archiveFolder/01 Island.mp3", 5.0))
            listening.preparedCatalogRatingDao().insert(listOf(prepared))
            assertEquals(1, applyAmsPreparedRatingPromotions(listening, listOf(
                AmsPreparedRatingPromotion(imported.scopedId, null, prepared)), { true }, 1L).saved)
            dao.setRating(noGenre.scopedId, 5.0, 2)
            dao.setRating(low.scopedId, 4.0, 3)
            val canonical = catalogDb.catalogDao()
            suspend fun claim(track: AppleMusicWebItem, owner: String) {
                canonical.upsertRecording(RecordingEntity(owner, track.title, requireNotNull(track.artistName),
                    track.durationMillis))
                canonical.upsertExternalIdentity(ExternalIdentityEntity("apple_music_web", "recording",
                    track.scopedId, owner))
            }
            claim(manual, "native-linked-manual")
            claim(clear, "native-linked-clear")
            dao.setRating("native-linked-manual", 5.0, 4)
            dao.setRating(clear.scopedId, 5.0, 5)
            dao.setRating("native-linked-clear", 4.0, 5)
            dao.clearRating("native-linked-clear", 6)
            dao.setRating("apple_music_web:us:song:250", 5.0, 7)
            dao.setRating("local-with-no-ams-identity", 5.0, 8)
            assertTrue(index.read().albums.isEmpty())
            val requested = mutableListOf<List<String>>()
            val source: AmsRatedMetadataReader = { _, market, ids, allowed ->
                assertEquals("br", market)
                assertTrue(allowed)
                requested += ids
                available.filter { it.id in ids }.associateBy { it.id }
            }
            val clauses = (query.rules as SmartPlaylistRule.Group).children.map { condition ->
                if (condition is SmartPlaylistRule.Comparison && condition.field == SmartPlaylistRuleField.GENRE)
                    condition.copy(operator = SmartPlaylistRuleOperator.CONTAINS) else condition
            }
            suspend fun preview(q: SmartPlaylistV2Query) = previewAmsSmartPlaylist(
                context, q, index, listening, catalogDb, currentGate = access::currentGateOrNull,
                activeSample = { error("No discovery for ratings") }, ratedMetadataReader = source,
            )
            val rows = preview(query.copy(rules = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, clauses)))
            assertEquals(setOf(imported.scopedId, manual.scopedId), rows.map { it.reference.externalId }.toSet())
            assertTrue(rows.all { it.artwork?.startsWith("https://is1-ssl.mzstatic.com/") == true })
            assertEquals(setOf("101", "102", "103", "104", "105"), requested.single().toSet())
            assertEquals("native-linked-manual", rows.single { it.reference.externalId == manual.scopedId }.ratingId)
            val other = SmartPlaylistRule.Comparison(SmartPlaylistRuleField.TITLE,
                SmartPlaylistRuleOperator.CONTAINS, textValue = "harbor")
            val limited = preview(query.copy(rules = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, clauses + other), limit = 1))
            assertEquals(manual.scopedId, limited.single().reference.externalId)
            assertNull(dao.current("native-linked-clear"))
            assertEquals(5.0, dao.current(clear.scopedId)?.ratingValue)
            assertTrue(index.read().albums.isEmpty())
        } finally { listening.close(); catalogDb.close() }
    }

    @Test fun mixedOrStillFindsAnUnratedOnlineMemberAndNotStillFindsAnExplicitClear() = runTest {
        val catalogDb = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java).build()
        val listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java).build()
        try {
            val index = AmsSmartPlaylistCatalog(catalogDb, access) { 42L }
            val album = album()
            index.remember(album)
            val rated = album.tracks.first()
            val unrated = album.tracks[1]
            val cleared = album.tracks[2]
            listening.recordingRatingDao().setRating(rated.scopedId, 5.0, 1)
            listening.recordingRatingDao().setRating(cleared.scopedId, 4.0, 2)
            listening.recordingRatingDao().clearRating(cleared.scopedId, 3)
            val source = (query.rules as SmartPlaylistRule.Group).children.first()
            val five = SmartPlaylistRule.Comparison(SmartPlaylistRuleField.EXPLICIT_RATING,
                SmartPlaylistRuleOperator.EQUAL, value = 5.0)
            val title = SmartPlaylistRule.Comparison(SmartPlaylistRuleField.TITLE,
                SmartPlaylistRuleOperator.EQUAL, textValue = unrated.title)
            suspend fun preview(rule: SmartPlaylistRule): Set<String> {
                val filtered = query.copy(rules = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(source, rule)))
                return previewAmsSmartPlaylist(context, filtered, index, listening, catalogDb,
                    currentGate = access::currentGateOrNull).map { it.reference.externalId }.toSet()
            }
            assertEquals(setOf(rated.scopedId, unrated.scopedId),
                preview(SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ANY, listOf(five, title))))
            assertEquals(setOf(cleared.scopedId), preview(SmartPlaylistRule.Not(SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.EXPLICIT_RATING, SmartPlaylistRuleOperator.IS_PRESENT))))
        } finally { listening.close(); catalogDb.close() }
    }

    @Test fun ratingPruningNeverEliminatesAnOrOrNotBranchThatCouldAcceptAnUnratedSong() {
        fun rating(op: SmartPlaylistRuleOperator) = SmartPlaylistRule.Comparison(
            SmartPlaylistRuleField.EXPLICIT_RATING, op, value = 5.0,
        )
        val genre = SmartPlaylistRule.Comparison(SmartPlaylistRuleField.GENRE,
            SmartPlaylistRuleOperator.CONTAINS, textValue = "K-Pop")
        val positive = rating(SmartPlaylistRuleOperator.EQUAL)
        val missing = rating(SmartPlaylistRuleOperator.IS_MISSING)
        assertTrue(SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(positive, genre)).requiresCurrentNativeRating())
        assertTrue(SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ANY, listOf(positive,
            rating(SmartPlaylistRuleOperator.LESS_THAN))).requiresCurrentNativeRating())
        assertFalse(SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ANY, listOf(positive, genre)).requiresCurrentNativeRating())
        assertFalse(SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ANY, listOf(positive, missing)).requiresCurrentNativeRating())
        assertFalse(SmartPlaylistRule.Not(positive).requiresCurrentNativeRating())
        assertFalse(missing.requiresCurrentNativeRating())
    }

    private fun restoreDocument(vararg songs: Pair<String, Int>): ParsedRatings {
        val json = songs.joinToString(",") { (path, score) ->
            val safId = URLEncoder.encode("primary:$path", "UTF-8").replace("+", "%20")
            """{"file":"$path","externalId":"content://com.android.externalstorage.documents/tree/primary%3AMusic/document/$safId","userRating":$score}"""
        }
        return RatingsBackupFormat.decode("""[{"providerId":6,"providerUuid":"fixture-restore",
           "songs":[$json],"albums":[],"artists":[],"genres":[]}]""")
    }

    @Test fun coldRestoreUsesOnlyVerifiedCatalogInventoryThenNativePlaylistNeedsNoBrowsingOrNetwork() = runTest {
        shadowOf(context).denyPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        assertFalse(LocalMediaRepository.hasStoragePermission(context))
        val catalogDb = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java).build()
        val listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java).build()
        try {
            val index = AmsSmartPlaylistCatalog(catalogDb, access) { 42L }
            val album = album()
            val clear = album.tracks[2].scopedId
            listening.recordingRatingDao().setRating(clear, 3.0, 1)
            listening.recordingRatingDao().clearRating(clear, 2)
            val parsed = restoreDocument(
                "$archiveFolder/01 Island.mp3" to 10, "$archiveFolder/02 Mountain.mp3" to 8,
                "$archiveFolder/03 Baseline.mp3" to 10,
                "Music/Example/K-pop/Fixture Artist/Absent Release/01 Not observed.mp3" to 10,
            )
            suspend fun restore() = RatingsBackup.restore(context, parsed, catalog = catalogDb, listening = listening,
                linkCatalog = { keys -> linkAmsRatingsDuringRestore(context, catalogDb, listening, keys, index,
                    currentGate = access::currentGateOrNull) })
            suspend fun preview() = previewAmsSmartPlaylist(context, query, index, listening, catalogDb,
                currentGate = access::currentGateOrNull,
                activeSample = { error("No discovery in a rating playlist") },
                ratedMetadataReader = { _, _, _, allowNetwork ->
                    assertFalse(allowNetwork)
                    emptyMap()
                },
                allowRatingDiscovery = false,
            )
            assertTrue(catalogDb.catalogDao().ratingBackupLocalRows().isEmpty())
            assertTrue(listening.recordingRatingDao().ratedRecordings(100).isEmpty())
            assertTrue(preview().isEmpty())

            // Independent provider ingestion supplied an already verified local album.
            // No album is opened or requested by this restore or by its playlist.
            index.remember(album)
            val restored = restore()
            assertEquals(2, restored.catalogLinked)
            assertEquals(1, restored.catalogProtected)
            assertEquals(1, restored.catalogPending)
            assertEquals(0, restored.imported)
            assertEquals(4.0, listening.recordingRatingDao().current(album.tracks[1].scopedId)?.ratingValue)
            assertNull(listening.recordingRatingDao().current(clear))
            assertEquals(album.tracks.first().scopedId, preview().single().ratingId)
            val again = restore()
            assertEquals(0, again.catalogLinked)
            assertEquals(1, again.catalogPending)
            assertEquals(3, again.catalogPreviouslyResolved)
            assertEquals(1, listening.recordingRatingDao().history(album.tracks.first().scopedId).size)
        } finally { listening.close(); catalogDb.close() }
    }

    @Test fun emptyCatalogLeavesPendingAndAnIndependentKnownGroupCanLaterLinkWhileCollisionStaysPending() = runTest {
        val catalogDb = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java).build()
        val listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java).build()
        try {
            val index = AmsSmartPlaylistCatalog(catalogDb, access) { 42L }
            val original = album()
            val competing = original.copy(identity = original.identity.copy(id = "34"),
                tracks = original.tracks.map { it.copy(id = (it.id.toInt() + 100).toString(), albumId = "34") })
            val other = original.copy(identity = original.identity.copy(id = "35", title = "Independent Release",
                trackCount = 1), tracks = listOf(original.tracks.first().copy(id = "304", albumId = "35",
                albumName = "Independent Release", title = "Only Track")))
            val parsed = restoreDocument("$archiveFolder/01 Island.mp3" to 10,
                "Music/Example/K-pop/Fixture Artist/Independent Release/01 Only Track.mp3" to 10)
            var reason = ""
            suspend fun restore() = RatingsBackup.restore(context, parsed, catalog = catalogDb, listening = listening,
                linkCatalog = { keys -> linkAmsRatingsDuringRestore(context, catalogDb, listening, keys, index,
                    currentGate = access::currentGateOrNull).also { reason = it.reason } })
            assertEquals(2, restore().catalogPending)
            assertEquals("no_verified_album_inventory", reason)
            listOf(original, competing, other).forEach { index.remember(it) }
            val rescanned = restore()
            assertEquals(1, rescanned.catalogLinked)
            assertEquals(1, rescanned.catalogPending)
            assertNull(listening.recordingRatingDao().current(original.tracks.first().scopedId))
            assertNull(listening.recordingRatingDao().current(competing.tracks.first().scopedId))
            assertEquals(5.0, listening.recordingRatingDao().current(other.tracks.single().scopedId)?.ratingValue)
        } finally { listening.close(); catalogDb.close() }
    }

    @Test fun freshOptInRestoreLinksVerifiedVocalAndPortableTracksThenNativePlaylistFiltersGenreAndRendersArt() = runTest {
        shadowOf(context).denyPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        assertFalse(LocalMediaRepository.hasStoragePermission(context))
        val catalog = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java).build()
        val listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java).build()
        try {
            val visual = "https://is1-ssl.mzstatic.com/image/thumb/Music1/v4/aa/bb/folder.png/600x600bb.jpg"
            fun edition(id: Int, artist: String, title: String, genres: List<String>, names: List<String>): AppleMusicWebAlbum {
                val owner = AppleMusicWebItem((id + 88).toString(), AppleMusicWebKind.ARTIST, "br", artist)
                val parent = AppleMusicWebItem(id.toString(), AppleMusicWebKind.ALBUM, "br", title,
                    artistName = artist, artistId = owner.id, trackCount = names.size)
                return AppleMusicWebAlbum(parent, names.mapIndexed { position, name ->
                    AppleMusicWebItem((id * 100 + position).toString(), AppleMusicWebKind.SONG, "br", name,
                        artistName = artist, artistId = owner.id, albumId = parent.id, albumName = title,
                        discNumber = 1, trackNumber = position + 1, genreNames = genres, artworkUrl = visual,
                        previewUrl = "https://audio-ssl.itunes.apple.com/preview/fixture.m4a")
                }, listOf(owner), false)
            }
            // Public release naming/shape; notes, storefront response and genres are entirely synthetic.
            val sweet = edition(500, "NewJeans", "How Sweet - EP", listOf("Fixture Pop"),
                listOf("How Sweet", "Bubble Gum", "How Sweet (Instrumental)", "Bubble Gum (Instrumental)"))
            val superNative = edition(501, "NewJeans", "Supernatural - Single", listOf("Fixture Rock"),
                listOf("Supernatural", "Right Now", "Supernatural (Instrumental)", "Right Now (Instrumental)"))
            val dall = edition(502, "ARTMS", "<Dall>", listOf("Fixture Pop"),
                (1..11).map { if (it == 8) "Unf/Air" else "Fixture Member $it" })
            val releases = mapOf("NewJeans How Sweet" to sweet, "NewJeans Supernatural" to superNative,
                "ARTMS _Dall_" to dall)
            val exactTracks = releases.values.flatMap { it.tracks }.associateBy { it.id }
            val parsed = restoreDocument(
                "Music/Fixture/Artist/NewJeans/How Sweet/01 How Sweet.mp3" to 10,
                "Music/Fixture/Artist/NewJeans/How Sweet/02 Bubble Gum.mp3" to 10,
                "Music/Fixture/Artist/NewJeans/Supernatural/01 Supernatural.mp3" to 10,
                "Music/Fixture/Artist/NewJeans/Supernatural/02 Right Now.mp3" to 10,
                "Music/Fixture/Artist/ARTMS/_Dall_/01 Fixture Member 1.mp3" to 10,
                "Music/Fixture/Artist/ARTMS/_Dall_/08 Unf_Air.mp3" to 10,
            )
            val native = listening.recordingRatingDao()
            val manual = superNative.tracks[0].scopedId
            val cleared = superNative.tracks[1].scopedId
            native.setRating(manual, 3.0, 5)
            native.setRating(cleared, 4.0, 6)
            native.clearRating(cleared, 7)
            val empty = AmsSmartPlaylistCatalog(catalog, access) { 42L }
            suspend fun local() = RatingsBackup.restore(context, parsed, catalog = catalog, listening = listening,
                linkCatalog = { keys -> linkAmsRatingsDuringRestore(context, catalog, listening, keys, empty,
                    currentGate = access::currentGateOrNull) })
            val base = local()
            assertEquals(6, base.catalogPending)
            assertEquals(0, base.catalogLinked)
            val sent = mutableListOf<String>()
            val cursor = object : AmsRestoreCursor {
                override fun load(archive: String) = 0
                override fun save(archive: String, position: Int) = Unit
            }
            val resolved = RatingsBackup.finishOptInCatalogSearch(context, parsed, base, "internal", {}, catalog,
                listening, searchCatalog = { keys ->
                    searchUnknownAmsRestoreReleases(parsed.onlineReleaseHints, keys, emptyList(), cursor,
                        { true }, search = { term ->
                            sent += term
                            AppleMusicWebPage(listOf(releases.getValue(term).identity), 1, 12, false)
                        }, album = { id -> releases.values.single { it.identity.id == id } },
                        promote = { albums, batch ->
                            val result = promoteAmsPreparedRatings(context, albums, { true }, listening, catalog,
                                restoreKeys = batch)
                            result.saved to result.shadowed
                        }, pause = {})
                })
            assertEquals(releases.keys, sent.toSet())
            assertEquals(4, resolved.catalogLinked)
            assertEquals(2, resolved.catalogProtected)
            assertEquals(0, resolved.catalogPending)
            assertEquals(3.0, native.current(manual)?.ratingValue)
            assertNull(native.current(cleared))
            assertTrue(listOf(sweet, superNative).flatMap { it.tracks.drop(2) }.none {
                native.current(it.scopedId) != null
            })
            val sourceOnly = (query.rules as SmartPlaylistRule.Group).children.filterIsInstance<SmartPlaylistRule.Comparison>()
                .filterNot { it.field == SmartPlaylistRuleField.GENRE }
            val ratingOnly = query.copy(rules = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, sourceOnly))
            val withGenre = query.copy(rules = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, sourceOnly +
                SmartPlaylistRule.Comparison(SmartPlaylistRuleField.GENRE, SmartPlaylistRuleOperator.CONTAINS,
                    textValue = "Fixture Pop")))
            suspend fun run(rule: SmartPlaylistV2Query) = previewAmsSmartPlaylist(context, rule, empty, listening, catalog,
                currentGate = access::currentGateOrNull, activeSample = { error("No playlist discovery") },
                ratedMetadataReader = { _, market, ids, _ ->
                    assertEquals("br", market)
                    ids.mapNotNull { id -> exactTracks[id]?.let { id to it } }.toMap()
                })
            val rows = run(ratingOnly)
            assertEquals(4, rows.size)
            assertEquals(rows.map { it.reference.externalId }.toSet(),
                run(withGenre).map { it.reference.externalId }.toSet())
            assertTrue(rows.all { it.artwork == visual })
            assertTrue(empty.read().albums.isEmpty())
            assertEquals(6, local().catalogPreviouslyResolved)
        } finally { listening.close(); catalog.close() }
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
