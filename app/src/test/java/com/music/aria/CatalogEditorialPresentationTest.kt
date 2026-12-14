package com.music.aria

import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.ProviderKey
import com.music.aria.ui.compositeEditorialReadState
import com.music.aria.ui.musicBrainzHomeEditorialShelves
import com.music.aria.ui.personalHomeShelves
import com.music.aria.ui.selectCatalogEditorial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogEditorialPresentationTest {
    private val mb = ProviderKey("musicbrainz")
    private val apple = ProviderKey("itunes")
    private val discogs = ProviderKey("discogs")
    private fun shelf(id: String): List<HomeShelf> =
        listOf(HomeShelf("Releases", listOf(ShelfItem(
            title = "Album", subtitle = "Artist", thumbnailUrl = null,
            videoId = null, browseId = id,
        ))))

    @Test fun unstartedCompositeSourceIsNotAnInfiniteLoadingFallback() {
        val notScheduled = compositeEditorialReadState(UiState.Loading, false)
        assertTrue(notScheduled is UiState.Success)
        assertTrue((notScheduled as UiState.Success).data.isEmpty())
        assertEquals(UiState.Loading, compositeEditorialReadState(UiState.Loading, true))
    }

    @Test fun alreadyVerifiedCompositeResultMayRemainARealSecondaryFallback() {
        val apple = UiState.Success(shelf("itunes:br:album:100"))
        assertEquals(apple, compositeEditorialReadState(apple, false))
        assertTrue(compositeEditorialReadState(
            UiState.Error("missing prerequisite"), false,
        ) is UiState.Success)
    }

    @Test fun revokingCompositeEvidenceHidesPreviouslyVerifiedCardsImmediately() {
        val previouslyVerified = UiState.Success(shelf("itunes:br:album:100"))
        val withheld = compositeEditorialReadState(
            previouslyVerified, requestCanStart = false, evidenceAuthorized = false,
        )
        assertTrue(withheld is UiState.Success)
        assertTrue((withheld as UiState.Success).data.isEmpty())
    }

    @Test fun editorialFallbackWaitsForPrimaryToSettleAndRespectsEmptyOrError() {
        assertFalse(com.music.aria.ui.editorialPrimaryMiss<String>(null))
        assertFalse(com.music.aria.ui.editorialPrimaryMiss<String>(UiState.Loading))
        assertFalse(com.music.aria.ui.editorialPrimaryMiss(
            UiState.Success(listOf("itunes:br:album:1")),
        ))
        assertTrue(com.music.aria.ui.editorialPrimaryMiss(
            UiState.Success(emptyList<String>()),
        ))
        assertTrue(com.music.aria.ui.editorialPrimaryMiss<String>(
            UiState.Error("network unavailable"),
        ))
    }

    @Test fun priorityChoosesProviderNativeCardsAndRespectsReorder() {
        val states = mapOf<ProviderKey, UiState<List<HomeShelf>>>(
            mb to UiState.Success(shelf("catalog:RELEASE_GROUP:123")),
            apple to UiState.Success(shelf("itunes:br:album:456")),
        )
        assertEquals(mb, selectCatalogEditorial(listOf(mb, apple), states).provider)
        assertEquals("catalog:RELEASE_GROUP:123",
            (selectCatalogEditorial(listOf(mb, apple), states).state as UiState.Success)
                .data.single().items.single().browseId)
        assertEquals(apple, selectCatalogEditorial(listOf(apple, mb), states).provider)
    }

    @Test fun loadingPrimaryCannotLeakPreviouslyCachedSecondary() {
        val selected = selectCatalogEditorial(listOf(mb, apple), mapOf(
            mb to UiState.Loading, apple to UiState.Success(shelf("itunes:br:album:5")),
        ))
        assertEquals(mb, selected.provider)
        assertTrue(selected.state == UiState.Loading)
    }

    @Test fun emptyResultAllowsOnlyAuthorizedOrderedSibling() {
        val states = mapOf<ProviderKey, UiState<List<HomeShelf>>>(
            mb to UiState.Success(emptyList()),
            apple to UiState.Success(shelf("itunes:br:album:5")),
        )
        assertEquals(apple, selectCatalogEditorial(listOf(mb, apple), states).provider)
        assertNull(selectCatalogEditorial(emptyList(), states).provider)
        assertTrue((selectCatalogEditorial(emptyList(), states).state as UiState.Success)
            .data.isEmpty())
    }

    @Test fun personalAndCatalogEditorialStayPartitioned() {
        val mixed = listOf(HomeShelf("Recent", listOf(
            ShelfItem("Local", "Artist", null, null, "local:pick:a"),
            ShelfItem("MB", "Artist", null, null, "catalog:RELEASE_GROUP:b"),
            ShelfItem("Apple", "Artist", null, null, "itunes:br:album:3"),
        )))
        assertEquals(listOf("local:pick:a"),
            personalHomeShelves(mixed).flatMap { it.items }.map { it.browseId })
        val releases = listOf(HomeShelf("Releases", listOf(
            ShelfItem("MB", "Artist", null, null, "catalog:RELEASE_GROUP:b"),
            ShelfItem("Apple", "Artist", null, null, "itunes:br:album:3"),
        )))
        assertEquals(listOf("catalog:RELEASE_GROUP:b"),
            musicBrainzHomeEditorialShelves(releases, "Releases")
                .flatMap { it.items }.map { it.browseId })
    }
    @Test fun personalProjectionCannotClaimAnEditorialModuleRole() {
        val mixed = HomeShelf("Releases", listOf(
            ShelfItem("Local", "", null, null, "local:a"),
            ShelfItem("Catalog", "", null, null, "catalog:RELEASE_GROUP:b"),
        ), catalogRole = CatalogShelfRole.HOME_RELEASES)
        assertNull(personalHomeShelves(listOf(mixed)).single().catalogRole)
        assertEquals(CatalogShelfRole.HOME_RELEASES,
            musicBrainzHomeEditorialShelves(listOf(mixed), "Releases").single().catalogRole)
    }

    @Test fun discogsAloneSuppliesOwnReleaseIdsWithoutOtherProviderFallback() {
        val source = UiState.Success(shelf("discogs:release:1579"))
        val one = selectCatalogEditorial(listOf(discogs), mapOf(discogs to source))
        assertEquals(discogs, one.provider)
        assertEquals(source, one.state)
        val afterMiss = selectCatalogEditorial(listOf(mb, discogs), mapOf(
            mb to UiState.Success(emptyList()),
            discogs to source,
        ))
        assertEquals(discogs, afterMiss.provider)
        val stillLoading = selectCatalogEditorial(listOf(mb, discogs), mapOf(
            mb to UiState.Loading,
            discogs to source,
        ))
        assertEquals(mb, stillLoading.provider)
        assertEquals(UiState.Loading, stillLoading.state)
    }

}
