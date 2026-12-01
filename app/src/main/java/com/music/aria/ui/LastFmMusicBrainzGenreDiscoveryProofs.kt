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


/** The initial read may publish only over an empty or older generation.
 * A delayed response must never replace a newer or already published session. */
internal fun musicBrainzInitialDiscoveryCanReplace(
    incomingGeneration: Long,
    publishedGeneration: Long?,
): Boolean = incomingGeneration >= 0L &&
    (publishedGeneration == null || publishedGeneration < incomingGeneration)

/** Editorial membership itself expires; renewing a community cache must not
 * silently extend an old MusicBrainz membership proof indefinitely. */
internal fun musicBrainzGenreProofFresh(observedAt: Long, now: Long): Boolean =
    observedAt >= 0L && now >= observedAt && now - observedAt < 6L * 60 * 60 * 1000
/** Throttle retries only while the exact authorization lease remains current.
 * Revocation/regrant or a new route must be allowed to start a fresh read. */
internal fun musicBrainzGenreRefreshThrottled(
    route: String,
    label: String,
    previousRoute: String?,
    previousLabel: String?,
    generation: Long,
    previousGeneration: Long,
    now: Long,
    previousAttempt: Long,
    previousLeaseCurrent: Boolean,
): Boolean = previousLeaseCurrent && route == previousRoute && label == previousLabel &&
    generation == previousGeneration && now - previousAttempt in 0L until 15L * 60 * 1000

