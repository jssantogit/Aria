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

    @Test fun conflictedNativeRoutesCannotBeRescuedByAlternateEditionsOrStrongMetrics() {
        val alternate = first.copy(nativeTrackId = "itunes:br:track:4")
        val conflict = first.copy(recordingMbid = b, title = second.title)
        val third = first.copy(nativeTrackId = "itunes:br:track:5", recordingMbid = c, title = "C")
        val clean = listOf(first, alternate, second, third)
        val disputed = clean + conflict
        val metrics = measured + ListenBrainzPopularityEvidence.Known(c, 20, 10)
        assertEquals(listOf(c), nativeGenrePopularityRows(disputed, setOf(provider)).map { it.musicBrainzId })
        assertEquals(listOf(third), rankNativeGenreRecordings(disputed, clean, provider, metrics).map { it.recording })
        assertEquals(listOf(third), rankNativeGenreRecordings(clean, disputed, provider, metrics).map { it.recording })
    }

    @Test fun discardedRouteCannotConcealContradictoryCreditsOfAnAlternateEdition() {
        val alternate = first.copy(nativeTrackId = "itunes:br:track:4")
        val conflict = first.copy(artist = "Other artist")
        val clean = rows + alternate
        val disputed = clean + conflict
        assertEquals(listOf(second), rankNativeGenreRecordings(clean, disputed, provider, measured).map { it.recording })
        assertEquals(listOf(second), rankNativeGenreRecordings(disputed, clean, provider, measured).map { it.recording })
    }
}
