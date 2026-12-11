package com.music.aria

import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.CatalogDecisionTrace
import com.music.aria.ui.CatalogEditorialSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class CatalogFlowCorrelationTest {
    @Test fun childFlowSurvivesDispatcherSwitchAndRestoresParent() = runBlocking {
        val previous = CatalogDecisionTrace.sink
        val events = mutableListOf<Map<String, String>>()
        CatalogDecisionTrace.sink = object : CatalogDecisionTrace.Sink {
            override fun enabled() = true
            override fun record(fields: Map<String, String>) { events += fields }
        }
        try {
            val parent = requireNotNull(CatalogDecisionTrace.begin(BuiltInProviderKeys.MUSICBRAINZ,
                CatalogEditorialSurface.GENRE, "parent", "indie pop"))
            CatalogDecisionTrace.within(parent) {
                withContext(Dispatchers.Default) {
                    val child = requireNotNull(CatalogDecisionTrace.begin(BuiltInProviderKeys.MUSICBRAINZ,
                        CatalogEditorialSurface.GENRE, "child"))
                    CatalogDecisionTrace.within(child) {
                        CatalogDecisionTrace.observeCurrent("source", "accepted", mapOf("inputCount" to "3"))
                    }
                    assertEquals(parent.id, CatalogDecisionTrace.currentFields()["catalogFlow"])
                }
            }
            val event = events.single()
            assertEquals(parent.id, event["parentCatalogFlow"])
            assertEquals(parent.scope, event["genreRef"])
            assertNotEquals(parent.id, event["catalogFlow"])
            assertTrue(CatalogDecisionTrace.currentFields().isEmpty())
        } finally { CatalogDecisionTrace.sink = previous }
    }
}
