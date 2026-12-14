package com.music.aria

import com.music.aria.data.catalog.metadata.ListenBrainzPopularityClient
import com.music.aria.data.catalog.metadata.ListenBrainzPopularityHttpResponse
import com.music.aria.data.catalog.metadata.ListenBrainzPopularityTransport
import com.music.aria.data.catalog.metadata.ListenBrainzRateLimiter
import com.music.aria.data.catalog.metadata.ListenBrainzSitewideFetchResult
import com.music.aria.data.catalog.metadata.ListenBrainzSitewideRange
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenBrainzSitewideClientTest {
    private val recording = "13dd61c7-ce73-4e97-9f0c-9f0e53144411"

    private class Fake : ListenBrainzPopularityTransport {
        val replies = mutableListOf<ListenBrainzPopularityHttpResponse>()
        val calls = mutableListOf<Pair<String, Int>>()
        val artistCalls = mutableListOf<Pair<String, Int>>()
        val artistReplies = mutableListOf<ListenBrainzPopularityHttpResponse>()
        override suspend fun sitewideArtists(range: ListenBrainzSitewideRange,count: Int): ListenBrainzPopularityHttpResponse {
            artistCalls+=range.apiValue to count
            return artistReplies.removeAt(0)
        }

        override suspend fun recordingPopularity(recordingMbids: List<String>) =
            ListenBrainzPopularityHttpResponse(503, "")

        override suspend fun topRecordingsForArtist(artistMbid: String) =
            ListenBrainzPopularityHttpResponse(503, "")

        override suspend fun sitewideRecordings(
            range: ListenBrainzSitewideRange, count: Int,
        ): ListenBrainzPopularityHttpResponse {
            calls += range.apiValue to count
            return replies.removeAt(0)
        }
    }

    @Test fun weeklyStatsReuseCacheAndNeverConfuseMonthlyData() = runBlocking {
        var now = 1_000L
        val fake = Fake().apply {
            replies += ListenBrainzPopularityHttpResponse(200,
                """{"payload":{"range":"week","offset":0,"recordings":[
                {"recording_mbid":"$recording","listen_count":14}]}}""")
            replies += ListenBrainzPopularityHttpResponse(204, "")
        }
        val client = ListenBrainzPopularityClient(
            fake, ListenBrainzRateLimiter(nowMillis = { now }, waitMillis = { now += it }),
            nowMillis = { now },
        )
        val fresh = client.sitewideRecordings(ListenBrainzSitewideRange.WEEK)
            as ListenBrainzSitewideFetchResult.Success
        assertEquals(listOf(recording), fresh.recordings.map { it.recordingMbid })
        assertEquals(false, fresh.fromCache)
        val cached = client.sitewideRecordings(ListenBrainzSitewideRange.WEEK)
            as ListenBrainzSitewideFetchResult.Success
        assertEquals(true, cached.fromCache)
        val month = client.sitewideRecordings(ListenBrainzSitewideRange.MONTH)
            as ListenBrainzSitewideFetchResult.Success
        assertTrue(month.recordings.isEmpty())
        assertEquals(listOf("week" to 25, "month" to 25), fake.calls)
    }

    @Test fun staleWeeklySnapshotIsNotPinnedInSixHourCache() = runBlocking {
        var now = 1_800_000_000_000L
        val stale = (now - 20L * 24L * 60L * 60L * 1_000L) / 1_000L
        val updated = now / 1_000L
        val fake = Fake().apply {
            replies += ListenBrainzPopularityHttpResponse(200,
                """{"payload":{"range":"week","offset":0,"last_updated":$stale,
                "recordings":[{"recording_mbid":"$recording","listen_count":14}]}}""")
            replies += ListenBrainzPopularityHttpResponse(200,
                """{"payload":{"range":"week","offset":0,"last_updated":$updated,
                "recordings":[{"recording_mbid":"$recording","listen_count":16}]}}""")
        }
        val client = ListenBrainzPopularityClient(
            fake, ListenBrainzRateLimiter(nowMillis = { now }, waitMillis = { now += it }),
            nowMillis = { now },
        )
        val staleResult = client.sitewideRecordings()
            as ListenBrainzSitewideFetchResult.Success
        assertEquals(14L, staleResult.recordings.single().listenCount)
        // An upstream snapshot twenty days old cannot keep the weekly feed
        // unchanged for another six hours. A later request may refresh it.
        now += 16L * 60L * 1_000L
        val refreshed = client.sitewideRecordings()
            as ListenBrainzSitewideFetchResult.Success
        assertEquals(false, refreshed.fromCache)
        assertEquals(16L, refreshed.recordings.single().listenCount)
        assertEquals(2, fake.calls.size)
    }

    @Test fun noContentUsesShortNegativeTtlInsteadOfSixHours() = runBlocking {
        var now = 1_800_000_000_000L
        val fake = Fake().apply {
            replies += ListenBrainzPopularityHttpResponse(204, "")
            replies += ListenBrainzPopularityHttpResponse(200,
                """{"payload":{"range":"week","offset":0,"last_updated":${now / 1000L},
                "recordings":[{"recording_mbid":"$recording","listen_count":12}]}}""")
        }
        val client = ListenBrainzPopularityClient(
            fake, ListenBrainzRateLimiter(nowMillis = { now }, waitMillis = { now += it }),
            nowMillis = { now },
        )
        assertTrue((client.sitewideRecordings() as ListenBrainzSitewideFetchResult.Success)
            .recordings.isEmpty())
        now += 2L * 60L * 1_000L
        assertEquals(true, (client.sitewideRecordings()
            as ListenBrainzSitewideFetchResult.Success).fromCache)
        now += 14L * 60L * 1_000L
        val recovered = client.sitewideRecordings() as ListenBrainzSitewideFetchResult.Success
        assertEquals(false, recovered.fromCache)
        assertEquals(12L, recovered.recordings.single().listenCount)
        assertEquals(2, fake.calls.size)
    }

    @Test fun sitewideRequestMustBeBoundedAndFailClosedOnWrongRange() = runBlocking {
        val fake = Fake().apply {
            replies += ListenBrainzPopularityHttpResponse(200,
                """{"payload":{"range":"year","recordings":[
                {"recording_mbid":"$recording","listen_count":100}]}}""")
        }
        val client = ListenBrainzPopularityClient(
            fake, ListenBrainzRateLimiter(nowMillis = { 0L }, waitMillis = {}),
            nowMillis = { 100L }, retryDelay = {},
        )
        assertEquals(ListenBrainzSitewideFetchResult.InvalidRequest,
            client.sitewideRecordings(ListenBrainzSitewideRange.WEEK, count = 0))
        assertEquals(ListenBrainzSitewideFetchResult.InvalidRequest,
            client.sitewideRecordings(ListenBrainzSitewideRange.WEEK, count = 101))
        assertEquals(ListenBrainzSitewideFetchResult.Malformed,
            client.sitewideRecordings(ListenBrainzSitewideRange.WEEK))
        assertEquals(1, fake.calls.size)
    }

    @Test fun homeFallsBackToCumulativeWithoutChangingTheReturnedRange() = runBlocking {
        var now=1_800_000_000_000L
        val fake=Fake().apply {
            replies += ListenBrainzPopularityHttpResponse(400,"")
            replies += ListenBrainzPopularityHttpResponse(200,
                """{"payload":{"range":"all_time","offset":0,"last_updated":${now/1000},
                "recordings":[{"recording_mbid":"$recording","listen_count":100}]}}""")
        }
        val client=ListenBrainzPopularityClient(fake,
            ListenBrainzRateLimiter(nowMillis={now},waitMillis={now+=it}),nowMillis={now})
        val read=client.homeSitewideRecordings()
        assertEquals(ListenBrainzSitewideFetchResult.HttpFailure(400),read.weekly)
        val selected=read.selected as ListenBrainzSitewideFetchResult.Success
        assertEquals(ListenBrainzSitewideRange.ALL_TIME,selected.range)
        assertEquals(listOf("week" to 25,"all_time" to 25),fake.calls)
    }

    @Test fun homeDoesNotFallBackAfterExplicitAuthorizationDenial() = runBlocking {
        val fake=Fake().apply { replies+=ListenBrainzPopularityHttpResponse(403,"") }
        val client=ListenBrainzPopularityClient(fake,
            ListenBrainzRateLimiter(nowMillis={0L},waitMillis={}))
        val read=client.homeSitewideRecordings()
        assertEquals(ListenBrainzSitewideFetchResult.HttpFailure(403),read.selected)
        assertEquals(null,read.cumulative)
        assertEquals(listOf("week" to 25),fake.calls)
    }


    @Test fun weeklyDuplicatesNoLongerTriggerCumulativeFallback() = runBlocking {
        val now=1_800_000_000_000L
        val fake=Fake().apply {
            replies+=ListenBrainzPopularityHttpResponse(200,
                """{"payload":{"range":"week","offset":0,"last_updated":${now/1000},
                "recordings":[{"recording_mbid":"$recording","listen_count":30},
                {"recording_mbid":"$recording","listen_count":22}]}}""")
        }
        val client=ListenBrainzPopularityClient(fake,
            ListenBrainzRateLimiter(nowMillis={0L},waitMillis={}),nowMillis={now})
        val chart=client.homeSitewideRecordings()
        assertEquals(null,chart.cumulative)
        val week=chart.selected as ListenBrainzSitewideFetchResult.Success
        assertEquals(ListenBrainzSitewideRange.WEEK,week.range)
        assertEquals(30L,week.recordings.single().listenCount)
        assertEquals(listOf("week" to 25),fake.calls)
    }

    @Test fun weeklyArtistsUseSeparateEndpointAndCacheWithExactDeduplication() = runBlocking {
        val now=1_800_000_000_000L
        val fake=Fake().apply {
            replies+=ListenBrainzPopularityHttpResponse(200,
                """{"payload":{"range":"week","last_updated":${now/1000},"recordings":[{"recording_mbid":"$recording","listen_count":30}]}}""")
            artistReplies+=ListenBrainzPopularityHttpResponse(200,
                """{"payload":{"range":"week","last_updated":${now/1000},"artists":[
                {"artist_mbid":"$recording","listen_count":70},{"artist_mbid":"$recording","listen_count":40},
                {"artist_name":"unidentified","listen_count":999}]}}""")
        }
        val client=ListenBrainzPopularityClient(fake,ListenBrainzRateLimiter(nowMillis={0L},waitMillis={}),nowMillis={now})
        val songs=client.sitewideRecordings() as ListenBrainzSitewideFetchResult.Success
        val artists=client.weeklySitewideArtists()!!
        assertEquals(30L,songs.recordings.single().listenCount)
        assertEquals(70L,artists.artists.single().listenCount)
        assertEquals(recording,artists.artists.single().artistMbid)
        assertEquals(artists,client.weeklySitewideArtists())
        assertEquals(listOf("week" to 25),fake.calls)
        assertEquals(listOf("week" to 25),fake.artistCalls)
    }
}
