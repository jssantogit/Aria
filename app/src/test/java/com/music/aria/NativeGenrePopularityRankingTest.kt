package com.music.aria.ui

import com.music.aria.data.catalog.metadata.ListenBrainzPopularityEvidence
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class NativeGenrePopularityRankingTest {
    private val provider = BuiltInProviderKeys.ITUNES
    private val a = "11111111-1111-4111-8111-111111111111"
    private val b = "22222222-2222-4222-8222-222222222222"
    private val c = "33333333-3333-4333-8333-333333333333"
    private val first = NativeGenreRecordingEvidence(provider, "itunes:br:track:1", a, "A", "Artist")
    private val second = NativeGenreRecordingEvidence(provider, "itunes:br:track:2", b, "B", "Artist")
    private val rows = listOf(first, second)
    private val measured = listOf(
        ListenBrainzPopularityEvidence.Known(a, 100, 10),
        ListenBrainzPopularityEvidence.Known(b, 60, 50),
    )

    @Test fun ranksByListenersWithoutReplacingNativeIdentity() {
        val ranked = rankNativeGenreRecordings(rows, rows, provider, measured)
        assertEquals(listOf(second.nativeTrackId, first.nativeTrackId), ranked.map { it.recording.nativeTrackId })
        assertEquals(listOf(b, a), ranked.map { it.popularity.recordingMbid })
    }

    @Test fun removedChangedAndUnrequestedCandidatesCannotBePublished() {
        val newcomer = first.copy(nativeTrackId = "itunes:br:track:3", recordingMbid = c)
        val metrics = measured + ListenBrainzPopularityEvidence.Known(c, 100, 100)
        assertTrue(rankNativeGenreRecordings(rows,
            listOf(first.copy(title = "Other"), newcomer), provider, metrics).isEmpty())
        assertTrue(rankNativeGenreRecordings(rows, rows, BuiltInProviderKeys.MUSICBRAINZ, metrics).isEmpty())
    }

    @Test fun unknownDuplicateAndZeroMetricsAreNotRanked() {
        val metrics = listOf(
            ListenBrainzPopularityEvidence.Known(a, 100, 10),
            ListenBrainzPopularityEvidence.Unknown(a),
            ListenBrainzPopularityEvidence.Known(b, 0, 0),
        )
        assertTrue(rankNativeGenreRecordings(rows, rows, provider, metrics).isEmpty())
    }

    @Test fun duplicateEditionsRankOnceAndOnlyUseStillVerifiedNativeTrack() {
        val alternative = first.copy(nativeTrackId = "itunes:br:track:4")
        val batch = listOf(first, alternative, second)
        val ranked = rankNativeGenreRecordings(batch, listOf(alternative, second), provider, measured)
        assertEquals(listOf(second, alternative), ranked.map { it.recording })
        assertEquals(1, rankNativeGenreRecordings(batch, batch, provider, measured, 1).size)
    }
}
