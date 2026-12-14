package com.music.aria.ui

import com.music.aria.data.catalog.metadata.LastFmGenreTrackHint
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class LastFmGenreDiscoverySelectionTest {
    private val a = GenreDiscoveryIdentity("11111111-1111-4111-8111-111111111111", "First", "Artist")
    private val b = GenreDiscoveryIdentity("22222222-2222-4222-8222-222222222222", "Second", "Artist")
    private val c = GenreDiscoveryIdentity("33333333-3333-4333-8333-333333333333", "Third", "Artist")
    private data class Proof(val nativeId: String, val identity: GenreDiscoveryIdentity)
    private val first = Proof("native:1", a)
    private val second = Proof("native:2", b)
    private val third = Proof("native:3", c)
    private val provider = BuiltInProviderKeys.ITUNES
    private val rows = listOf(first, second)
    private val snapshot = LastFmGenreDiscoverySnapshot("jazz", "Jazz", provider, rows, listOf(
        LastFmGenreTrackHint(b.recordingMbid, b.title, b.artist, 1),
        LastFmGenreTrackHint(c.recordingMbid, c.title, c.artist, 2),
        LastFmGenreTrackHint(a.recordingMbid, a.title, a.artist, 3),
    ))

    private fun select(
        current: List<Proof> = rows,
        state: LastFmGenreDiscoverySnapshot<Proof> = snapshot,
        route: String = "jazz",
        label: String = "Jazz",
        authorized: Boolean = true,
    ) = currentLastFmGenreDiscovery(route, label, provider, state, current, authorized) { it.identity }

    @Test fun ranksOnlyPreviouslyAdmittedLiveProofsAndKeepsNativeRoute() {
        assertEquals(listOf(second, first), select(rows + third))
        assertEquals(listOf(first), select(listOf(first, third)))
        assertEquals(listOf(second), select(listOf(first.copy(nativeId = "other"), second)))
    }

    @Test fun authorizationRouteLabelAndProviderMustRemainCurrent() {
        assertTrue(select(authorized = false).isEmpty())
        assertTrue(select(route = "other").isEmpty())
        assertTrue(select(label = "Other").isEmpty())
        assertTrue(select(state = snapshot.copy(provider = BuiltInProviderKeys.DISCOGS)).isEmpty())
    }

    @Test fun conflictingHintRanksOrCreditsDoNotPublish() {
        val duplicateRank = LastFmGenreTrackHint(c.recordingMbid, c.title, c.artist, 1)
        assertEquals(listOf(first), select(state = snapshot.copy(hints = snapshot.hints + duplicateRank)))
        val wrongCredit = snapshot.hints.map {
            if (it.recordingMbid == a.recordingMbid) it.copy(artist = "Other") else it
        }
        assertEquals(listOf(second), select(state = snapshot.copy(hints = wrongCredit)))
    }

    @Test fun expiredOrRevokedHintSnapshotCannotSurviveAnAdapterCopy() {
        var current = true
        val state = snapshot.copy(isCurrent = { current })
        assertEquals(listOf(second, first), select(state = state))
        current = false
        assertTrue(select(state = state).isEmpty())
        assertTrue(select(state = state.copy(requested = listOf(second))).isEmpty())
    }

    @Test fun revocationDuringSelectionCannotPublishTheCompletedBatch() {
        var checks = 0
        val state = snapshot.copy(isCurrent = { ++checks == 1 })
        assertTrue(select(state = state).isEmpty())
        assertEquals(2, checks)
    }

    @Test fun duplicateRecordingHintsCannotPromoteAnAmbiguousRank() {
        val duplicated = snapshot.hints + LastFmGenreTrackHint(
            a.recordingMbid, a.title, a.artist, 4,
        )
        assertEquals(
            listOf(second),
            select(state = snapshot.copy(hints = duplicated)),
        )
    }

    @Test fun presentationEquivalentCreditFormattingDoesNotBreakExactIdentityProof() {
        val normalized = snapshot.hints.map {
            if (it.recordingMbid == b.recordingMbid)
                it.copy(title = "  SECOND  ", artist = "  ARTIST   ")
            else it
        }
        assertEquals(
            listOf(second, first),
            select(state = snapshot.copy(hints = normalized)),
        )
    }

    @Test fun conflictingNativeProofsAreRejectedBeforeIntersection() {
        val conflictingCurrent = first.copy(
            identity = a.copy(title = "Contradictory title"),
        )
        assertEquals(
            listOf(second),
            select(current = listOf(first, conflictingCurrent, second)),
        )
        val conflictingRequested = snapshot.copy(
            requested = listOf(first, first.copy(
                identity = a.copy(artist = "Contradictory artist"),
            ), second),
        )
        assertEquals(listOf(second), select(state = conflictingRequested))
    }

    @Test fun outOfRangeCommunityRankCannotOrderAnEditorialRecording() {
        val outOfRange = snapshot.hints.map {
            if (it.recordingMbid == b.recordingMbid) it.copy(rank = 51) else it
        }
        assertEquals(
            listOf(first),
            select(state = snapshot.copy(hints = outOfRange)),
        )
    }
}
