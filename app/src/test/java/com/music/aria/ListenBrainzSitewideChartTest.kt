package com.music.aria

import com.music.aria.data.catalog.metadata.ListenBrainzSitewideParseResult
import com.music.aria.data.catalog.metadata.ListenBrainzSitewideRange
import com.music.aria.data.catalog.metadata.ListenBrainzSitewideRecording
import com.music.aria.data.catalog.metadata.parseListenBrainzSitewideRecordings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenBrainzSitewideChartTest {
    private val first = "13dd61c7-ce73-4e97-9f0c-9f0e53144411"
    private val second = "22ad712e-ce73-9f0c-4e97-9f0e53144411"

    @Test fun sitewideWeekAcceptsOnlyExactRecordedMbidsAndPositiveCounts() {
        val raw = """{
          "payload": {
            "range": "week", "offset": 0, "last_updated": 1793790000,
            "recordings": [
              {"recording_mbid": "$first", "track_name":"First", "listen_count": 120},
              {"recording_mbid": "", "listen_count": 9900},
              {"artist_name": "A name is not a recording identifier", "listen_count": 800},
              {"recording_mbid": "$second", "listen_count": 60},
              {"recording_mbid": "11111111-1111-1111-1111-111111111111", "listen_count": 0}
            ]
          }
        }"""
        assertEquals(
            ListenBrainzSitewideParseResult.Success(
                listOf(
                    ListenBrainzSitewideRecording(first, 120L),
                    ListenBrainzSitewideRecording(second, 60L),
                ),
                "week", 1793790000L,
            ),
            parseListenBrainzSitewideRecordings(raw, ListenBrainzSitewideRange.WEEK),
        )
    }

    @Test fun sitewideResultsCannotChangeWindowOrAttachUnknownCounts() {
        val wrongWindow = """{"payload":{"range":"year","recordings":[
            {"recording_mbid":"$first","listen_count":9000}]}}"""
        assertEquals(ListenBrainzSitewideParseResult.Invalid,
            parseListenBrainzSitewideRecordings(wrongWindow, ListenBrainzSitewideRange.WEEK))
        val negative = """{"payload":{"range":"week","recordings":[
            {"recording_mbid":"$first","listen_count":-2}]}}"""
        assertEquals(ListenBrainzSitewideParseResult.Invalid,
            parseListenBrainzSitewideRecordings(negative, ListenBrainzSitewideRange.WEEK))
        val duplicate = """{"payload":{"range":"week","recordings":[
            {"recording_mbid":"$first","listen_count":4},
            {"recording_mbid":"$first","listen_count":5}]}}"""
        assertEquals(ListenBrainzSitewideParseResult.Success(
            listOf(ListenBrainzSitewideRecording(first, 5L)), "week", null),
            parseListenBrainzSitewideRecordings(duplicate, ListenBrainzSitewideRange.WEEK))
        assertEquals(ListenBrainzSitewideParseResult.Invalid,
            parseListenBrainzSitewideRecordings("{}", ListenBrainzSitewideRange.MONTH))
    }

    @Test fun missingMbidsDoNotBecomeInventedRecordings() {
        val response = """{"payload":{"range":"month","recordings":[
            {"track_name":"Only a title","listen_count":52}]}}"""
        val result = parseListenBrainzSitewideRecordings(response, ListenBrainzSitewideRange.MONTH)
        assertTrue(result is ListenBrainzSitewideParseResult.Success)
        assertTrue((result as ListenBrainzSitewideParseResult.Success).recordings.isEmpty())
    }

    @Test fun allTimeSitewideRetainsVerifiedArtistIdsWithoutGuessingMissingCredit() {
        val artist = "b7ffd2af-418f-4be2-bdd1-22f8b48613da"
        val raw = """{"payload":{"range":"all_time","offset":0,
          "last_updated":1794000000,"recordings":[
          {"recording_mbid":"$first","listen_count":4200,"artist_mbids":["$artist"]},
          {"recording_mbid":"$second","listen_count":2600},
          {"recording_mbid":"11111111-1111-4111-8111-111111111111","listen_count":300,
           "artist_mbids":["invalid", "$artist"]}]}}"""
        val parsed = parseListenBrainzSitewideRecordings(
            raw, ListenBrainzSitewideRange.ALL_TIME,
        ) as ListenBrainzSitewideParseResult.Success
        assertEquals("all_time", parsed.range)
        assertEquals(listOf(artist), parsed.recordings.first().artistMbids)
        assertTrue(parsed.recordings[1].artistMbids.isEmpty())
        assertEquals(listOf(artist), parsed.recordings[2].artistMbids)
    }


    @Test fun repeatedExactRecordingVariantsNeverSumCountsOrAttachContradictoryArtists() {
        val common = "b7ffd2af-418f-4be2-bdd1-22f8b48613da"
        val otherArtist = "11111111-1111-4111-8111-111111111111"
        val rows = listOf(
            """{"recording_mbid":"${first.uppercase()}","listen_count":90,"artist_mbids":["$common","$otherArtist"]}""",
            """{"recording_mbid":"$second","listen_count":110,"artist_mbids":["$otherArtist"]}""",
            """{"recording_mbid":"$first","listen_count":80,"artist_mbids":["$common"]}""",
            """{"recording_mbid":"$first","listen_count":90,"artist_mbids":["$common"]}""",
        )
        fun parse(variants: List<String>) = parseListenBrainzSitewideRecordings(
            """{"payload":{"range":"week","recordings":[${variants.joinToString(",")}]}}""",
            ListenBrainzSitewideRange.WEEK,
        )
        val expected=ListenBrainzSitewideParseResult.Success(listOf(
            ListenBrainzSitewideRecording(second,110L,listOf(otherArtist)),
            ListenBrainzSitewideRecording(first,90L,listOf(common)),
        ),"week",null)
        assertEquals(expected,parse(rows))
        assertEquals(expected,parse(rows.reversed()))
    }
}
