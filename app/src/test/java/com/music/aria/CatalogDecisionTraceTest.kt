package com.music.aria

import com.music.aria.data.model.*
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.*
import org.junit.Assert.*
import org.junit.Test

class CatalogDecisionTraceTest {
    @Test fun duplicateDecisionAndFinalCardUseSameAnonymousReference() {
        val rows = mutableListOf<Map<String, String>>()
        val prior = CatalogDecisionTrace.sink
        CatalogDecisionTrace.sink = object : CatalogDecisionTrace.Sink {
            override fun enabled() = true
            override fun detailEnabled() = true
            override fun record(fields: Map<String, String>) { rows += fields }
        }
        try {
            val card = ShelfItem("private-title", "private-credit", "https://example.invalid/cover", null, "catalog:RELEASE_GROUP:fixture")
            val shelf = HomeShelf("fixture", listOf(card, card), catalogRole = CatalogShelfRole.GENRE_RELEASES)
            val output = composeCatalogEditorialModules(BuiltInProviderKeys.MUSICBRAINZ, CatalogEditorialSurface.GENRE, listOf(shelf))
            assertEquals(1, output.single().items.size)
            val dropped = rows.single { it["reason"] == "duplicate_route" }
            val kept = rows.single { it["stage"] == "composition_output_module" }
            assertNotNull(dropped["cardRef"])
            assertEquals(dropped["cardRef"], kept["cardRefs"])
            assertEquals("1", kept["cardCount"])
            assertEquals("0", kept["cardRefsOmitted"])
            assertEquals(CatalogDecisionTrace.scopeRef(card.thumbnailUrl!!), dropped["imageRef"])
            assertEquals("1", kept["artworkDeclared"])
            assertFalse(rows.toString().contains("private-title"))
            assertFalse(rows.toString().contains("example.invalid"))
            assertFalse(rows.toString().contains("catalog:RELEASE_GROUP:fixture"))
        } finally { CatalogDecisionTrace.sink = prior }
    }

    @Test fun verbosePlaylistCandidateReferenceIsOpaqueAndCorrelatable() {
        val rows = mutableListOf<Map<String, String>>()
        val prior = CatalogDecisionTrace.sink
        val candidate = "pl.018ddac105ed408187a8f1297570a08d"
        CatalogDecisionTrace.sink = object : CatalogDecisionTrace.Sink {
            override fun enabled() = true
            override fun detailEnabled() = true
            override fun record(fields: Map<String, String>) { rows += fields }
        }
        try {
            val flow = requireNotNull(CatalogDecisionTrace.begin(
                BuiltInProviderKeys.APPLE_MUSIC_WEB, CatalogEditorialSurface.GENRE,
                "style_acquisition", "death metal",
            ))
            flow.event("playlist_detail", "admitted", candidate = candidate)
            val event = rows.single()
            assertEquals(CatalogDecisionTrace.scopeRef(candidate), event["candidateRef"])
            assertFalse(rows.toString().contains(candidate))
        } finally {
            CatalogDecisionTrace.sink = prior
        }
    }
}
