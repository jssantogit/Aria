package com.music.aria

import com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearch
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearchResult
import com.music.aria.data.catalog.metadata.MusicBrainzClient
import com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit
import com.music.aria.data.catalog.metadata.MusicBrainzRecordingTagEvidence
import com.music.aria.data.catalog.metadata.MusicBrainzTransport
import com.music.aria.data.catalog.metadata.exactRecordingTagEvidence
import com.music.aria.data.catalog.metadata.rankMusicBrainzRecordingTagSample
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

    @Test fun identicalCrossPageRowsRetainOneVoteWithoutInflation() {
        val rows = listOf(row(1, 20, 4), row(1, 20, 4), row(2, 30, 3))
        val selected = rankMusicBrainzRecordingTagSample(tag, rows)
        assertEquals(listOf(id(1), id(2)), selected.map { it.musicBrainzId })
        assertEquals(7, selected.sumOf { it.recordingTagEvidence!!.netVotes })
        assertEquals(selected.map { it.musicBrainzId },
            rankMusicBrainzRecordingTagSample(tag, rows.reversed()).map { it.musicBrainzId })
    }

    @Test fun crossPageTransientEvidenceMustAgreeExactly() {
        val rows = listOf(
            row(1, 20, 4), row(1, 20, 4).apply { recordingTagEvidence = null },
            row(2, 20, 4), row(2, 20, 5),
            row(3, 20, 4), row(3, 20, 4).apply { artistCreditMbids = listOf(id(21)) },
            row(4, 20, 4), row(4, 20, 4).apply { searchOfficialAudioReleaseMbids = setOf(id(98)) },
            row(5, 20, 4), row(5, 20, 4, video = null),
            row(6, 20, 4), row(6, 20, 4).copy(title = "Conflicting").apply {
                recordingTagEvidence = MusicBrainzRecordingTagEvidence(tag, 4)
                artistCreditMbids = listOf(id(20))
                searchOfficialAudioReleaseMbids = setOf(id(99))
            },
            row(7, 30, 1),
        )
        assertEquals(listOf(id(7)), rankMusicBrainzRecordingTagSample(tag, rows).map { it.musicBrainzId })
        assertEquals(listOf(id(7)), rankMusicBrainzRecordingTagSample(tag, rows.reversed()).map { it.musicBrainzId })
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
