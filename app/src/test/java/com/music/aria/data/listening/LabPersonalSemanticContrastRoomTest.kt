package com.music.aria.data.listening

import android.app.Application
import androidx.room.Room
import com.music.aria.data.catalog.ArtistEntity
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.CanonicalLibraryAvailabilityRepository
import com.music.aria.data.catalog.CanonicalLibraryProviderConfigurationReader
import com.music.aria.data.catalog.MediaAssetEntity
import com.music.aria.data.catalog.MediaAssetTagsEntity
import com.music.aria.data.catalog.RecordingArtistCreditEntity
import com.music.aria.data.catalog.RecordingEntity
import com.music.aria.data.catalog.RoomCanonicalLibraryAvailabilityStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class LabPersonalSemanticContrastRoomTest {
    private data class Tags(
        val genre: String,
        val style: String,
        val mood: String,
        val otherStyle: String? = null,
        val otherMood: String? = null,
    )

    private data class TrackFixture(
        val artistIds: Set<String>,
        val tags: Tags,
    )

    @Test
    fun canonicalRoomIdentityAndConservativeTagsSupportOnlyVerifiedContrast() = runTest {
        val db = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java,
        ).allowMainThreadQueries().build()
        try {
            val dao = db.catalogDao()
            val home = "opensubsonic:home"
            val other = "opensubsonic:other"
            var configuredProviders = setOf(home, other)
            val fixtures = linkedMapOf(
                "heard-a" to TrackFixture(setOf("artist:a"), Tags("pop", "dance-pop", "upbeat")),
                "heard-b" to TrackFixture(setOf("artist:b"), Tags("ambient", "dark-ambient", "introspective")),
                "contrast" to TrackFixture(setOf("artist:contrast"), Tags("jazz", "jazz-fusion", "relaxed")),
                "primary" to TrackFixture(setOf("artist:primary"), Tags(
                    "alternative-rock", "post-punk", "melancholic",
                )),
                "primary-duplicate" to TrackFixture(setOf("artist:primary"), Tags(
                    "alternative-rock", "post-punk", "melancholic",
                )),
                "no-artist" to TrackFixture(emptySet(), Tags("jazz", "jazz-fusion", "relaxed")),
                "uncertain" to TrackFixture(setOf("artist:uncertain"), Tags(
                    "jazz", "jazz-fusion", "relaxed",
                    otherStyle = "post-rock",
                    otherMood = "melancholic",
                )),
                "collab" to TrackFixture(
                    setOf("artist:a", "artist:collab-b"),
                    Tags("jazz", "jazz-fusion", "relaxed"),
                ),
                "collab-secondary" to TrackFixture(
                    setOf("artist:collab-b"),
                    Tags("jazz", "jazz-fusion", "relaxed"),
                ),
                "collab-primary" to TrackFixture(
                    setOf("artist:primary", "artist:collab-c"),
                    Tags("jazz", "jazz-fusion", "relaxed"),
                ),
            )
            fixtures.keys.forEach { id ->
                dao.upsertRecording(RecordingEntity(id, id, "Same display artist", 180_000L))
            }
            fixtures.values.flatMap { it.artistIds }.distinct().forEach { artistId ->
                dao.upsertArtist(ArtistEntity(artistId, "Same display name"))
            }
            dao.upsertRecordingArtistCredits(fixtures.flatMap { (recordingId, fixture) ->
                fixture.artistIds.mapIndexed { position, artistId ->
                    RecordingArtistCreditEntity(recordingId, position, artistId)
                }
            })

            for ((recordingId, fixture) in fixtures) {
                for (provider in listOf(home, other)) {
                    val assetId = "$provider:$recordingId"
                    val style = if (provider == other) fixture.tags.otherStyle ?: fixture.tags.style
                        else fixture.tags.style
                    val mood = if (provider == other) fixture.tags.otherMood ?: fixture.tags.mood
                        else fixture.tags.mood
                    dao.upsertMediaAsset(MediaAssetEntity(
                        assetId, recordingId, provider, recordingId,
                        "opensubsonic://$provider/$recordingId", null, null, null, null,
                    ))
                    dao.upsertMediaAssetTags(MediaAssetTagsEntity(
                        assetId,
                        genresJson = """["${fixture.tags.genre}"]""",
                        moodsJson = """["$mood"]""",
                        stylesJson = """["$style"]""",
                    ))
                }
            }

            val availability = CanonicalLibraryAvailabilityRepository(
                RoomCanonicalLibraryAvailabilityStore(dao),
                CanonicalLibraryProviderConfigurationReader { configuredProviders },
            )
            val semanticReader = MusicSemanticEvidenceReader(availability)
            val identitySnapshot = RoomMusicIdentityEvidenceReader(db).read(fixtures.keys.toList())
            val canonicalArtistIds = identitySnapshot.mapNotNull { (id, identity) ->
                identity.artistIds.takeIf { it.isNotEmpty() }?.let { id to it }
            }.toMap()
            assertEquals(setOf("no-artist"), fixtures.keys - canonicalArtistIds.keys)
            assertTrue(identitySnapshot.getValue("no-artist").artistIds.isEmpty())
            assertEquals(setOf("artist:a", "artist:collab-b"),
                identitySnapshot.getValue("collab").artistIds)
            assertEquals(setOf("artist:a"), canonicalArtistIds.getValue("heard-a"))
            assertEquals(setOf("artist:b"), canonicalArtistIds.getValue("heard-b"))

            val scope = requireNotNull(semanticReader.openReadScope(conservativeCopies = true))
            assertTrue(scope.isCurrent())
            val metadata = scope.read(fixtures.keys.toList())
            assertTrue(scope.isCurrent())
            assertEquals(MusicSemanticCoverage.COMPLETE,
                metadata.getValue("contrast").labels.getValue(MusicSemanticField.GENRE).coverage)
            assertEquals(MusicSemanticCoverage.UNKNOWN,
                metadata.getValue("uncertain").labels.getValue(MusicSemanticField.STYLE).coverage)
            assertEquals(MusicSemanticCoverage.UNKNOWN,
                metadata.getValue("uncertain").labels.getValue(MusicSemanticField.MOOD).coverage)

            val rows = fixtures.keys.map { id ->
                LabPersonalDiscoveryCandidate(
                    recordingId = id,
                    observed = id == "heard-a" || id == "heard-b",
                    stars = null,
                    personalAdjustment = 0.0,
                )
            }
            val primarySurfaceIds = setOf("primary")
            val results = labPersonalSemanticContrastResultsByArtists(
                rows, metadata, canonicalArtistIds, primarySurfaceIds,
            ).associateBy { it.recordingId }

            assertEquals(LabPersonalSemanticContrastStatus.SUPPORTED,
                results.getValue("contrast").status)
            assertEquals(2, results.getValue("contrast").comparableArtistGroups)
            assertEquals(0, results.getValue("contrast").similarArtistGroups)
            assertEquals(LabPersonalSemanticContrastStatus.UNKNOWN, results.getValue("no-artist").status)
            assertEquals(LabPersonalSemanticContrastStatus.SUPPORTED, results.getValue("collab").status)
            assertEquals(2, results.getValue("collab").comparableArtistGroups)
            assertEquals(LabPersonalSemanticContrastStatus.SUPPORTED,
                results.getValue("collab-secondary").status)
            assertEquals(LabPersonalSemanticContrastStatus.UNKNOWN, results.getValue("uncertain").status)
            assertFalse("primary" in results)
            assertFalse("primary-duplicate" in results)
            assertFalse("collab-primary" in results)
            assertEquals(listOf("contrast", "collab"),
                labPersonalSemanticContrastLaneByArtists(rows, metadata, canonicalArtistIds, primarySurfaceIds))

            // One collaboration with two credits is still one recording, not two independent votes.
            val singleReferenceRows = rows.map { row ->
                row.copy(observed = row.recordingId == "heard-a" || row.recordingId == "collab")
            }
            val singleReferenceResults = labPersonalSemanticContrastResultsByArtists(
                singleReferenceRows, metadata, canonicalArtistIds, primarySurfaceIds,
            ).associateBy { it.recordingId }
            assertEquals(LabPersonalSemanticContrastStatus.FAMILIAR,
                singleReferenceResults.getValue("contrast").status)
            assertEquals(LabPersonalSemanticContrastStatus.UNKNOWN,
                singleReferenceResults.getValue("heard-b").status)
            assertEquals(1, singleReferenceResults.getValue("heard-b").comparableArtistGroups)

            // A captured metadata scope is permanently invalid after provider revocation.
            configuredProviders = setOf(home)
            assertFalse(scope.isCurrent())
            val revoked = scope.read(fixtures.keys.toList())
            assertTrue(revoked.values.all { evidence ->
                evidence.labels.values.all { it.values.isEmpty() && it.coverage == MusicSemanticCoverage.UNKNOWN }
            })
            val revokedResults = labPersonalSemanticContrastResultsByArtists(
                rows, revoked, canonicalArtistIds, primarySurfaceIds,
            ).associateBy { it.recordingId }
            assertEquals(LabPersonalSemanticContrastStatus.UNKNOWN,
                revokedResults.getValue("contrast").status)
            assertTrue(labPersonalSemanticContrastLaneByArtists(
                rows, revoked, canonicalArtistIds, primarySurfaceIds,
            ).isEmpty())
        } finally {
            db.close()
        }
    }
}
