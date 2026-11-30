package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.metadata.discogs.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class DiscogsGenreRecordingProofTest {
    private val mbid = "11111111-1111-4111-8111-111111111111"
    private val trackId = "22222222-2222-4222-8222-222222222222"
    private val recordingId = "33333333-3333-4333-8333-333333333333"
    private val release = DiscogsRecord(
        link = DiscogsLink(DiscogsKind.RELEASE, 123), title = "Album",
        artistNames = listOf("Artist"), country = "Brazil", year = 2026,
        labels = emptyList(), barcodes = listOf("1234567890123"),
        formats = listOf("CD"), tracklist = listOf("1" to "Song"), unofficial = false,
    )
    private val track = MusicBrainzCatalogTrack(trackId, recordingId, "Song", 1, 1, 180000,
        artistDisplay = "Artist", recordingArtistDisplay = "Artist", recordingTitle = "Song")
    private val edition = MusicBrainzCatalogReleaseDetail(
        mbid, null, "Album", "Artist", "BR", "2026",
        listOf(track), hasCompleteTracklist = true, status = "Official",
        completeness = MusicBrainzReleaseJsonCompleteness(
            countsExplicitAndExact = true, offsetsValid = true, positionsExplicitUnique = true,
        ), linkedDiscogsReleaseIds = listOf(123),
    )

    @Test fun exactEditionAndCompletePositionCanIdentifyRecording() {
        val proof = discogsGenreRecordingProof(release, listOf(edition)).single()
        assertEquals(recordingId, proof.recordingMbid)
        assertEquals(123L, proof.releaseId)
        assertEquals("1", proof.position)
    }

    @Test fun ambiguousOrUnlinkedEditionCannotSupplyProof() {
        assertTrue(discogsGenreRecordingProof(release, listOf(edition.copy(linkedDiscogsReleaseIds = emptyList()))).isEmpty())
        assertTrue(discogsGenreRecordingProof(release, listOf(edition, edition.copy(musicBrainzId = recordingId))).isEmpty())
        assertTrue(discogsGenreRecordingProof(release, listOf(edition.copy(linkedDiscogsReleaseIds = listOf(123, 456)))).isEmpty())
    }

    @Test fun incompletePositionsAndContradictoryRecordingCreditsAreRejected() {
        assertTrue(discogsGenreRecordingProof(release, listOf(edition.copy(hasCompleteTracklist = false))).isEmpty())
        assertTrue(discogsGenreRecordingProof(release.copy(tracklist = listOf("A1" to "Song")), listOf(edition)).isEmpty())
        assertTrue(discogsGenreRecordingProof(release, listOf(edition.copy(tracks = listOf(track.copy(recordingArtistDisplay = "Other"))))).isEmpty())
        assertTrue(discogsGenreRecordingProof(release, listOf(edition.copy(tracks = listOf(track.copy(recordingTitle = "Other"))))).isEmpty())
    }

    @Test fun directReleaseRelationRejectsMasterForeignHostAndEndedLinks() {
        val relations = Json.parseToJsonElement("""[
            {"type":"discogs","target-type":"url","direction":"forward","url":{"resource":"https://www.discogs.com/release/123-Artist-Album"}},
            {"type":"discogs","target-type":"url","direction":"forward","url":{"resource":"https://www.discogs.com/master/456"}},
            {"type":"discogs","target-type":"url","direction":"forward","url":{"resource":"https://example.com/release/789"}},
            {"type":"discogs","target-type":"url","direction":"forward","ended":true,"url":{"resource":"https://discogs.com/release/999"}}
        ]""")
        assertEquals(listOf(123L), musicBrainzDiscogsReleaseIds(relations))
    }
}
