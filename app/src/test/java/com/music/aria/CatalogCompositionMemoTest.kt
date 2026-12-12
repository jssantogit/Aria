package com.music.aria

import com.music.aria.data.model.*
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.*
import org.junit.Assert.*
import org.junit.Test

class CatalogCompositionMemoTest {
    private fun shelf(art: String = "a") = HomeShelf("Fixture", listOf(
        ShelfItem("Title", "Credit", art, null, "catalog:RELEASE_GROUP:fixture")),
        catalogRole = CatalogShelfRole.GENRE_RELEASES)

    @Test fun exactMemoIncludesMetadataScopeAndCaptureEpoch() {
        val old = CatalogDecisionTrace.sink
        var epoch = 1L
        var calls = 0
        val memo = CatalogCompositionMemo()
        CatalogDecisionTrace.sink = object : CatalogDecisionTrace.Sink {
            override fun enabled() = true
            override fun detailEnabled() = true
            override fun captureEpoch() = epoch
            override fun record(fields: Map<String, String>) {}
        }
        try {
            fun run(scope: String, art: String): List<HomeShelf> {
                val input = listOf(shelf(art))
                return memo.compose(BuiltInProviderKeys.MUSICBRAINZ, CatalogEditorialSurface.GENRE,
                    scope, input, null) { calls++; input }
            }
            assertEquals(run("jazz", "a"), run("jazz", "a"))
            assertEquals(1, calls)
            assertEquals("b", run("jazz", "b").single().items.single().thumbnailUrl)
            assertEquals(2, calls)
            run("metal", "b")
            assertEquals(3, calls)
            epoch++
            run("jazz", "b")
            assertEquals(4, calls)
        } finally { CatalogDecisionTrace.sink = old }
    }

    @Test fun publicationRepeatsOnlyExactUnchangedModuleInSameCapture() {
        val history = CatalogPublicationDetailHistory()
        val epoch = CatalogDecisionTrace.ObservationEpoch(null, 1, true)
        assertTrue(history.repeatedModules(epoch, listOf(shelf())).isEmpty())
        assertEquals(setOf(0), history.repeatedModules(epoch, listOf(shelf(), shelf("b"))))
        assertEquals(setOf(1), history.repeatedModules(epoch, listOf(shelf("c"), shelf("b"))))
        assertTrue(history.repeatedModules(epoch.copy(epoch = 2), listOf(shelf("c"), shelf("b"))).isEmpty())
    }
}
