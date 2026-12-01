package com.music.aria.ui

import com.music.aria.data.catalog.metadata.ListenBrainzPopularityEvidence
import com.music.aria.data.catalog.metadata.publicListenBrainzRecordingRanking
import com.music.aria.data.providers.ProviderKey

/** Ranking evidence is separate from both the native destination and playback. */
internal data class NativeGenreRankedRecording(
    val recording: NativeGenreRecordingEvidence,
    val popularity: ListenBrainzPopularityEvidence.Known,
)

/** One measured request, scoped to its exact route. Publication always uses
 * freshly admitted evidence rather than trusting the captured batch alone. */
internal data class NativeGenrePopularitySnapshot(
    val tag: String,
    val requested: List<NativeGenreRecordingEvidence>,
    val observations: List<ListenBrainzPopularityEvidence>,
)

internal fun currentNativeItunesGenreRanking(
    tag: String,
    snapshot: NativeGenrePopularitySnapshot?,
    current: List<NativeGenreRecordingEvidence>,
    authorized: Boolean,
): List<NativeGenreRankedRecording> =
    if (!authorized || snapshot?.tag != tag) emptyList()
    else rankNativeGenreRecordings(snapshot.requested, current,
        com.music.aria.data.providers.BuiltInProviderKeys.ITUNES, snapshot.observations)

/**
 * Rank only the exact batch previously admitted from the selected editorial
 * provider. Recheck current membership against that batch before publication.
 * Never turn an MBID into the native destination or substitute a newly
 * discovered candidate for a recording that was actually measured.
 */
internal fun rankNativeGenreRecordings(
    requested: List<NativeGenreRecordingEvidence>,
    current: List<NativeGenreRecordingEvidence>,
    provider: ProviderKey,
    observations: List<ListenBrainzPopularityEvidence>,
    limit: Int = 24,
): List<NativeGenreRankedRecording> {
    require(limit in 1..24)
    val admitted = setOf(provider)
    val requestedIds = nativeGenrePopularityRows(requested, admitted)
        .map { it.musicBrainzId }.toSet()
    val currentIds = nativeGenrePopularityRows(current, admitted)
        .map { it.musicBrainzId }.toSet()
    val candidates = requested.filter { it.provider == provider && it.recordingMbid in requestedIds }
        .groupBy { it.nativeTrackId }.values.mapNotNull { it.distinct().singleOrNull() }
    val currentByTrack = current.filter { it.provider == provider }
        .groupBy { it.nativeTrackId }.mapValues { (_, rows) -> rows.distinct().singleOrNull() }
    val stillVerified = candidates.filter {
        it.recordingMbid in currentIds && currentByTrack[it.nativeTrackId] == it
    }.groupBy { it.recordingMbid }
    // A repeated or contradictory metric is not independent confirmation.
    val measured = observations.groupBy {
        when (it) {
            is ListenBrainzPopularityEvidence.Known -> it.recordingMbid
            is ListenBrainzPopularityEvidence.Unknown -> it.recordingMbid
        }
    }.values.mapNotNull { it.singleOrNull() }
        .filterIsInstance<ListenBrainzPopularityEvidence.Known>()
        .filter { it.recordingMbid in requestedIds && it.listeners > 0 &&
            it.listens >= it.listeners }
    return publicListenBrainzRecordingRanking(measured).mapNotNull { metric ->
        // Preserve the original native candidate order among verified editions.
        stillVerified[metric.recordingMbid]?.firstOrNull()?.let {
            NativeGenreRankedRecording(it, metric)
        }
    }.take(limit)
}
