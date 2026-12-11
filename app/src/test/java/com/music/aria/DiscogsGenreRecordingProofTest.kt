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

    @Test fun explicitMultiDiscPositionsMustAgreeWithNativeMediumBoundaries() {
        val other = track.copy(trackMbid = recordingId, title = "Second",
            recordingTitle = "Second", mediumNumber = 2)
        val source = release.copy(tracklist = listOf("1-1" to "Song", "2-1" to "Second"))
        val graph = edition.copy(tracks = listOf(track, other))
        val proof = discogsGenreRecordingProof(source, listOf(graph))
        assertEquals(listOf("1-1", "2-1"), proof.map { it.position })
        assertTrue(discogsGenreRecordingProof(source, listOf(graph.copy(
            tracks = listOf(track, other.copy(mediumNumber = 1, trackNumber = 2)),
        ))).isEmpty())
        assertTrue(discogsGenreRecordingProof(source.copy(
            tracklist = listOf("1-1" to "Song", "3-1" to "Second"),
        ), listOf(graph)).isEmpty())
    }

    @Test fun vinylSidesRequireBothEditionFormatsAndCompleteOrderedPositions() {
        val other = track.copy(trackMbid = recordingId, title = "Second",
            recordingTitle = "Second", trackNumber = 2)
        val source = release.copy(formats = listOf("Vinyl"),
            tracklist = listOf("A1" to "Song", "B1" to "Second"))
        val graph = edition.copy(tracks = listOf(track, other), editionFormats = listOf("12\" Vinyl"))
        val proof = discogsGenreRecordingProof(source, listOf(graph))
        assertEquals(listOf("A1", "B1"), proof.map { it.position })
        assertTrue(discogsGenreRecordingProof(source, listOf(graph.copy(editionFormats = listOf("CD")))).isEmpty())
        assertTrue(discogsGenreRecordingProof(source.copy(
            tracklist = listOf("A1" to "Song", "C1" to "Second"),
        ), listOf(graph)).isEmpty())
        assertTrue(discogsGenreRecordingProof(source.copy(
            tracklist = listOf("B1" to "Song", "A1" to "Second"),
        ), listOf(graph)).isEmpty())
        assertNotNull(discogsGenreRecordingCard(proof.last()))
    }

    @Test fun nativeTracklistCannotHideSubtracksOrConflictingCredits() {
        assertTrue(discogsGenreRecordingProof(release.copy(nativeTracklistIncomplete = true), listOf(edition)).isEmpty())
        val wrong = DiscogsNativeTrack("1", "Song", artistCredit = "Other", creditSpecified = true)
        assertTrue(discogsGenreRecordingProof(release.copy(nativeTracklist = listOf(wrong)), listOf(edition)).isEmpty())
        val movement = DiscogsNativeTrack("1", "Song", workTitle = "Work")
        assertTrue(discogsGenreRecordingProof(release.copy(nativeTracklist = listOf(movement)), listOf(edition)).isEmpty())
        assertEquals(1, discogsGenreRecordingProof(release.copy(
            nativeTracklist = listOf(DiscogsNativeTrack("1", "Song")),
        ), listOf(edition)).size)
    }

    @Test fun directReleaseRelationRejectsMasterForeignHostAndEndedLinks() {
        val relations = Json.parseToJsonElement("""[
            {"type":"discogs","type-id":"4a78823c-1c53-4176-a5f3-58026c76f2bc","target-type":"url","direction":"forward","url":{"resource":"https://www.discogs.com/release/123-Artist-Album"}},
            {"type":"discogs","target-type":"url","direction":"forward","url":{"resource":"https://www.discogs.com/master/456"}},
            {"type":"discogs","target-type":"url","direction":"forward","url":{"resource":"https://example.com/release/789"}},
            {"type":"discogs","type-id":"4a78823c-1c53-4176-a5f3-58026c76f2bc","target-type":"url","direction":"forward","ended":true,"url":{"resource":"https://discogs.com/release/999"}}
        ]""")
        assertEquals(listOf(123L), musicBrainzDiscogsReleaseIds(relations))
        val invalid = Json.parseToJsonElement("""[
            {"type":"discogs","type-id":"4a78823c-1c53-4176-a5f3-58026c76f2bc","target-type":"url","direction":"forward","url":{"resource":"https://www.discogs.com/release/123"}},
            {"type":"discogs","type-id":"4a78823c-1c53-4176-a5f3-58026c76f2bc","target-type":"url","direction":"forward","url":{"resource":"https://www.discogs.com/master/456"}}
        ]""")
        assertTrue(musicBrainzDiscogsReleaseIds(invalid).isEmpty())
    }
}
