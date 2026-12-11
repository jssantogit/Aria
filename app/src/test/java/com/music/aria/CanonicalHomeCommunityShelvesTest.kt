package com.music.aria.ui

import com.music.aria.data.catalog.metadata.ListenBrainzPopularityEvidence
import com.music.aria.data.catalog.metadata.ListenBrainzSitewideRange
import org.junit.Assert.*
import org.junit.Test

class CanonicalHomeCommunityShelvesTest {
    @Test fun unknownAndExpiredDataNeverBecomeWeeklyTrending() {
        val state = CanonicalSitewideDiscoveryState(
            range = ListenBrainzSitewideRange.WEEK,
            fetchedAtMs = null,
        )
        assertFalse(canonicalSitewideDiscoveryIsFresh(state, System.currentTimeMillis()))
        assertTrue(state.recordings.isEmpty())
    }

    @Test fun coldHomeCommunityProjectionRequiresFreshAuthorizedExactRows() {
        val now=1_800_000_000_000L
        val song="11111111-1111-4111-8111-111111111111"
        val artist="22222222-2222-4222-8222-222222222222"
        val state=CanonicalSitewideDiscoveryState(
            recordings=listOf(com.music.aria.data.catalog.metadata.ListenBrainzSitewideRecording(song,100,listOf(artist))),
            fetchedAtMs=now,upstreamUpdatedAtSeconds=now/1000,
            verifiedRows=listOf(com.music.aria.ui.screens.CanonicalCatalogSearchRow(song,
                com.music.aria.ui.screens.CanonicalSearchKind.RECORDING,"Song","Artist")),
            verifiedArtistRows=listOf(com.music.aria.ui.screens.CanonicalCatalogSearchRow(artist,
                com.music.aria.ui.screens.CanonicalSearchKind.ARTIST,"Artist",null)),
        )
        fun project(snapshot:CanonicalSitewideDiscoveryState, authorized:Boolean=true) =
            projectCanonicalHomeCommunityShelves(emptyList(),emptyList(),snapshot,now,
                authorized,"Community","Trending")
        val valid=project(state)
        assertEquals("catalog:RECORDING:$song",valid.community!!.items.single().browseId)
        assertEquals(valid.community,valid.weeklyTrending)
        assertEquals(com.music.aria.data.model.CatalogShelfRole.HOME_PUBLIC_WEEKLY_SONGS, valid.community!!.catalogRole)
        assertEquals("catalog:ARTIST:$artist",valid.weeklyArtists!!.items.single().browseId)
        assertNull(project(state,false).community)
        assertNull(project(state,false).weeklyArtists)
        assertNull(project(state.copy(fetchedAtMs=null)).community)
        assertNull(project(state.copy(fetchedAtMs=null)).weeklyArtists)
        assertNull(project(state.copy(verifiedArtistRows=emptyList())).weeklyArtists)
        val cumulative=project(state.copy(range=ListenBrainzSitewideRange.ALL_TIME))
        assertEquals(CANONICAL_CUMULATIVE_CHART_HEADING,cumulative.community!!.title)
        assertEquals(com.music.aria.data.model.CatalogShelfRole.HOME_PUBLIC_CUMULATIVE_SONGS, cumulative.community!!.catalogRole)
        assertNull(cumulative.weeklyTrending)
        assertTrue(cumulative.weeklyArtists!!.items.single().subtitle.contains("todos os tempos"))
        assertFalse(cumulative.weeklyArtists!!.items.single().subtitle.contains("semanal"))
    }


    @Test fun freshChartMetadataIsNotShadowedByOlderCoverlessRow() {
        val now = 1_800_000_000_000L
        val song = "11111111-1111-4111-8111-111111111111"
        val edition = "33333333-3333-4333-8333-333333333333"
        val old = com.music.aria.ui.screens.CanonicalCatalogSearchRow(song,
            com.music.aria.ui.screens.CanonicalSearchKind.RECORDING, "Song", "Artist")
        val state = CanonicalSitewideDiscoveryState(
            recordings = listOf(com.music.aria.data.catalog.metadata.ListenBrainzSitewideRecording(song, 100)),
            fetchedAtMs = now, upstreamUpdatedAtSeconds = now / 1000,
            verifiedRows = listOf(old.copy(coverReleaseMbid = edition)),
        )
        val current = projectCanonicalHomeCommunityShelves(listOf(old), emptyList(), state,
            now, true, "Community", "Trending")
        assertEquals(edition, current.community!!.items.single().recordingArtworkReleaseMbid)
        assertEquals("catalog:RECORDING:$song", current.community!!.items.single().browseId)
    }

    @Test fun independentWeeklyArtistsDoNotDependOnAnyRecordingChart() {
        val now=1_800_000_000_000L
        val id="22222222-2222-4222-8222-222222222222"
        val chart=com.music.aria.data.catalog.metadata.ListenBrainzWeeklyArtistChart(
            listOf(com.music.aria.data.catalog.metadata.ListenBrainzSitewideArtist(id,42)),now,now/1000)
        val state=CanonicalSitewideDiscoveryState(independentArtists=chart,
            independentArtistRows=listOf(com.music.aria.ui.screens.CanonicalCatalogSearchRow(id,
                com.music.aria.ui.screens.CanonicalSearchKind.ARTIST,"Artist",null)))
        assertEquals("catalog:ARTIST:$id",canonicalHomeChartArtistsShelf(state,emptyList(),now)!!.items.single().browseId)
        assertNull(canonicalHomeChartArtistsShelf(state,emptyList(),now+7*60*60*1000L))
        assertNull(canonicalHomeChartArtistsShelf(state.copy(independentArtistRows=emptyList()),emptyList(),now))
    }
}
