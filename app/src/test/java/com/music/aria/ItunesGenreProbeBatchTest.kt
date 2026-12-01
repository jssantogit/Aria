package com.music.aria

import com.music.aria.data.catalog.metadata.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ItunesGenreProbeBatchTest {
    private fun edition(id: Long, genre: String) = ItunesEditorialRelease(
        appleScopedId = "itunes:br:album:$id", appleCollectionId = id, storefront = "br",
        title = "Music $id", artistName = "Band", artistId = 42,
        releaseDate = "2026-11-01", genre = genre,
        format = ItunesEditorialReleaseFormat.UNCLASSIFIED,
        artworkUrl = null, trackCount = 2, tracks = emptyList(),
        musicBrainzReleaseGroupId = null, musicBrainzArtistId = null,
        musicBrainzRecordingIds = emptyMap(),
    )

    @Test fun newLabelsDriveLaterProbesWithoutAFixedDictionary() = runBlocking {
        val terms = mutableListOf<String>()
        val source = AppleNativeGenreSearchSource { term, market ->
            assertEquals("br", market)
            terms += term
            AppleEditorialLoad.Success(
                if (term == "Jazz") listOf(edition(2, "Soul Jazz"))
                else listOf(edition(3, "Spiritual Jazz")),
                AppleEditorialReadState.COMPLETE)
        }
        val result = probeItunesGenreTaxonomy(source, listOf(edition(1, "Jazz")), requestBudget = 2)
        assertEquals(listOf("Jazz", "Soul Jazz"), terms)
        assertEquals(setOf("jazz", "soul jazz", "spiritual jazz"),
            result.observations.map { it.key.nativeId }.toSet())
        assertEquals(setOf("jazz", "soul jazz"), result.attemptedLabels)
    }

    @Test fun sourceFailureStopsBatchAndCanBeRetried() = runBlocking {
        val terms = mutableListOf<String>()
        val source = AppleNativeGenreSearchSource { term, _ ->
            terms += term
            AppleEditorialLoad.Failure(ItunesCatalogFailure.UNAVAILABLE)
        }
        val seed = listOf(edition(1, "Jazz"), edition(2, "Soul Jazz"))
        val first = probeItunesGenreTaxonomy(source, seed)
        assertEquals(listOf("Jazz"), terms)
        assertEquals(setOf("jazz"), first.failedLabels)
        val retry = probeItunesGenreTaxonomy(source, first.evidence,
            completedLabels = first.attemptedLabels - first.failedLabels)
        assertEquals(listOf("Jazz", "Jazz"), terms)
        assertEquals(2, retry.observations.size)
    }

    @Test fun contradictoryProductsAndWrongMarketsDoNotAuthorizeNewLabels() = runBlocking {
        val source = AppleNativeGenreSearchSource { _, _ ->
            AppleEditorialLoad.Success(listOf(edition(2, "Soul Jazz"), edition(2, "Other"),
                edition(3, "Foreign").copy(storefront = "us")), AppleEditorialReadState.COMPLETE)
        }
        val result = probeItunesGenreTaxonomy(source, listOf(edition(1, "Jazz")))
        assertEquals(listOf("jazz"), result.observations.map { it.key.nativeId })
        assertEquals(setOf("jazz"), result.attemptedLabels)
    }

    @Test fun communityHintsPrioritizeOnlyObservedNativeGenres() = runBlocking {
        val terms = mutableListOf<String>()
        val source = AppleNativeGenreSearchSource { term, _ ->
            terms += term
            AppleEditorialLoad.Success(emptyList(), AppleEditorialReadState.COMPLETE)
        }
        val evidence = listOf(edition(1, "Jazz"), edition(2, "Soul Jazz"))
        val hints = listOf(LastFmCommunityGenreEvidence("favorites", 10000),
            LastFmCommunityGenreEvidence("soul jazz", 100))
        val result = probeItunesGenreTaxonomy(source, evidence, requestBudget = 1, communityHints = hints)
        assertEquals(listOf("Soul Jazz"), terms)
        assertEquals(setOf("jazz", "soul jazz"), result.observations.map { it.key.nativeId }.toSet())
        probeItunesGenreTaxonomy(source, evidence, requestBudget = 1)
        assertEquals(listOf("Soul Jazz", "Jazz"), terms)
    }
}
