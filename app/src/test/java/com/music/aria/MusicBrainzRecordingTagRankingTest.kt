package com.music.aria

import com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearch
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearchResult
import com.music.aria.data.catalog.metadata.MusicBrainzClient
import com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit
import com.music.aria.data.catalog.metadata.MusicBrainzRecordingTagEvidence
import com.music.aria.data.catalog.metadata.MusicBrainzTransport
import com.music.aria.data.catalog.metadata.exactRecordingTagEvidence
import com.music.aria.data.catalog.metadata.deduplicateIdenticalMusicBrainzRecordingHits
import com.music.aria.data.catalog.metadata.rankMusicBrainzRecordingTagSample
import com.music.aria.data.catalog.metadata.rankMusicBrainzRecordingTagSampleWithDiversity
import com.music.aria.data.catalog.metadata.rankMusicBrainzRecordingTagSampleWithLeadArtistDiversity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class MusicBrainzRecordingTagRankingTest {
    private val tag = "jazz fusion"
    private fun id(n: Int) = "00000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun evidence(json: String) = exactRecordingTagEvidence(Json.parseToJsonElement(json), tag)
    private fun row(n: Int, artist: Int, votes: Int, label: String = tag,
                    official: Boolean? = true, video: Boolean? = false) =
        MusicBrainzRecordingHit(id(n), "Track $n", "Artist $artist", 120_000L,
            hasOfficialAudioRelease = official, isVideo = video).apply {
            artistCreditMbids = listOf(id(artist))
            searchOfficialAudioReleaseMbids = setOf(id(99))
            recordingTagEvidence = MusicBrainzRecordingTagEvidence(label, votes)
        }

    @Test fun strictExactPositiveVotes() {
        assertEquals(MusicBrainzRecordingTagEvidence(tag, 3),
            evidence("""[{"name":"Jazz Fusion","count":3}]"""))
        for (bad in listOf(
            """[{"name":"jazz fusion rock","count":9}]""",
            """[{"name":"jazz fusion","count":"3"}]""",
            """[{"name":"jazz fusion","count":true}]""",
            """[{"name":"jazz fusion","count":0}]""",
            """[{"name":"jazz fusion","count":-1}]""",
            """[{"name":"jazz fusion","count":2147483648}]""",
            """[{"name":"jazz fusion","count":3},{"name":"JAZZ FUSION","count":3}]""",
            """{"name":"jazz fusion","count":3}""",
        )) assertNull(bad, evidence(bad))
    }

    @Test fun identicalDuplicateRowsCollapseButContradictoryDuplicatesAreRejected() {
        val duplicate = row(1, 120, 3)
        val rows = listOf(duplicate, row(1, 120, 3), row(2, 130, 4), row(2, 131, 4), row(3, 140, 2))
        val result = deduplicateIdenticalMusicBrainzRecordingHits(rows)
        assertEquals(listOf(id(1), id(3)), result.candidates.map { it.musicBrainzId })
        assertEquals(1, result.identicalDuplicateGroups)
        assertEquals(1, result.conflictingDuplicateGroups)
        assertEquals(listOf(id(1), id(3)), rankMusicBrainzRecordingTagSample(tag, rows).map { it.musicBrainzId })
    }

    @Test fun tieBreakDiversityDoesNotOvertakeHigherVotes() {
        val rows = listOf(row(1, 20, 3), row(2, 20, 3), row(3, 30, 3), row(4, 40, 2))
        val expected = listOf(id(1), id(3), id(2), id(4))
        assertEquals(expected, rankMusicBrainzRecordingTagSample(tag, rows.reversed()).map { it.musicBrainzId })
        assertEquals(expected.take(2), rankMusicBrainzRecordingTagSample(tag, rows, 2).map { it.musicBrainzId })
    }

    @Test fun partiallyNewArtistCreditWinsOverFullyRepeatedCreditWithinTier() {
        val rows = listOf(
            row(1, 20, 4),
            row(2, 20, 3),
            row(3, 20, 3).apply { artistCreditMbids = listOf(id(20), id(30)) },
            row(4, 40, 2),
        )
        val expected = listOf(id(1), id(3), id(2), id(4))
        assertEquals(expected, rankMusicBrainzRecordingTagSample(tag, rows.reversed()).map { it.musicBrainzId })
        assertEquals(expected.take(2), rankMusicBrainzRecordingTagSample(tag, rows, 2).map { it.musicBrainzId })
    }

    @Test fun oneVoteDiversityWindowTradesSmallVoteLossForArtistBreadth() {
        val rows = buildList {
            var recording = 1
            for (artist in 20..22) repeat(4) { add(row(recording++, artist, 3)) }
            for (artist in 30..35) add(row(recording++, artist, 2))
            for (artist in 36..45) add(row(recording++, artist, 1))
        }
        val strict = rankMusicBrainzRecordingTagSample(tag, rows)
        val diverse = rankMusicBrainzRecordingTagSampleWithDiversity(tag, rows)
        fun votes(items: List<MusicBrainzRecordingHit>) =
            items.sumOf { it.recordingTagEvidence!!.netVotes }
        fun artists(items: List<MusicBrainzRecordingHit>) =
            items.flatMap { it.artistCreditMbids.orEmpty() }.toSet().size
        val appearances = diverse.flatMap { it.artistCreditMbids.orEmpty() }.groupingBy { it }.eachCount()
        assertEquals(12, diverse.size)
        assertTrue(votes(diverse) < votes(strict))
        assertTrue(votes(diverse) >= votes(strict) - 12)
        assertTrue(artists(diverse) > artists(strict))
        assertTrue(appearances.values.all { it <= 2 })
        assertTrue(diverse.all { item -> strict.any { it.musicBrainzId == item.musicBrainzId } ||
            rows.any { it.musicBrainzId == item.musicBrainzId } })
    }

    @Test fun diversityCapRelaxesWhenOnlyOneArtistCanFillTheSection() {
        val rows = (1..16).map { row(it, 20, 5 - (it % 3)) }
        val diverse = rankMusicBrainzRecordingTagSampleWithDiversity(tag, rows)
        assertEquals(12, diverse.size)
        assertEquals(1, diverse.flatMap { it.artistCreditMbids.orEmpty() }.toSet().size)
    }

    @Test fun zeroVoteSlackNeverSelectsBelowTheHighestRemainingTierBeforeFillingIt() {
        val rows = listOf(row(1, 20, 3), row(2, 21, 3), row(3, 22, 2), row(4, 23, 1))
        val diverse = rankMusicBrainzRecordingTagSampleWithDiversity(tag, rows, limit = 3, voteSlack = 0)
        assertEquals(setOf(id(1), id(2)), diverse.take(2).map { it.musicBrainzId }.toSet())
        assertEquals(2, diverse.last().recordingTagEvidence!!.netVotes)
    }

    @Test fun leadArtistDiversityUsesFirstCreditAndDoesNotPenalizeFeaturedArtists() {
        val rows = buildList {
            var recording = 1
            for (artist in 20..22) repeat(4) {
                add(row(recording, artist, 3).apply {
                    artistCreditMbids = listOf(id(artist), id(1000 + recording))
                })
                recording++
            }
            for (artist in 30..35) add(row(recording++, artist, 2))
        }
        val strict = rankMusicBrainzRecordingTagSample(tag, rows)
        val leadDiverse = rankMusicBrainzRecordingTagSampleWithLeadArtistDiversity(tag, rows)
        fun votes(items: List<MusicBrainzRecordingHit>) =
            items.sumOf { it.recordingTagEvidence!!.netVotes }
        fun leadArtists(items: List<MusicBrainzRecordingHit>) =
            items.mapNotNull { it.artistCreditMbids?.firstOrNull() }.toSet().size
        val leadAppearances = leadDiverse.mapNotNull { it.artistCreditMbids?.firstOrNull() }
            .groupingBy { it }.eachCount()
        assertEquals(12, leadDiverse.size)
        assertTrue(votes(leadDiverse) < votes(strict))
        assertTrue(leadArtists(leadDiverse) > leadArtists(strict))
        assertTrue(leadAppearances.values.all { it <= 2 })
    }

    @Test fun leadArtistTieOnlyDiversityImprovesLeadBreadthWithoutVoteLoss() {
        val rows = buildList {
            var recording = 1
            for (artist in 120..123) repeat(4) {
                val recordingId = recording++
                add(row(recordingId, artist, 5).apply {
                    artistCreditMbids = listOf(id(artist), id(900), id(1000 + recordingId))
                })
            }
            for (artist in 124..131) {
                val recordingId = recording++
                add(row(recordingId, artist, 5).apply {
                    artistCreditMbids = listOf(id(artist), id(900), id(1000 + recordingId))
                })
            }
        }
        val strict = rankMusicBrainzRecordingTagSample(tag, rows)
        val tieOnly = rankMusicBrainzRecordingTagSampleWithLeadArtistDiversity(tag, rows, voteSlack = 0)
        fun votes(items: List<MusicBrainzRecordingHit>) =
            items.sumOf { it.recordingTagEvidence!!.netVotes }
        fun leadArtists(items: List<MusicBrainzRecordingHit>) =
            items.mapNotNull { it.artistCreditMbids?.firstOrNull() }.toSet().size
        val leadCounts = tieOnly.mapNotNull { it.artistCreditMbids?.firstOrNull() }.groupingBy { it }.eachCount()
        assertEquals(12, tieOnly.size)
        assertEquals(votes(strict), votes(tieOnly))
        assertEquals(12, leadArtists(tieOnly))
        assertTrue(leadArtists(tieOnly) > leadArtists(strict))
        assertTrue(leadCounts.values.all { it <= 2 })
        assertEquals((120..131).map(::id), tieOnly.map { it.artistCreditMbids!!.first() })
    }

    @Test fun leadArtistDiversitySoftCapRelaxesWhenOnlyOnePrimaryArtistExists() {
        val rows = (1..16).map { row(it, 20, 5 - (it % 3)).apply {
            artistCreditMbids = listOf(id(20), id(100 + it))
        } }
        val leadDiverse = rankMusicBrainzRecordingTagSampleWithLeadArtistDiversity(tag, rows)
        assertEquals(12, leadDiverse.size)
        assertEquals(1, leadDiverse.mapNotNull { it.artistCreditMbids?.firstOrNull() }.toSet().size)
    }

    @Test fun contradictionsAndUnprovedAudioNeverAdmitted() {
        val rows = listOf(row(1, 20, 10), row(1, 21, 2), row(2, 20, 4, label="jazz"),
            row(3, 21, 4, official=null), row(4, 20, 4, video=true),
            row(5, 20, 4).apply { artistCreditMbids = null },
            row(6, 20, 4).apply { searchOfficialAudioReleaseMbids = emptySet() },
            row(7, 20, 1), row(8, 20, 0))
        assertEquals(listOf(id(7)), rankMusicBrainzRecordingTagSample(tag, rows).map { it.musicBrainzId })
    }

    @Test fun realAdapterKeepsRawCursorAndRejectsDuplicateEvidence() = runBlocking {
        val requests = mutableListOf<Map<String, String>>()
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>, userAgent: String): String {
                    requests += parameters
                    val offset = parameters.getValue("offset")
                    return """{"count":30,"offset":$offset,"recordings":[
                      {"id":"${id(1)}","title":"Duplicate","tags":[{"name":"jazz fusion","count":8}]},
                      {"id":"${id(1)}","title":"Duplicate","tags":[{"name":"jazz fusion","count":1}]},
                      {"id":"${id(2)}","title":"Valid","tags":[{"name":"jazz fusion","count":2}]},
                      {"id":"${id(3)}","title":"Malformed","tags":[{"name":"jazz fusion","count":"5"}]}
                    ]}"""
                }
            },
        ))
        val page = (source.searchRecordingsForTag(tag, limit = 4, offset = 10)
            as MusicBrainzCatalogSearchResult.Success).page
        assertEquals("10", requests.single()["offset"])
        assertEquals(4, page.consumedCount)
        assertEquals(14, page.nextOffset)
        assertEquals(3, page.items.size)
        assertNull(page.items.first().recordingTagEvidence)
        assertEquals(2, page.items[1].recordingTagEvidence?.netVotes)
        assertNull(page.items[2].recordingTagEvidence)
        val general = (source.searchRecordings("Valid", limit = 4)
            as MusicBrainzCatalogSearchResult.Success).page
        assertTrue(general.items.all { it.recordingTagEvidence == null })
    }
}
