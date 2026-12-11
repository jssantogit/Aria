package com.music.aria.ui

import com.music.aria.data.catalog.metadata.ListenBrainzPopularityEvidence
import com.music.aria.data.catalog.metadata.publicListenBrainzRecordingRanking

/** No synthetic Discogs song ID. A recording is measured by MBID, while
 * its exact release/position remains the separate native navigation proof. */
internal data class DiscogsGenrePopularitySnapshot(
    val tag: String,
    val requested: List<DiscogsGenreRecordingProof>,
    val observations: List<ListenBrainzPopularityEvidence>,
)
internal data class DiscogsRankedRecording(
    val proof: DiscogsGenreRecordingProof,
    val metric: ListenBrainzPopularityEvidence.Known,
)

private fun admittedDiscogsRecordingProofs(proofs: List<DiscogsGenreRecordingProof>): List<DiscogsGenreRecordingProof> {
    val ambiguous = ambiguousGenreRouteRecordingIds(proofs,
        { it.releaseId to it.position }, { it.recordingMbid })
    val conflicting = proofs.groupBy { it.recordingMbid }.filterValues { claims ->
        claims.map { it.title to it.artist }.distinct().size > 1
    }.keys
    return proofs.groupBy { it.releaseId to it.position }.values
        .mapNotNull { it.distinct().singleOrNull() }
        .filter {
            it.releaseId in 1..999_999_999_999L &&
                discogsGenrePositionValid(it.position) &&
                it.recordingMbid.matches(Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) &&
                it.recordingMbid !in ambiguous && it.recordingMbid !in conflicting &&
                it.title.isNotBlank() && it.artist.isNotBlank()
        }
}

internal fun discogsGenrePopularityIds(proofs: List<DiscogsGenreRecordingProof>): List<String> =
    admittedDiscogsRecordingProofs(proofs).map { it.recordingMbid }.distinct().take(100)

internal fun currentDiscogsGenreRanking(
    tag: String,
    snapshot: DiscogsGenrePopularitySnapshot?,
    current: List<DiscogsGenreRecordingProof>,
    authorized: Boolean,
): List<DiscogsRankedRecording> {
    if (!authorized || snapshot?.tag != tag) return emptyList()
    val ids = discogsGenrePopularityIds(snapshot.requested).toSet()
    val valid = admittedDiscogsRecordingProofs(current).toSet()
    val rows = admittedDiscogsRecordingProofs(snapshot.requested)
        .filter { it in valid && it.recordingMbid in ids }.groupBy { it.recordingMbid }
    val metrics = snapshot.observations.groupBy {
        when (it) {
            is ListenBrainzPopularityEvidence.Known -> it.recordingMbid
            is ListenBrainzPopularityEvidence.Unknown -> it.recordingMbid
        }
    }.values.mapNotNull { it.singleOrNull() }.filterIsInstance<ListenBrainzPopularityEvidence.Known>()
        .filter { it.recordingMbid in ids && it.listeners > 0 && it.listens >= it.listeners }
    return publicListenBrainzRecordingRanking(metrics).mapNotNull { metric ->
        rows[metric.recordingMbid]?.firstOrNull()?.let { DiscogsRankedRecording(it, metric) }
    }.take(24)
}
