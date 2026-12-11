package com.music.aria

import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.matchesCatalogRole
import com.music.aria.ui.musicBrainzHomeEditorialShelves
import com.music.aria.ui.selectCatalogEditorial
import org.junit.Assert.*
import org.junit.Test

class DynamicCatalogHomeRoleTest {
    private val release = ShelfItem("Release", "Artist", null, null, "catalog:RELEASE_GROUP:a")
    private val local = ShelfItem("Local", "Artist", null, null, "local:a")

    @Test fun stableRoleDoesNotDependOnTitleOrCards() {
        val source = HomeShelf("Lançamentos", listOf(release), catalogRole = CatalogShelfRole.HOME_RELEASES)
        val translated = source.copy(title = "New releases", items = emptyList())
        assertEquals("home/releases", translated.catalogRole?.moduleId)
        assertTrue(translated.matchesCatalogRole(CatalogShelfRole.HOME_RELEASES, "Lançamentos"))
        assertEquals(CatalogShelfRole.values().size, CatalogShelfRole.values().map { it.moduleId }.distinct().size)
    }

    @Test fun explicitDifferentRoleCannotMasqueradeAsReleases() {
        val misleading = HomeShelf("Lançamentos", listOf(release), catalogRole = CatalogShelfRole.HOME_DISCOVERY)
        val actual = HomeShelf("Recent releases", listOf(release, local), moreBrowseId = "collection:releases",
            catalogRole = CatalogShelfRole.HOME_RELEASES)
        val projected = musicBrainzHomeEditorialShelves(listOf(misleading, actual), "Lançamentos")
        assertEquals(listOf(actual.copy(items = listOf(release))), projected)
        assertEquals("collection:releases", projected.single().moreBrowseId)
    }

    @Test fun unmigratedShelvesKeepLegacyCompatibility() {
        val legacy = HomeShelf("Lançamentos", listOf(release))
        assertEquals(listOf(legacy), musicBrainzHomeEditorialShelves(listOf(legacy), "Lançamentos"))
        assertFalse(legacy.copy(title = "Álbuns").matchesCatalogRole(CatalogShelfRole.HOME_RELEASES, "Lançamentos"))
    }

    @Test fun semanticIdentityDoesNotChangeProviderAuthority() {
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val shelf = HomeShelf("Lançamentos recentes", listOf(release), catalogRole = CatalogShelfRole.HOME_RELEASES)
        val states = mapOf(mb to UiState.Loading, ams to UiState.Success(listOf(shelf)))
        val pending = selectCatalogEditorial(listOf(mb, ams), states)
        assertEquals(mb, pending.provider)
        assertEquals(UiState.Loading, pending.state)
        val revoked = selectCatalogEditorial(listOf(mb), mapOf(mb to UiState.Success(emptyList()), ams to UiState.Success(listOf(shelf))))
        assertEquals(null, revoked.provider)
        assertEquals(UiState.Success(emptyList<HomeShelf>()), revoked.state)
    }
}
