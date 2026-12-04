package com.music.aria.data.listening

import android.app.Application
import androidx.room.Room
import com.music.aria.data.catalog.CanonicalAvailableRecordingTags
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.CanonicalLibraryAvailabilityReader
import com.music.aria.data.catalog.CanonicalLibraryAvailabilityRepository
import com.music.aria.data.catalog.CanonicalLibraryProviderConfigurationReader
import com.music.aria.data.catalog.RoomCanonicalLibraryAvailabilityStore
import com.music.aria.data.catalog.MediaAssetEntity
import com.music.aria.data.catalog.MediaAssetTagsEntity
import com.music.aria.data.catalog.RecordingEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class MusicSemanticEvidenceTest {
    @Test
    fun realCatalogTagsRespectCurrentSourceAndKeepUnknownDistinctFromEmpty() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.catalogDao()
            val home = "opensubsonic:home"
            val other = "opensubsonic:other"
            for (id in listOf("shared", "empty", "unknown")) {
                dao.upsertRecording(RecordingEntity(id, id, "Artist", 180_000L))
                dao.upsertMediaAsset(MediaAssetEntity("home:$id", id, home, id,
                    "opensubsonic://home/$id", null, null, null, null))
            }
            dao.upsertMediaAsset(MediaAssetEntity("other:shared", "shared", other,
                "shared", "opensubsonic://other/shared", null, null, null, null))
            dao.upsertMediaAssetTags(MediaAssetTagsEntity("home:shared",
                """["Dream Pop","dream pop","K-Pop"]""", """["Calm"]""",
                bpmsJson = "[128.0]", stylesJson = """["Shoegaze"]"""))
            dao.upsertMediaAssetTags(MediaAssetTagsEntity("other:shared", """["Jazz"]""", null))
            dao.upsertMediaAssetTags(MediaAssetTagsEntity("home:empty", "[]", "[]"))
            var scope = setOf(home)
            val reader = MusicSemanticEvidenceReader(CanonicalLibraryAvailabilityRepository(
                RoomCanonicalLibraryAvailabilityStore(dao), CanonicalLibraryProviderConfigurationReader { scope },
            ))
            val initial = reader.read(listOf("shared", "empty", "unknown", "missing", "shared"))
            val genre = MusicSemanticField.GENRE
            assertEquals(setOf("dream pop", "k-pop"), initial.getValue("shared").labels.getValue(genre).values)
            assertEquals(MusicSemanticCoverage.COMPLETE, initial.getValue("empty").labels.getValue(genre).coverage)
            assertEquals(MusicSemanticCoverage.UNKNOWN, initial.getValue("unknown").labels.getValue(genre).coverage)
            assertEquals(MusicSemanticCoverage.UNKNOWN, initial.getValue("missing").labels.getValue(genre).coverage)
            assertEquals(setOf(128.0), initial.getValue("shared").tempo.reportedBpms)
            val captured = requireNotNull(reader.openReadScope())
            assertTrue(captured.isCurrent())
            assertEquals(initial.getValue("shared"), captured.read(listOf("shared")).getValue("shared"))
            scope = setOf(other)
            assertFalse(captured.isCurrent())
            assertEquals(MusicSemanticCoverage.UNKNOWN,
                captured.read(listOf("shared")).getValue("shared").labels.getValue(genre).coverage)
            scope = setOf(home)
            // A previously observed revocation must not revive an old request.
            assertFalse(captured.isCurrent())
            scope = setOf(other)
            assertEquals(setOf("jazz"), reader.read(listOf("shared")).getValue("shared").labels.getValue(genre).values)
            scope = emptySet()
            assertEquals(MusicSemanticCoverage.UNKNOWN, reader.read(listOf("shared")).getValue("shared").labels.getValue(genre).coverage)
        } finally { db.close() }
    }

    @Test
    fun channelComparisonAbstainsForMissingAndConflictingEvidence() = runTest {
        val rows = listOf(
            CanonicalAvailableRecordingTags("a", genres = listOf("Pop", "Rock"), genreEvidenceUnknown = false,
                bpms = listOf(120.0), bpmEvidenceUnknown = false),
            CanonicalAvailableRecordingTags("b", genres = listOf("pop"), genreEvidenceUnknown = true,
                bpms = listOf(100.0), bpmEvidenceUnknown = false),
            CanonicalAvailableRecordingTags("c", genres = listOf("Jazz"), genreEvidenceUnknown = true,
                bpms = listOf(120.0, 240.0), bpmEvidenceUnknown = false),
            CanonicalAvailableRecordingTags("d", genres = listOf("Jazz"), genreEvidenceUnknown = false),
            CanonicalAvailableRecordingTags("bad", genres = listOf(" "), genreEvidenceUnknown = false,
                bpms = listOf(Double.NaN), bpmEvidenceUnknown = false),
        )
        val availability = object : CanonicalLibraryAvailabilityReader {
            override suspend fun availableRecordingIds() = rows.map { it.recordingId }
            override suspend fun availableRecordingTags(recordingIds: List<String>) = rows.filter { it.recordingId in recordingIds }
        }
        val evidence = MusicSemanticEvidenceReader(availability).read(rows.map { it.recordingId })
        val a = evidence.getValue("a")
        val genre = MusicSemanticField.GENRE
        val partial = a.compareTo(evidence.getValue("b"))
        assertEquals(0.5, requireNotNull(partial.fields.getValue(genre).overlap), 1e-12)
        assertFalse(partial.fields.getValue(genre).complete)
        assertEquals(100.0 / 120.0, requireNotNull(partial.tempoSimilarity), 1e-12)
        val ambiguous = a.compareTo(evidence.getValue("c"))
        assertNull(ambiguous.fields.getValue(genre).overlap)
        assertNull(ambiguous.tempoSimilarity)
        assertEquals(0.0, requireNotNull(a.compareTo(evidence.getValue("d")).fields.getValue(genre).overlap), 0.0)
        assertEquals(MusicSemanticCoverage.UNKNOWN, evidence.getValue("bad").labels.getValue(genre).coverage)
        assertEquals(MusicSemanticCoverage.UNKNOWN, evidence.getValue("bad").tempo.coverage)
    }

    @Test
    fun conservativeScopeRetainsOnlyCommonLabelsWithoutChangingLegacyUnion() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.catalogDao()
            val home = "opensubsonic:home"
            val other = "opensubsonic:other"
            val ids = listOf("overlap", "disjoint", "same", "missing", "empty", "mixed")
            for (id in ids) {
                dao.upsertRecording(RecordingEntity(id, id, "Artist", 180_000L))
                for ((prefix, provider) in listOf("h" to home, "o" to other)) {
                    dao.upsertMediaAsset(MediaAssetEntity("$prefix:$id", id, provider, id,
                        "opensubsonic://$prefix/$id", null, null, null, null))
                }
            }
            val pairs = mapOf(
                "overlap" to ("""["Pop","Dance"]""" to """["pop","Indie"]"""),
                "disjoint" to ("""["Jazz"]""" to """["Rock"]"""),
                "same" to ("""["  Dream Pop  ","POP"]""" to """["pop","dream pop"]"""),
                "missing" to ("""["Ambient"]""" to null),
                "empty" to ("[]" to "[]"),
                "mixed" to ("""["House"]""" to "[]"),
            )
            for ((id, tags) in pairs) {
                dao.upsertMediaAssetTags(MediaAssetTagsEntity("h:$id", tags.first, null))
                if (tags.second != null)
                    dao.upsertMediaAssetTags(MediaAssetTagsEntity("o:$id", tags.second, null))
            }
            var configured = setOf(home, other)
            val reader = MusicSemanticEvidenceReader(CanonicalLibraryAvailabilityRepository(
                RoomCanonicalLibraryAvailabilityStore(dao),
                CanonicalLibraryProviderConfigurationReader { configured },
            ))
            val baseline = reader.read(ids)
            val scope = requireNotNull(reader.openReadScope(conservativeCopies = true))
            val rows = scope.read(ids.take(3)) + scope.read(ids.drop(3))
            val genre = MusicSemanticField.GENRE
            fun labels(id: String) = rows.getValue(id).labels.getValue(genre)
            assertEquals(setOf("pop", "dance", "indie"), baseline.getValue("overlap").labels.getValue(genre).values)
            assertEquals(MusicSemanticLabels(setOf("pop"), MusicSemanticCoverage.PARTIAL), labels("overlap"))
            assertEquals(MusicSemanticLabels(emptySet(), MusicSemanticCoverage.UNKNOWN), labels("disjoint"))
            assertEquals(MusicSemanticLabels(setOf("dream pop", "pop"), MusicSemanticCoverage.COMPLETE), labels("same"))
            assertEquals(MusicSemanticLabels(setOf("ambient"), MusicSemanticCoverage.PARTIAL), labels("missing"))
            assertEquals(MusicSemanticLabels(emptySet(), MusicSemanticCoverage.COMPLETE), labels("empty"))
            assertEquals(MusicSemanticLabels(setOf("house"), MusicSemanticCoverage.PARTIAL), labels("mixed"))
            assertEquals(baseline, reader.read(ids))
            configured = setOf(home)
            assertFalse(scope.isCurrent())
            assertEquals(MusicSemanticCoverage.UNKNOWN,
                scope.read(listOf("overlap")).getValue("overlap").labels.getValue(genre).coverage)
            assertEquals(setOf("pop", "dance"), requireNotNull(reader.openReadScope(conservativeCopies = true))
                .read(listOf("overlap")).getValue("overlap").labels.getValue(genre).values)
        } finally { db.close() }
    }


    @Test
    fun revokedDuringQueryDiscardsAllLabelsAndStopsFurtherStoreReads() = runTest {
        val home = "opensubsonic:home"
        var configured = setOf(home, "opensubsonic:other")
        var queries = 0
        val store = object : com.music.aria.data.catalog.CanonicalLibraryAvailabilityStore {
            override suspend fun recordingIdsForProviders(providerKeys: List<String>) = emptyList<String>()
            override suspend fun tagsForProvider(providerKey: String, recordingIds: List<String>):
                List<com.music.aria.data.catalog.CanonicalScopedTagRow> {
                queries++
                configured = emptySet()
                return recordingIds.map { id ->
                    com.music.aria.data.catalog.CanonicalScopedTagRow(
                        id, "asset:$id", """["Pop"]""", null, null, null, null, null)
                }
            }
        }
        val reader = MusicSemanticEvidenceReader(CanonicalLibraryAvailabilityRepository(store,
            CanonicalLibraryProviderConfigurationReader { configured }))
        val scope = requireNotNull(reader.openReadScope(conservativeCopies = true))
        val rows = scope.read(List(401) { "id-$it" })
        assertEquals(401, rows.size)
        assertEquals(1, queries)
        assertTrue(rows.values.all { it.labels.values.all { label ->
            label.values.isEmpty() && label.coverage == MusicSemanticCoverage.UNKNOWN
        } })
        configured = setOf(home, "opensubsonic:other")
        assertFalse(scope.isCurrent())
        assertTrue(scope.read(listOf("id-1")).getValue("id-1").labels.values.all { it.values.isEmpty() })
        assertEquals(1, queries)
    }

}
