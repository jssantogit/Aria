package com.music.aria.ui

import com.music.aria.data.catalog.metadata.MusicBrainzCatalogPage
import com.music.aria.data.catalog.metadata.NativeGenreObservation

/** A bounded read is not the same as a completed directory. Preserve raw
 * observations (including conflicts) until the terminal server cursor.
 * A changed server count requires a fresh traversal rather than mixing offsets.
 */
internal data class MusicBrainzGenreCheckpoint(
    val rows: List<NativeGenreObservation> = emptyList(),
    val nextOffset: Int? = 0,
    val total: Int? = null,
) {
    val complete: Boolean get() = nextOffset == null

    fun accept(page: MusicBrainzCatalogPage<NativeGenreObservation>): MusicBrainzGenreCheckpoint? {
        val expected = nextOffset ?: return null
        if (page.offset != expected || page.total < expected ||
            (total != null && total != page.total) ||
            page.consumedCount !in 0..100 || page.consumedCount > page.total - expected ||
            page.items.size > page.consumedCount ||
            (page.consumedCount == 0 && expected < page.total)) return null
        val next = page.nextOffset
        if (next != null && next <= expected) return null
        return MusicBrainzGenreCheckpoint(rows + page.items, next, page.total)
    }
}
