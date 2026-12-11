package com.music.aria.ui

import com.music.aria.data.catalog.metadata.ListenBrainzPopularityEvidence
import org.junit.Assert.*
import org.junit.Test

class DiscogsGenrePopularityRankingTest {
    private val a = "11111111-1111-4111-8111-111111111111"
    private val b = "22222222-2222-4222-8222-222222222222"
    private val first = DiscogsGenreRecordingProof(101, "1", a, "First", "Artist")
    private val second = DiscogsGenreRecordingProof(101, "2", b, "Second", "Artist")
    private val duplicate = first.copy(releaseId = 202)
    private val rows = listOf(first, second, duplicate)
    private val snapshot = DiscogsGenrePopularitySnapshot("jazz", rows, listOf(
        ListenBrainzPopularityEvidence.Known(a, 40, 20),
        ListenBrainzPopularityEvidence.Known(b, 80, 40),
    ))

    @Test fun measuredRecordingsAreDeduplicatedAndKeepNativeReleasePosition() {
        assertEquals(listOf(a, b), discogsGenrePopularityIds(rows))
        val ranking = currentDiscogsGenreRanking("jazz", snapshot, rows, true)
        assertEquals(listOf(second, first), ranking.map { it.proof })
        assertEquals(listOf(second, duplicate), currentDiscogsGenreRanking(
            "jazz", snapshot, listOf(second, duplicate), true,
        ).map { it.proof })
    }

    @Test fun presentationKeepsDistinctReleasePositionsAndNoPlayableId() {
        val ranked = currentDiscogsGenreRanking("jazz", snapshot, rows, true)
        val shelf = requireNotNull(discogsGenrePopularityShelf(ranked))
        assertEquals(2, shelf.items.map { it.browseId }.distinct().size)
        assertTrue(shelf.items.all { it.videoId == null })
        assertEquals(second, discogsGenreRecordingSelection(shelf.items.first(), ranked))
        assertNull(discogsGenreRecordingSelection(shelf.items.first().copy(title = "Other"), ranked))
        assertNull(discogsGenreRecordingSelection(shelf.items.first(), emptyList()))
    }

    @Test fun compositorRequiresCurrentDiscogsOwnershipAndPopularityPermission() {
        val source = com.music.aria.data.model.HomeShelf("Álbuns", listOf(
            com.music.aria.data.model.ShelfItem("Album", "Artist", null, null, "discogs:release:101"),
        ), catalogRole = com.music.aria.data.model.CatalogShelfRole.GENRE_ALBUMS)
        fun project(allowed: Boolean, current: List<DiscogsGenreRecordingProof>) =
            projectCanonicalGenreState(
                tag = "jazz", genrePlaylists = emptyList(), playlistHeading = "Playlists",
                appleByTag = emptyMap(), musicBrainzRows = com.music.aria.data.model.UiState.Loading,
                ordered = listOf(com.music.aria.data.providers.BuiltInProviderKeys.DISCOGS),
                releasesHeading = "Lançamentos", genrePopularityAuthorized = allowed,
                discogsByTag = mapOf("jazz" to com.music.aria.data.model.UiState.Success(listOf(source))),
                discogsPopularity = snapshot, discogsRecordingEvidence = current,
            )
        fun popular(state: com.music.aria.data.model.UiState<List<com.music.aria.data.model.HomeShelf>>) =
            (state as? com.music.aria.data.model.UiState.Success)?.data.orEmpty()
                .filter { it.catalogRole == com.music.aria.data.model.CatalogShelfRole.GENRE_POPULAR_SONGS }
        assertEquals(2, popular(project(true, rows)).single().items.size)
        assertTrue(popular(project(false, rows)).isEmpty())
        assertTrue(popular(project(true, emptyList())).isEmpty())
    }

    @Test fun revocationChangedGenreAndMissingProofCannotPublish() {
        assertTrue(currentDiscogsGenreRanking("pop", snapshot, rows, true).isEmpty())
        assertTrue(currentDiscogsGenreRanking("jazz", snapshot, rows, false).isEmpty())
        assertTrue(currentDiscogsGenreRanking("jazz", snapshot, emptyList(), true).isEmpty())
        assertEquals(listOf(second), currentDiscogsGenreRanking("jazz", snapshot,
            listOf(first.copy(title = "Changed"), second), true).map { it.proof })
    }

    @Test fun conflictingPositionsAndRepeatedMetricsAreRejected() {
        assertTrue(discogsGenrePopularityIds(listOf(
            first, first.copy(recordingMbid = b), second,
        )).isEmpty())
        val disputed = snapshot.copy(observations = snapshot.observations +
            ListenBrainzPopularityEvidence.Known(a, 40, 20))
        assertEquals(listOf(second), currentDiscogsGenreRanking(
            "jazz", disputed, rows, true,
        ).map { it.proof })
    }

    @Test fun conflictingPositionQuarantinesBothRecordingsEvenWhenMetricsAreValid() {
        val c = "33333333-3333-4333-8333-333333333333"
        val third = first.copy(position = "3", recordingMbid = c, title = "Third")
        val clean = rows + third
        val conflict = first.copy(recordingMbid = b, title = second.title)
        val disputed = clean + conflict
        val measured = snapshot.copy(requested = clean,
            observations = snapshot.observations + ListenBrainzPopularityEvidence.Known(c, 20, 10))
        assertEquals(listOf(c), discogsGenrePopularityIds(disputed))
        assertEquals(listOf(third), currentDiscogsGenreRanking("jazz", measured, disputed, true).map { it.proof })
        assertEquals(listOf(third), currentDiscogsGenreRanking("jazz",
            measured.copy(requested = disputed), clean, true).map { it.proof })
    }

    @Test fun rejectedPositionCannotConcealInconsistentCreditsOnAlternateEdition() {
        val disputed = rows + first.copy(artist = "Different")
        assertEquals(listOf(b), discogsGenrePopularityIds(disputed))
        assertEquals(listOf(second), currentDiscogsGenreRanking("jazz", snapshot, disputed, true).map { it.proof })
    }
}
