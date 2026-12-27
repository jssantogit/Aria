package com.music.aria.data.catalog.provider.spotify

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

// Shape samples reduced from SpotifyScraper 9cbf05a tests/fixtures; see third_party/SpotifyScraper/LICENSE.
// Names, artwork URLs and IDs replaced; arrays trimmed. No real account or network.
class SpotifyDiscoveryFixtureTest {
    private val samples by lazy {
        val text = requireNotNull(javaClass.getResourceAsStream("/spotify-discovery/metadata.json"))
            .bufferedReader().use { it.readText() }
        Json.parseToJsonElement(text).jsonObject
    }
    private fun parse(op: Operation): Page {
        val parts = samples.getValue(op.name).jsonObject
        val q = Query(op,parts.getValue("value").jsonPrimitive.content)
        return decode(q,parts.getValue("response").jsonObject)
    }
    @Test fun everyOperationHasARealShape() {
        assertEquals(Operation.entries.map { it.name }.toSet(),samples.keys)
        for (op in Operation.entries) {
            val page = parse(op)
            assertTrue(op.name,page.subject != null || page.groups.isNotEmpty() || page.notes.isNotEmpty())
            println("SPOTIFY_CONTRACT $op sections=${page.groups.keys} accepted=${page.groups.values.sumOf { it.size }} rejected=${page.rejected}")
        }
    }
    @Test fun artistUsesNestedRelationshipsWithoutDuplicateCards() {
        val p = parse(Operation.ARTIST)
        val all = p.groups.values.flatten()
        assertEquals(all.size,all.distinctBy { it.key }.size)
        for (section in listOf(Section.PICK,Section.TOP,Section.RELATED,Section.EVENTS,Section.CURATED,
            Section.APPEARS,Section.COMPILATIONS,Section.FEATURING,Section.DISCOVERED)) {
            assertTrue(section.name,p.groups[section].orEmpty().isNotEmpty())
        }
        assertEquals("2026-04-10",p.groups.getValue(Section.PICK).single().date)
        assertTrue(p.notes.isNotEmpty())
        assertTrue(p.subject!!.listeners!! > 0)
    }
    @Test fun allSearchKindsAndTypedRelations() {
        assertEquals(6,parse(Operation.SEARCH).groups.size)
        assertTrue(parse(Operation.ALBUM).groups.containsKey(Section.MORE_ALBUMS))
        assertEquals(3,parse(Operation.PLAYLIST).groups.getValue(Section.MEMBERS).size)
        assertEquals(3,parse(Operation.COLORS).notes.size)
        assertTrue(parse(Operation.TRACK).groups.containsKey(Section.ARTISTS))
        assertTrue(parse(Operation.CREDITS).notes.isNotEmpty())
        assertTrue(parse(Operation.EPISODE).groups.containsKey(Section.SHOWS))
    }
}
