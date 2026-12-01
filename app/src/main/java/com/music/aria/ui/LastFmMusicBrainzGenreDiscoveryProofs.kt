package com.music.aria.ui

import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind

/** Only recordings from the exact MusicBrainz editorial tag query qualify.
 * Keep the canonical row and never interpret a release-group MBID as a recording. */
internal fun admittedMusicBrainzGenreDiscoveryProofs(
    rows: List<CanonicalCatalogSearchRow>,
): List<CanonicalCatalogSearchRow> = rows.filter { it.kind == CanonicalSearchKind.RECORDING }
    .groupBy { it.musicBrainzId }.values.mapNotNull { it.distinct().singleOrNull() }
    .filter {
        it.musicBrainzId.matches(Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) &&
            it.title.isNotBlank() && !it.subtitle.isNullOrBlank()
    }

internal fun selectMusicBrainzGenreDiscovery(
    route: String,
    label: String,
    snapshot: LastFmGenreDiscoverySnapshot<CanonicalCatalogSearchRow>?,
    current: List<CanonicalCatalogSearchRow>,
    authorized: Boolean,
): List<CanonicalCatalogSearchRow> {
    val admitted = snapshot?.copy(requested = admittedMusicBrainzGenreDiscoveryProofs(snapshot.requested))
    return currentLastFmGenreDiscovery(route, label, BuiltInProviderKeys.MUSICBRAINZ, admitted,
        admittedMusicBrainzGenreDiscoveryProofs(current), authorized) {
        GenreDiscoveryIdentity(it.musicBrainzId, it.title, it.subtitle.orEmpty())
    }
}
