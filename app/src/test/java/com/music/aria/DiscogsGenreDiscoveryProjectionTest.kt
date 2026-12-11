package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.metadata.discogs.*
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class DiscogsGenreDiscoveryProjectionTest {
    private fun master(id: Long, style: String) =
        DiscogsEditorialCandidate(id, id + 100, "Album $id", "Artist", 2020,
            listOf("Album"), nativeGenres = listOf("Jazz"), nativeStyles = listOf(style))

    @Test fun probeEvidenceIsAvailableToExploreAndExactRouteResolution() {
        val home = DiscogsHomePageSnapshot()
        val genre = DiscogsGenrePageSnapshot()
        val order = listOf(BuiltInProviderKeys.DISCOGS)
        val rows = listOf(master(1, "Fixture Jazz Style"))
        val category = observedDiscogsExploreGenres(order, home, genre, rows)
            .single { it.title == "Fixture Jazz Style" }
        assertEquals(DiscogsEditorialQuery("Fixture Jazz Style", true),
            observedDiscogsGenreQuery(category.tag, discogsTaxonomySeeds(home, genre, rows)))
        assertTrue(observedDiscogsExploreGenres(emptyList(), home, genre, rows).isEmpty())
    }

    @Test fun conflictingMasterObservationsCannotAuthorizeAStyle() {
        val rows = listOf(master(1, "Fixture Jazz Style"), master(1, "Different Style"))
        assertTrue(discogsTaxonomySeeds(DiscogsHomePageSnapshot(),
            DiscogsGenrePageSnapshot(), rows).isEmpty())
    }
}
