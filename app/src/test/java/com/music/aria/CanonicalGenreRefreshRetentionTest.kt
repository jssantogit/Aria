package com.music.aria

import com.music.aria.ui.*
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import org.junit.Assert.*
import org.junit.Test

class CanonicalGenreRefreshRetentionTest {
    private fun row(id: String) = CanonicalCatalogSearchRow(id, CanonicalSearchKind.RELEASE_GROUP, id, "credit")
    private val previous = CanonicalGenrePageSnapshot("jazz", 120, listOf(row("a"), row("b"), row("c")))
    @Test fun unchangedFirstPageKeepsExistingTraversal() {
        val fresh = CanonicalGenrePageSnapshot("jazz", 60, listOf(row("a"), row("b")))
        val result = reconcileCanonicalGenreRefreshPaging(previous, fresh)
        assertEquals(120, result.nextOffset)
        assertEquals(previous.rows, result.rows)
    }
    @Test fun changedFirstPageRestartsCursorWithoutDiscardingVerifiedRows() {
        val fresh = CanonicalGenrePageSnapshot("jazz", 60, listOf(row("d"), row("a")))
        val result = reconcileCanonicalGenreRefreshPaging(previous, fresh)
        assertEquals(60, result.nextOffset)
        assertEquals(listOf("d", "a", "b", "c"), result.rows.map { it.musicBrainzId })
    }
    @Test fun failureKeepsRowsAndCursorButOtherGenreNeverInheritsThem() {
        val failed = CanonicalGenrePageSnapshot("jazz", 0, failed = true)
        assertEquals(previous.copy(failed = true), reconcileCanonicalGenreRefreshPaging(previous, failed))
        val other = CanonicalGenrePageSnapshot("metal", 60, listOf(row("z")))
        assertEquals(other, reconcileCanonicalGenreRefreshPaging(previous, other))
    }
}
