package com.music.aria.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalGenreTaxonomyTest {
    @Test fun genrePreviewRunsTextSearchRatherThanJumpingToCategory() {
        val kpop = canonicalExploreGenreSearchHits("k-pop").first()
        val submitted = mutableListOf<String>()
        com.music.aria.ui.screens.submitCanonicalGenrePreview(kpop, submitted::add)
        assertEquals(listOf("K-pop"), submitted)
        val metal = canonicalExploreGenreSearchHits("metal").first()
        com.music.aria.ui.screens.submitCanonicalGenrePreview(metal, submitted::add)
        assertEquals(listOf("K-pop", "Metal"), submitted)
        assertTrue(metal.browseId?.startsWith("catalog:GENRE:") == true)
    }

    @Test fun exploreIndexRemainsGenreOnlyWhileSubgenresHaveUniqueCanonicalIds() {
        assertTrue(canonicalExploreGenres.size > 12)
        assertTrue(canonicalExploreGenres.all { it.rootEligible })
        assertTrue(canonicalExploreGenres.any { it.tag == "metal" && it.parentTag == "rock" })
        assertFalse(canonicalExploreGenres.any { it.tag == "death metal" })
        assertEquals(
            canonicalAllExploreGenres.size,
            canonicalAllExploreGenres.map(::canonicalGenreBrowseId).distinct().size,
        )
        assertEquals("metal", canonicalExploreGenreForBrowseId("catalog:GENRE:death metal")?.parentTag)
        assertNull(canonicalExploreGenreForBrowseId("catalog:GENRE:not-a-genre"))
    }

    @Test fun aGenreShowsSquareNavigationCardsAndAChildShowsOtherStyles() {
        val metal = canonicalExploreGenreForBrowseId("catalog:GENRE:metal")!!
        val death = canonicalExploreGenreForBrowseId("catalog:GENRE:death metal")!!
        val children = canonicalExploreGenreRelationsShelf(metal)!!
        val deathChildren = canonicalExploreGenreRelationsShelf(death)!!
        val siblings = canonicalExploreGenreRelationsShelf(
            canonicalExploreGenreForBrowseId("catalog:GENRE:technical death metal")!!)!!
        assertEquals(com.music.aria.data.model.CatalogShelfRole.GENRE_RELATIONS, children.catalogRole)
        assertEquals(com.music.aria.data.model.CatalogShelfRole.GENRE_RELATIONS, siblings.catalogRole)
        assertEquals("Subgêneros", children.title)
        assertEquals("Subgêneros", deathChildren.title)
        assertEquals("Estilos relacionados", siblings.title)
        assertTrue(children.items.any { it.browseId == canonicalGenreBrowseId(death) })
        assertTrue(siblings.items.none { it.browseId == canonicalGenreBrowseId(death) })
        assertTrue(siblings.items.any { it.title == "Melodic Death Metal" })
        assertTrue(deathChildren.items.any { it.title == "Progressive Death Metal" })
        assertFalse(deathChildren.items.any { it.title == "Black Metal" })
        assertTrue(children.items.all { it.videoId == null && it.thumbnailUrl == null })
    }

    @Test fun relationAndSearchCardsUseTheSameExactGenreArtwork() {
        val metal = canonicalExploreGenreForBrowseId("catalog:GENRE:metal")!!
        val covers = mapOf("death metal" to "https://is1-ssl.mzstatic.com/death.jpg")
        val children = canonicalExploreGenreRelationsShelf(metal, covers = covers)!!.items
        assertEquals(covers["death metal"], children.single { it.browseId == "catalog:GENRE:death metal" }.thumbnailUrl)
        assertTrue(children.filter { it.browseId != "catalog:GENRE:death metal" }.all { it.thumbnailUrl == null })
        assertEquals(covers["death metal"], canonicalExploreGenreSearchHits("death metal", covers = covers).first().thumbnailUrl)
    }

    @Test fun searchIsAccentInsensitiveAndCategoriesAreNotAudio() {
        assertEquals("catalog:GENRE:metal", canonicalExploreGenreSearchHits("metal").first().browseId)
        val death = canonicalExploreGenreSearchHits("death metal").first()
        assertEquals("Death Metal", death.title)
        assertEquals("Categoria", death.subtitle)
        assertTrue(canonicalExploreGenreSearchHits("metal").all { it.subtitle == "Categoria" })
        assertNull(death.videoId)
        assertTrue(canonicalExploreGenreSearchHits("camara").any { it.title == "Música de câmara" })
        assertTrue(canonicalExploreGenreSearchHits("x").isEmpty())
        assertTrue(canonicalExploreGenreSearchHits("fabricated-tag").isEmpty())
    }

    @Test fun exactTaxonomyRoutesIncludingEverySubgenreAreSearchable() {
        for (genre in canonicalAllExploreGenres) {
            val result = canonicalExploreGenreSearchHits(genre.tag, limit = 12)
            assertTrue("Missing exact route: ${genre.tag}",
                result.any { it.browseId == canonicalGenreBrowseId(genre) })
            assertEquals(result.map { it.browseId }.distinct(), result.map { it.browseId })
            assertTrue(result.all { it.videoId == null && it.subtitle == "Categoria" })
            assertEquals(genre, canonicalExploreGenreForBrowseId(canonicalGenreBrowseId(genre)))
        }
    }

    @Test fun familiarSpellingsFindTheSameCategoryWithoutProviderNames() {
        val terms = mapOf("Kpop" to "k-pop", "K–pop" to "k-pop",
            "k pop" to "k-pop", "hiphop" to "hip-hop",
            "R&B" to "rnb", "rhythm and blues" to "rnb",
            "vocal jazz" to "vocal jazz", "progressive-metal" to "progressive metal",
            "alternative country" to "alt-country")
        for ((query, tag) in terms) {
            val result = canonicalExploreGenreSearchHits(query).first()
            assertEquals("catalog:GENRE:$tag", result.browseId)
            assertEquals("Categoria", result.subtitle)
        }
        assertTrue(canonicalExploreGenreSearchHits("invented jazz artist").isEmpty())
    }

    @Test fun relatedEdgesAreDirectAndAcyclicAtEveryDepth() {
        val byTag = canonicalAllExploreGenres.associateBy { it.tag }
        assertEquals(canonicalAllExploreGenres.size, byTag.size)
        for (genre in canonicalAllExploreGenres) {
            val seen = mutableSetOf(genre.tag)
            var parent = genre.parentTag
            while (parent != null) {
                val node = requireNotNull(byTag[parent])
                assertTrue("Cycle from ${genre.tag}", seen.add(node.tag))
                parent = node.parentTag
            }
            val children = canonicalAllExploreGenres.filter { it.parentTag == genre.tag }
            val related = canonicalExploreGenreRelationsShelf(genre).orEmptyItems()
            val expected = if (children.isNotEmpty()) children else
                genre.parentTag?.let { p ->
                    canonicalAllExploreGenres.filter { it.parentTag == p && it.tag != genre.tag }
                }.orEmpty()
            assertEquals(expected.map(::canonicalGenreBrowseId), related.map { it.browseId })
        }
    }

    @Test fun rockDoesNotFlattenMetalGrandchildrenAndMetalKeepsExploreShortcut() {
        fun ids(tag: String) = canonicalExploreGenreRelationsShelf(
            requireNotNull(canonicalExploreGenreForBrowseId("catalog:GENRE:$tag")))
            .orEmptyItems().map { it.browseId }
        assertTrue("catalog:GENRE:metal" in ids("rock"))
        assertFalse("catalog:GENRE:death metal" in ids("rock"))
        assertTrue("catalog:GENRE:death metal" in ids("metal"))
        assertFalse("catalog:GENRE:technical death metal" in ids("metal"))
        assertTrue("catalog:GENRE:technical death metal" in ids("death metal"))
        assertTrue(canonicalExploreGenreShelf("Genres").items.any { it.browseId == "catalog:GENRE:metal" })
    }

    private fun com.music.aria.data.model.HomeShelf?.orEmptyItems() =
        this?.items.orEmpty()

    @Test fun frozenParityMatrixHasExplicitTypedMappingsAndCanonicalRelations() {
        assertEquals(9, com.music.aria.ui.idmParityMainGenres.distinct().size)
        assertEquals(6, com.music.aria.ui.idmParitySubgenres.distinct().size)
        val matrix = com.music.aria.ui.idmParityMainGenres +
            com.music.aria.ui.idmParitySubgenres
        for (tag in matrix) {
            val category = com.music.aria.ui.canonicalAllExploreGenres.single { it.tag == tag }
            assertTrue(com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy.supports(tag))
            assertTrue(com.music.aria.ui.discogsEditorialQueriesForTag(tag).isNotEmpty())
            if (tag in com.music.aria.ui.idmParitySubgenres) {
                assertNotNull(category.parentTag)
                val parent = com.music.aria.ui.canonicalAllExploreGenres.single {
                    it.tag == category.parentTag
                }
                assertTrue(com.music.aria.ui.canonicalExploreGenreRelationsShelf(parent)
                    ?.items.orEmpty().any { it.browseId == "catalog:GENRE:$tag" })
                assertFalse(com.music.aria.ui.canonicalExploreGenreRelationsShelf(category)
                    ?.items.orEmpty().any { it.browseId == "catalog:GENRE:$tag" })
            }
        }
    }

    @Test fun asianPopShortcutsAndCpopChildrenRemainDirect() {
        val roots = canonicalExploreGenres.map { it.tag }.toSet()
        assertTrue(roots.containsAll(listOf("c-pop", "k-pop", "j-pop", "t-pop",
            "v-pop", "p-pop", "indian pop", "afrobeats", "afrobeat", "amapiano",
            "regional mexican", "axé", "choro", "frevo")))
        fun children(tag: String) = canonicalExploreGenreRelationsShelf(
            requireNotNull(canonicalExploreGenreForBrowseId("catalog:GENRE:$tag")))
            .orEmptyItems().map { it.browseId }.toSet()
        assertEquals(setOf("catalog:GENRE:mandopop", "catalog:GENRE:cantopop",
            "catalog:GENRE:hokkien pop"), children("c-pop"))
        assertTrue("catalog:GENRE:c-pop" in children("pop"))
        assertFalse("catalog:GENRE:mandopop" in children("pop"))
        assertTrue("catalog:GENRE:indian classical" in roots.map { "catalog:GENRE:$it" })
        assertFalse("catalog:GENRE:corridos tumbados" in children("regional mexican"))
        assertTrue("catalog:GENRE:corridos tumbados" in children("corrido"))
    }

    @Test fun musicBrainzLabelsDoNotChangeCanonicalBrowseIdsOrInferParentIdentity() {
        val expected = mapOf("hip-hop" to "hip hop", "rnb" to "r&b",
            "alt-country" to "alternative country", "regional mexican" to "regional mexicano",
            "corridos tumbados" to "corrido tumbado", "cold wave" to "coldwave",
            "euro disco" to "euro-disco", "italo disco" to "italo-disco",
            "nu-disco" to "nu disco", "samba rock" to "samba-rock",
            "synthpop" to "synth-pop", "uplifting trance" to "melodic trance")
        assertEquals(expected, canonicalMusicBrainzGenreLabels)
        for ((route,label) in expected) {
            val category = requireNotNull(canonicalExploreGenreForBrowseId("catalog:GENRE:$route"))
            assertEquals("catalog:GENRE:$route", canonicalGenreBrowseId(category))
            assertEquals(label, canonicalMusicBrainzGenreLabel(route))
        }
        assertEquals("c-pop", canonicalMusicBrainzGenreLabel("c-pop"))
        assertEquals("mandopop", canonicalMusicBrainzGenreLabel("mandopop"))
        assertEquals("progressive death metal", canonicalMusicBrainzGenreLabel("progressive death metal"))
        assertEquals("funk carioca", canonicalMusicBrainzGenreLabel("funk carioca"))
        assertNull(canonicalMusicBrainzGenreLabel("hard metal"))
        assertNull(canonicalMusicBrainzGenreLabel("not-a-genre"))
    }

}
