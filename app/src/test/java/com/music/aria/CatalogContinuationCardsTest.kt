package com.music.aria.ui

import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogContinuationCardsTest {
    private fun card(id: String?, title: String = "Title") =
        ShelfItem(title = title, subtitle = "", thumbnailUrl = null, videoId = null, browseId = id)

    @Test fun preservesSourceIdentityAndOrderWithoutInventingIds() {
        val old = listOf(HomeShelf("Original", listOf(card("catalog:RELEASE_GROUP:1"))))
        val discogs = card("discogs:release:1")
        val mb = card("catalog:RELEASE_GROUP:2")
        val result = catalogContinuationCards(old, sequenceOf(
            card(null), card("catalog:RELEASE_GROUP:1", "Updated"), discogs,
            mb, discogs.copy(title = "Duplicate"),
        ))
        assertEquals(listOf(discogs, mb), result)
        assertEquals("Title", old.single().items.single().title)
    }
}
