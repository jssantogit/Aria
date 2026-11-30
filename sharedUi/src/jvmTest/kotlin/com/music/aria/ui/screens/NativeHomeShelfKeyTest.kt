package com.music.aria.ui.screens

import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import org.junit.Assert.*
import org.junit.Test

class NativeHomeShelfKeyTest {
    private val releases = HomeShelf("Lançamentos", emptyList(), catalogRole = CatalogShelfRole.HOME_RELEASES)
    private val albums = HomeShelf("Álbuns", emptyList(), catalogRole = CatalogShelfRole.HOME_ALBUMS)
    private val local = HomeShelf("Recentes", emptyList())

    @Test fun semanticKeysSurviveTranslationInsertionAndContentUpdates() {
        val before = homeShelfRenderKeys(listOf(releases, albums))
        val updated = releases.copy(title = "New releases", items = listOf(ShelfItem("A", "", null, null, "native:a")))
        val after = homeShelfRenderKeys(listOf(local, albums, updated))
        assertEquals(before[0], after[2])
        assertEquals(before[1], after[1])
        assertEquals("catalog-module:home/releases", after[2])
    }

    @Test fun differentGenresNeverShareHorizontalShelfIdentity() {
        val genreShelf = albums.copy(catalogRole = CatalogShelfRole.GENRE_ALBUMS)
        val rock = homeShelfRenderKeys(listOf(genreShelf), "rock").single()
        val jazz = homeShelfRenderKeys(listOf(genreShelf), "jazz").single()
        assertNotEquals(rock, jazz)
        assertEquals(rock, homeShelfRenderKeys(listOf(local, genreShelf.copy(title = "Albums")), "rock").last())
    }

    @Test fun duplicateRolesAndLegacyTitlesNeverCollide() {
        val shelves = listOf(releases, releases.copy(title = "Other"), local, local, albums)
        val keys = homeShelfRenderKeys(shelves)
        assertEquals(keys.size, keys.distinct().size)
        assertEquals("catalog-module:home/albums", keys.last())
        assertTrue(keys.first().startsWith("legacy-shelf:"))
    }
}
