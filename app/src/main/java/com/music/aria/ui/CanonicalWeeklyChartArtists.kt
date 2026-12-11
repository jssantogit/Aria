package com.music.aria.ui

import com.music.aria.data.catalog.metadata.ListenBrainzSitewideRecording
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import java.util.Locale

/**
 * People who have an exact Artist MBID credited on the ListenBrainz sitewide
 * WEEK chart. This is not an artist growth metric, or an official artist rank.
 * The only ordering is the first appearance in the measured recording chart.
 */
internal fun canonicalWeeklyChartArtistsShelf(
    rows: List<CanonicalCatalogSearchRow>,
    rankings: List<ListenBrainzSitewideRecording>,
    heading: String = "Artistas nas paradas",
    limit: Int = 16,
    weekly: Boolean = true,
): HomeShelf? {
    if (limit !in 1..30 || heading.isBlank()) return null
    val firstAppearance = linkedMapOf<String, Int>()
    rankings.asSequence().filter { it.listenCount > 0 }
        .sortedWith(compareByDescending<ListenBrainzSitewideRecording> { it.listenCount }
            .thenBy { it.recordingMbid })
        .distinctBy { it.recordingMbid }
        .forEachIndexed { index, row ->
            row.artistMbids.forEach { artist ->
                firstAppearance.putIfAbsent(artist.lowercase(Locale.ROOT), index)
            }
        }
    if (firstAppearance.isEmpty()) return null
    val cards = rows.asSequence()
        .filter { it.kind == CanonicalSearchKind.ARTIST && it.title.isNotBlank() }
        .filter { it.musicBrainzId.lowercase(Locale.ROOT) in firstAppearance }
        .distinctBy { it.musicBrainzId.lowercase(Locale.ROOT) }
        .sortedWith(compareBy<CanonicalCatalogSearchRow> {
            firstAppearance[it.musicBrainzId.lowercase(Locale.ROOT)] ?: Int.MAX_VALUE
        }.thenBy { it.musicBrainzId })
        .take(limit)
        .map { row ->
            ShelfItem(
                row.title, if (weekly) "Na parada semanal · ListenBrainz"
                    else "Na parada de todos os tempos · ListenBrainz", row.artworkUri, null,
                canonicalNativeBrowseId(row),
            )
        }.toList()
    return cards.takeIf { it.isNotEmpty() }?.let { HomeShelf(heading, it) }
}

/** Weekly artist cards must resolve as artists, not through the general
 * editorial recording/release resolver (which deliberately excludes artists). */
internal fun canonicalWeeklyChartArtistForCard(
    rows: List<CanonicalCatalogSearchRow>,
    rankings: List<ListenBrainzSitewideRecording>,
    browseId: String?,
): CanonicalCatalogSearchRow? {
    if (browseId.isNullOrBlank()) return null
    if (canonicalWeeklyChartArtistsShelf(rows, rankings)?.items?.none {
            it.browseId == browseId
        } != false) return null
    return rows.firstOrNull {
        it.kind == CanonicalSearchKind.ARTIST && it.title.isNotBlank() &&
            canonicalNativeBrowseId(it) == browseId
    }
}

/** Independent weekly chart takes precedence; recording credits remain an honest fallback. */
internal fun canonicalHomeChartArtistsShelf(
    state: CanonicalSitewideDiscoveryState, cachedRows: List<CanonicalCatalogSearchRow>, nowMs: Long,
): HomeShelf? {
    val direct=state.independentArtists?.takeIf { it.isFresh(nowMs) }
    if (direct != null) {
        val verified=state.independentArtistRows.associateBy { it.musicBrainzId }
        val cards=direct.artists.mapNotNull { rank ->
            val row=verified[rank.artistMbid]?.takeIf { it.kind==CanonicalSearchKind.ARTIST } ?: return@mapNotNull null
            ShelfItem(row.title,"Na parada semanal · ListenBrainz",row.artworkUri,null,canonicalNativeBrowseId(row))
        }.take(12)
        if (cards.isNotEmpty()) return HomeShelf("Artistas nas paradas",cards)
    }
    if (!canonicalSitewideDiscoveryIsFresh(state,nowMs)) return null
    return canonicalWeeklyChartArtistsShelf(cachedRows+state.verifiedArtistRows,state.recordings,
        weekly=state.range==com.music.aria.data.catalog.metadata.ListenBrainzSitewideRange.WEEK)
}
