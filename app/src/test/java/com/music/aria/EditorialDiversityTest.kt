package com.music.aria.ui

import org.junit.Assert.*
import org.junit.Test

class EditorialDiversityTest {
    private data class Candidate(val id: Int, val credit: String?)

    @Test fun boundedDiscoveryPrefersDistinctCreditsButKeepsTheLeader() {
        val rows = (1..9).map { Candidate(it, "A") } +
            listOf(Candidate(10, "B"), Candidate(11, "C"), Candidate(12, "D"), Candidate(13, "E"))
        val selected = editorialDiversePrefix(rows, 4) { it.credit }
        assertEquals(listOf(1, 10, 11, 12), selected.map { it.id })
        assertEquals(4, selected.map { it.credit }.distinct().size)
        assertEquals(selected, editorialDiversePrefix(rows, 4) { it.credit })
    }

    @Test fun sparseOrMissingCreditsDoNotReduceCoverageOrInventDiversity() {
        val rows = listOf(Candidate(1, null), Candidate(2, null), Candidate(3, "A"), Candidate(4, "A"))
        val selected = editorialDiversePrefix(rows, 4) { it.credit }
        assertEquals(rows.toSet(), selected.toSet())
        assertEquals(1, selected.first().id)
        assertEquals(emptyList<Candidate>(), editorialDiversePrefix(rows, 0) { it.credit })
        assertEquals(listOf(rows.first()), editorialDiversePrefix(rows, 1) { it.credit })
    }

    @Test fun diversityDoesNotReachBeyondTheRankWindow() {
        val rows = (1..12).map { Candidate(it, "A") } + Candidate(13, "B")
        assertEquals(listOf(1, 2), editorialDiversePrefix(rows, 2) { it.credit }.map { it.id })
        assertEquals("the artist", editorialCreditKey("  THE   Artist "))
        assertNull(editorialCreditKey(" "))
    }
}
