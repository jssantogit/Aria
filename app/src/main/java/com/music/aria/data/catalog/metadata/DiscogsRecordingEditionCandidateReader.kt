package com.music.aria.data.catalog.metadata

import com.music.aria.data.catalog.metadata.discogs.DiscogsKind
import com.music.aria.data.catalog.metadata.discogs.DiscogsRecord
import kotlinx.coroutines.CancellationException
import java.text.Normalizer
import java.util.Locale

/** Only candidate discovery. Direct edition URL and positional track proof
 * are checked by the consumer, never inferred from a barcode or title. */
internal class DiscogsRecordingEditionCandidateReader(
    private val search: MusicBrainzCatalogSearch = MusicBrainzCatalogSearch(),
    private val graph: MusicBrainzCatalogGraph = MusicBrainzCatalogGraph(),
) {
    private fun normalize(value: String) = Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
        .replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

    suspend fun read(release: DiscogsRecord): List<MusicBrainzCatalogReleaseDetail>? {
        if (release.link.kind != DiscogsKind.RELEASE || release.unofficial ||
            release.link.id <= 0 || release.tracklist.size !in 1..24) return null
        val title = release.title.trim()
        val artist = release.artistNames.singleOrNull()?.trim() ?: return null
        if (title.length !in 2..100 || artist.length !in 1..100 ||
            title.any(Char::isISOControl) || artist.any(Char::isISOControl)) return null
        val barcodes = release.barcodes.map { it.filterNot(Char::isWhitespace) }.distinct()
        val barcode = barcodes.singleOrNull()?.takeIf { it.matches(Regex("[0-9]{8,14}")) }
        return try {
            val result = if (barcode != null)
                search.searchReleasesByBarcode(barcode, limit = 12, identityOnly = true)
            else search.searchOfficialReleasesForTitleArtist(
                title, artist, limit = 12, identityOnly = true,
            )
            val page = (result as? MusicBrainzCatalogSearchResult.Success)?.page ?: return null
            // Do not certify uniqueness on partial results, filtered rows or
            // a large release cluster. Bound each probe to at most 4 graphs.
            if (page.offset != 0 || page.total !in 1..12 ||
                page.consumedCount != page.total || page.items.size != page.total ||
                page.items.map { it.musicBrainzId }.distinct().size != page.items.size) return null
            val hits = page.items.filter {
                normalize(it.title) == normalize(title) &&
                    normalize(it.artistDisplay.orEmpty()) == normalize(artist) &&
                    isCuratedMusicBrainzRelease(it)
            }
            if (hits.size !in 1..4 || hits.any { it.artistCreditMbids.isNullOrEmpty() }) return null
            val editions = mutableListOf<MusicBrainzCatalogReleaseDetail>()
            for (hit in hits) {
                val detail = (graph.lookupRelease(hit.musicBrainzId, identityOnly = true)
                    as? MusicBrainzCatalogGraphResult.Success)?.value ?: return null
                if (detail.musicBrainzId != hit.musicBrainzId) return null
                editions += detail
            }
            editions
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
    }
}
