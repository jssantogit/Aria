package com.music.aria.ui

import com.music.aria.data.catalog.metadata.LastFmGenreTrackHint
import com.music.aria.data.catalog.metadata.lastFmGenreTrackHintRank
import com.music.aria.data.providers.ProviderKey

/** Identity is projected exclusively from an already admitted native proof. */
internal data class GenreDiscoveryIdentity(
    val recordingMbid: String,
    val title: String,
    val artist: String,
)

/** Scope uses the actual route, not the display label of a possibly homonymous genre. */
internal data class LastFmGenreDiscoverySnapshot<T>(
    val route: String,
    val label: String,
    val provider: ProviderKey,
    val requested: List<T>,
    val hints: List<LastFmGenreTrackHint>,
    val isCurrent: () -> Boolean = { true },
)

/**
 * A separate discovery selection, not a popularity ranking. Intersect the
 * originally requested proofs with current provider membership and never
 * manufacture a card from a Last.fm row. Preserve the native proof itself.
 */
internal fun <T> currentLastFmGenreDiscovery(
    route: String,
    label: String,
    provider: ProviderKey,
    snapshot: LastFmGenreDiscoverySnapshot<T>?,
    current: List<T>,
    authorized: Boolean,
    identity: (T) -> GenreDiscoveryIdentity,
): List<T> {
    val trace = CatalogDecisionTrace.begin(provider, CatalogEditorialSurface.GENRE, "lastfm_selection", route)
    if (!authorized || snapshot == null || snapshot.route != route ||
        snapshot.label != label || snapshot.provider != provider || !snapshot.isCurrent()) {
        trace?.event("community_selection", "not_authorized_or_stale")
        return emptyList()
    }
    val validHints = snapshot.hints.groupBy { it.rank }.values
        .mapNotNull { it.singleOrNull() }
        .filter { hint -> snapshot.hints.count { it.recordingMbid == hint.recordingMbid } == 1 }
    // Conflicting credits in either complete batch must not become valid
    // just because the contradictory row disappeared from the intersection.
    fun unambiguous(rows: List<T>): List<T> = rows.groupBy { identity(it).recordingMbid }
        .values.filter { proofs -> proofs.map(identity).distinct().size == 1 }.flatten()
    val live = unambiguous(current).toSet()
    val requested = unambiguous(snapshot.requested).distinct().filter { it in live }
    val selected = requested
        .groupBy { identity(it).recordingMbid }.values
        .mapNotNull { proofs ->
            val key = proofs.map(identity).distinct().singleOrNull() ?: return@mapNotNull null
            if (!key.recordingMbid.matches(Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) ||
                key.title.isBlank() || key.artist.isBlank()) return@mapNotNull null
            val rank = lastFmGenreTrackHintRank(validHints, key.recordingMbid, key.title, key.artist)
                ?: return@mapNotNull null
            rank to proofs.first()
        }.sortedBy { it.first }.take(24).map { it.second }
    val output = selected.takeIf { snapshot.isCurrent() }.orEmpty()
    trace?.event("community_selection", "projected", snapshot.requested.size, output.size,
        counts = mapOf("count_liveProofs" to live.size, "count_intersected" to requested.size,
            "count_hints" to snapshot.hints.size, "count_validHints" to validHints.size))
    return output
}
