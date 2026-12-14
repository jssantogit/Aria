package com.music.aria

import com.music.aria.data.catalog.metadata.ListenBrainzSitewideRecording
import com.music.aria.data.catalog.metadata.MusicBrainzArtistCredit
import com.music.aria.data.catalog.metadata.RecordingMetadataEnrichment
import com.music.aria.ui.canonicalVerifiedSitewideRows
import com.music.aria.ui.screens.CanonicalSearchKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalSitewideDiscoveryRowsTest {
    private val recording = "13dd61c7-ce73-4e97-9f0c-9f0e53144411"
    private val other = "22ad712e-ce73-9f0c-4e97-9f0e53144411"
    private val artist = "b7ffd2af-418f-4be2-bdd1-22f8b48613da"

    @Test fun sitewideTitlesAndArtistsRequireIndependentMusicBrainzVerification() {
        val ranks = listOf(
            ListenBrainzSitewideRecording(recording, 120L),
            ListenBrainzSitewideRecording(other, 90L),
        )
        val verified = mapOf(
            recording to RecordingMetadataEnrichment(
                musicBrainzId = recording, title = "Closer", artistDisplay = "Nine Inch Nails",
                artistCredits = listOf(MusicBrainzArtistCredit(artist, "Nine Inch Nails")),
            ),
            other to RecordingMetadataEnrichment(
                musicBrainzId = other, title = "Dance practice", artistDisplay = "Fake",
                artistCredits = listOf(MusicBrainzArtistCredit(artist, "Fake")),
            ),
        )
        val rows = canonicalVerifiedSitewideRows(ranks, verified)
        assertEquals(listOf(recording), rows.map { it.musicBrainzId })
        assertEquals(CanonicalSearchKind.RECORDING, rows.single().kind)
        assertEquals("Nine Inch Nails", rows.single().subtitle)
        assertFalse(rows.single().hasCatalogedAsset)
        assertEquals(null, rows.single().artworkUri)
    }

    @Test fun rankedRecordingPreservesExactEditionForArtworkWithoutChangingNavigation() {
        val edition = "11111111-1111-4111-8111-111111111111"
        val rank = listOf(ListenBrainzSitewideRecording(recording, 120L))
        val metadata = RecordingMetadataEnrichment(
            musicBrainzId = recording, title = "Song", artistDisplay = "Artist",
            artistCredits = listOf(MusicBrainzArtistCredit(artist, "Artist")),
            officialAudioReleaseMbid = edition,
        )
        val rows = canonicalVerifiedSitewideRows(rank, mapOf(recording to metadata))
        val shelf = com.music.aria.ui.canonicalSitewideCommunityShelf(rows, rank, "Chart")!!
        assertEquals("catalog:RECORDING:$recording", shelf.items.single().browseId)
        assertEquals(edition, shelf.items.single().recordingArtworkReleaseMbid)
        assertEquals(null, shelf.items.single().videoId)
        val malformed = canonicalVerifiedSitewideRows(rank,
            mapOf(recording to metadata.copy(officialAudioReleaseMbid = "not-an-edition")))
        assertEquals(null, malformed.single().coverReleaseMbid)
        assertEquals(edition, com.music.aria.ui.publicArchiveRecordingArtworkReleaseId(
            "catalog:RECORDING_ARTWORK:$recording:$edition"))
        assertEquals(null, com.music.aria.ui.publicArchiveRecordingArtworkReleaseId(
            "catalog:RECORDING_ARTWORK:invalid:$edition"))
    }

    @Test fun aKnownRecordingWithoutCoverEvidenceStillQualifiesForBoundedArtworkLookup() {
        val row = com.music.aria.ui.screens.CanonicalCatalogSearchRow(
            recording, CanonicalSearchKind.RECORDING, "Song", "Artist")
        val ranks = listOf(ListenBrainzSitewideRecording(recording, 100L))
        fun missing(candidate: com.music.aria.ui.screens.CanonicalCatalogSearchRow) =
            com.music.aria.ui.canonicalSitewideMissingRecordingIds(ranks,
                com.music.aria.ui.canonicalSitewideKnownArtworkIds(listOf(candidate)))
        assertEquals(listOf(recording), missing(row))
        assertEquals(listOf(recording), missing(row.copy(coverReleaseMbid = "invalid")))
        assertTrue(missing(row.copy(coverReleaseMbid = other)).isEmpty())
        assertTrue(missing(row.copy(artworkUri = "https://coverartarchive.org/example")).isEmpty())
    }

    @Test fun titleOnlyOrConflictingRecordingIdentityNeverCreatesAPublicChartRow() {
        val rank = listOf(ListenBrainzSitewideRecording(recording, 100L))
        val wrongIdentity = mapOf(recording to RecordingMetadataEnrichment(
            musicBrainzId = other, title = "Some song", artistDisplay = "Artist",
            artistCredits = listOf(MusicBrainzArtistCredit(artist, "Artist")),
        ))
        assertTrue(canonicalVerifiedSitewideRows(rank, wrongIdentity).isEmpty())
        val missingArtistProof = mapOf(recording to RecordingMetadataEnrichment(
            musicBrainzId = recording, title = "Some song", artistDisplay = "Artist",
            artistCredits = emptyList(),
        ))
        assertTrue(canonicalVerifiedSitewideRows(rank, missingArtistProof).isEmpty())
    }

    @Test fun coldHomeArtistCreditsRequireSameRankedRecordingAndExactArtistId() {
        val otherArtist = "11111111-1111-4111-8111-111111111111"
        val ranks = listOf(
            ListenBrainzSitewideRecording(recording, 120L, listOf(artist, otherArtist)),
            ListenBrainzSitewideRecording(other, 90L, listOf(otherArtist)),
        )
        val metadata = mapOf(
            recording to RecordingMetadataEnrichment(
                musicBrainzId = recording, title = "Song", artistDisplay = "Artist",
                artistCredits = listOf(MusicBrainzArtistCredit(artist, "Artist")),
            ),
            other to RecordingMetadataEnrichment(
                musicBrainzId = recording, title = "Another song", artistDisplay = "Other",
                artistCredits = listOf(MusicBrainzArtistCredit(otherArtist, "Other")),
            ),
        )
        val artists = com.music.aria.ui.canonicalVerifiedSitewideArtistRows(ranks, metadata)
        assertEquals(listOf(artist), artists.map { it.musicBrainzId })
        assertEquals(CanonicalSearchKind.ARTIST, artists.single().kind)
        val shelf = com.music.aria.ui.canonicalWeeklyChartArtistsShelf(artists, ranks)!!
        assertEquals(listOf("catalog:ARTIST:$artist"), shelf.items.map { it.browseId })
        assertTrue(shelf.items.all { it.videoId == null })
        assertEquals(artists.single(), com.music.aria.ui.canonicalWeeklyChartArtistForCard(
            artists, ranks, shelf.items.single().browseId))
        assertEquals(null, com.music.aria.ui.canonicalWeeklyChartArtistForCard(
            artists, emptyList(), shelf.items.single().browseId))
        assertTrue(com.music.aria.ui.canonicalVerifiedSitewideArtistRows(
            ranks.map { it.copy(artistMbids = emptyList()) }, metadata).isEmpty())
    }

    @Test fun conflictingArtistCreditNamesCannotCreateColdHomeArtistCard() {
        val ranks = listOf(
            ListenBrainzSitewideRecording(recording, 120L, listOf(artist)),
            ListenBrainzSitewideRecording(other, 90L, listOf(artist)),
        )
        val metadata = mapOf(
            recording to RecordingMetadataEnrichment(recording, "Song", artistDisplay = "First",
                artistCredits = listOf(MusicBrainzArtistCredit(artist, "First"))),
            other to RecordingMetadataEnrichment(other, "Other song", artistDisplay = "Second",
                artistCredits = listOf(MusicBrainzArtistCredit(artist, "Second"))),
        )
        assertTrue(com.music.aria.ui.canonicalVerifiedSitewideArtistRows(ranks, metadata).isEmpty())
    }


    @Test fun sharedChartScannerNeverPublishesWrongIdentityOrRevokedResult() = kotlinx.coroutines.runBlocking {
        val ranks = listOf(
            ListenBrainzSitewideRecording(recording,100L,listOf(artist)),
            ListenBrainzSitewideRecording(other,90L,listOf(artist)),
        )
        val progress=mutableListOf<Map<String,RecordingMetadataEnrichment>>()
        val scan=com.music.aria.ui.scanCanonicalSitewideMetadata(ranks,emptySet(),
            lookup={ RecordingMetadataEnrichment(recording,"Song",artistDisplay="Artist",
                artistCredits=listOf(MusicBrainzArtistCredit(artist,"Artist"))) },
            onProgress={ progress+=it })
        assertEquals(2,scan.requested)
        assertEquals(setOf(recording),scan.verified.keys)
        assertEquals(1,progress.size)
        val revoked=com.music.aria.ui.scanCanonicalSitewideMetadata(ranks,emptySet(),
            stillCurrent={false},lookup={error("revoked lookup must not start")})
        assertTrue(revoked.verified.isEmpty())
    }


    @Test fun independentArtistScannerRejectsWrongIdsAndRevocation() = kotlinx.coroutines.runBlocking {
        val chart=com.music.aria.data.catalog.metadata.ListenBrainzWeeklyArtistChart(
            listOf(com.music.aria.data.catalog.metadata.ListenBrainzSitewideArtist(artist,100),
                com.music.aria.data.catalog.metadata.ListenBrainzSitewideArtist(other,90)),1000L,1L)
        val rows=com.music.aria.ui.scanCanonicalWeeklyArtists(chart) {
            com.music.aria.data.catalog.metadata.ArtistMetadataEnrichment(musicBrainzId=artist,name="Artist")
        }
        assertEquals(listOf(artist),rows.map { it.musicBrainzId })
        assertTrue(com.music.aria.ui.scanCanonicalWeeklyArtists(chart,stillCurrent={false}) {
            error("revoked artist read must not start")
        }.isEmpty())
    }
}
