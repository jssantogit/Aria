package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.metadata.discogs.*
import com.music.aria.data.providers.BuiltInProviderKeys
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DiscogsTaxonomyProbeBatchTest {
    private fun genre(label: String, kind: NativeGenreKind = NativeGenreKind.GENRE) =
        NativeGenreObservation(NativeGenreKey(BuiltInProviderKeys.DISCOGS, null,
            label.lowercase(java.util.Locale.ROOT), kind), label, NativeGenreEvidence.NATIVE_TAXONOMY)

    private fun master(id: Long, genres: List<String>, styles: List<String>) =
        DiscogsEditorialCandidate(id, id + 100, "Album $id", "Artist", 2020,
            listOf("Album"), nativeGenres = genres, nativeStyles = styles)

    @Test fun verifiedMasterStylesDriveFurtherTypedQueries() = runBlocking {
        val requests = mutableListOf<DiscogsEditorialQuery>()
        val source = DiscogsTaxonomyProbeSource { query, _, _ ->
            requests += query
            val rows = if (requests.size == 1) listOf(master(1, listOf("Jazz"), listOf("Soul Jazz")))
                else listOf(master(2, listOf("Jazz"), listOf("Soul Jazz", "Spiritual Jazz")))
            DiscogsGranularRead.Page(rows, null, 1, 1)
        }
        val result = probeDiscogsGenreTaxonomy(source, listOf(genre("Jazz")))
        assertEquals(listOf(DiscogsEditorialQuery("Jazz", false),
            DiscogsEditorialQuery("Soul Jazz", true)), requests)
        assertEquals(setOf("jazz", "soul jazz", "spiritual jazz"),
            result.observations.map { it.key.nativeId }.toSet())
        assertTrue(result.observations.all { it.parent == null })
    }

    @Test fun interruptionPreservesCursorAndStopsAdditionalReads() = runBlocking {
        val retry = DiscogsEditorialCursor(page = 2)
        var calls = 0
        val source = DiscogsTaxonomyProbeSource { _, _, _ ->
            calls++
            DiscogsGranularRead.Interrupted(emptyList(), retry, DiscogsEditorialResult.Throttled(60))
        }
        val seed = genre("Jazz")
        val result = probeDiscogsGenreTaxonomy(source, listOf(seed, genre("Rock")))
        assertEquals(1, calls)
        assertEquals(retry, result.continuations[seed.key])
        assertTrue(result.sampled.isEmpty())
        assertTrue(result.interruption is DiscogsEditorialResult.Throttled)
    }

    @Test fun communityHintsDoNotCreateRoutesAndCursorResumesAfterNewLabels() = runBlocking {
        val requests = mutableListOf<Pair<String, Int>>()
        val source = DiscogsTaxonomyProbeSource { query, cursor, _ ->
            requests += query.sourceName to cursor.page
            DiscogsGranularRead.Page(emptyList(),
                if (cursor.page == 1) DiscogsEditorialCursor(page = 2) else null, 1, 0)
        }
        val seeds = listOf(genre("Jazz"), genre("Rock"))
        val first = probeDiscogsGenreTaxonomy(source, seeds, requestBudget = 1,
            communityHints = listOf(LastFmCommunityGenreEvidence("favorites", 1000),
                LastFmCommunityGenreEvidence("rock", 20)))
        val next = probeDiscogsGenreTaxonomy(source, seeds, first)
        assertEquals(listOf("Rock" to 1, "Jazz" to 1, "Rock" to 2), requests)
        assertEquals(setOf("jazz", "rock"), next.observations.map { it.key.nativeId }.toSet())
        assertFalse(next.observations.any { it.key.nativeId == "favorites" })
    }
}
