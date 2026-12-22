package com.music.aria

import com.music.aria.data.catalog.metadata.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

private suspend fun MusicBrainzShardLookupAdapter.lookup(
    recording: UUID,
    exactTag: String,
): MusicBrainzShardLookup = lookup(recording, exactTag) { true }

class MusicBrainzShardLookupAdapterTest {
    private fun id(n: Int) = UUID(0x4000L, Long.MIN_VALUE+n.toLong())
    private val recording = id(1)
    private val release = id(2)
    private val group = id(3)
    private val artist = id(4)
    private val tag = "jazz fusion"
    private val groupJson = """{"id":"$group","primary-type":"Album"}"""
    private fun recordingJson(
        rec: UUID = recording, video: String = "false", title: String = "Song",
        tags: String = """[{"name":"jazz fusion","count":3}]""",
        credits: String = """[{"name":"Artist","artist":{"id":"$artist","name":"Artist"}}]""",
        releases: String = """[{"id":"$release","status":"Official","release-group":$groupJson}]""",
    ) = """{"id":"$rec","title":"$title","video":$video,"length":180000,"isrcs":["USABC1200001"],"tags":$tags,"artist-credit":$credits,"releases":$releases}"""
    private fun releaseJson(
        rec: UUID = recording, rel: UUID = release, status: String = "Official",
        group: String = groupJson, list: String = "tracks", dataTrack: String? = null,
        extra: String = "", position: String? = "1", mediumExtra: String = "",
        trackCount: String? = "1",
    ): String {
        val dataFlag = dataTrack?.let { ",\"isDataTrack\":$it" }.orEmpty()
        val positionField = position?.let { ",\"position\":$it" }.orEmpty()
        val trackCountField = trackCount?.let { ",\"track-count\":$it" }.orEmpty()
        return """{"id":"$rel","status":"$status","release-group":$group,"media":[{"$list":[{"id":"${id(5)}","recording":{"id":"$rec"}$positionField$dataFlag$extra}]$mediumExtra$trackCountField}]}"""
    }
    private class Fixture(
        private val responses: Map<String, String>,
        private val afterRequest: (String) -> Unit = {},
    ) : MusicBrainzTransport, BoundedMusicBrainzTransport {
        val calls = mutableListOf<Pair<String,Map<String,String>>>()
        override suspend fun get(path: String, parameters: Map<String,String>, userAgent: String): String =
            error("unbounded transport forbidden")
        override suspend fun getLimited(path: String, parameters: Map<String,String>, userAgent: String, maxResponseBytes: Long): String {
            assertEquals(MUSICBRAINZ_BOUNDED_RESPONSE_MAX_BYTES,maxResponseBytes)
            calls += path to parameters
            val response = responses[path] ?: error("unexpected request $path")
            afterRequest(path)
            return response
        }
    }
    private fun adapter(f: Fixture, clock: () -> Long = { 1_800_000_000L }) =
        MusicBrainzShardLookupAdapter(authorizedMusicBrainzClient(
            f, rateLimiter=MusicBrainzRateLimiter(delayMillis={}),
        ), clock)
    private fun fixture(rec: String = recordingJson(), rel: String = releaseJson()) =
        Fixture(mapOf("recording/$recording" to rec,"release/$release" to rel))

    @Test fun exactRecordingTagAndAudioTrackAreProvedWithBoundedRequests() = runBlocking {
        val f=fixture()
        val proof=(adapter(f).lookup(recording,tag) as MusicBrainzShardLookup.Observed).proof
        assertEquals(recording,proof.recordingMbid)
        assertEquals("Song",proof.title)
        assertEquals("Artist",proof.artistDisplay)
        assertEquals(180000L,proof.recordingDurationMs)
        assertEquals("USABC1200001",proof.recordingIsrc)
        assertEquals(listOf(artist),proof.orderedArtistMbids)
        assertEquals(MusicBrainzRecordingTagEvidence(tag,3),proof.currentTag)
        assertEquals(false,proof.isVideo)
        assertEquals(release,proof.officialAudioRelease)
        assertEquals(group,proof.officialAudioReleaseGroup)
        assertEquals("Album",proof.officialAudioReleaseGroupPrimaryType)
        assertEquals(1_800_000_000L,proof.observedAtEpochSeconds)
        assertEquals(listOf("recording/$recording","release/$release"),f.calls.map{it.first})
        assertEquals("artist-credits+tags+releases+release-groups+isrcs",f.calls[0].second["inc"])
        assertEquals("recordings+release-groups+media",f.calls[1].second["inc"])
    }

    @Test fun releaseGroupIdentityComesFromTheExactVerifiedRelease() = runBlocking {
        val exactGroup=id(88)
        val rel=releaseJson(group="""{"id":"$exactGroup","primary-type":"EP"}""")
        val proof=(adapter(fixture(rel=rel)).lookup(recording,tag) as MusicBrainzShardLookup.Observed).proof
        assertEquals(release,proof.officialAudioRelease)
        assertEquals(exactGroup,proof.officialAudioReleaseGroup)
        assertEquals("EP",proof.officialAudioReleaseGroupPrimaryType)
    }

    @Test fun communityLeaseRevocationAfterRecordingStopsBeforeReleaseLookup() = runBlocking {
        var authorized = true
        val f = Fixture(
            mapOf("recording/$recording" to recordingJson(), "release/$release" to releaseJson()),
        ) { path -> if (path == "recording/$recording") authorized = false }
        assertEquals(MusicBrainzShardLookup.Unavailable,
            adapter(f).lookup(recording, tag) { authorized })
        assertEquals(listOf("recording/$recording"), f.calls.map { it.first })
    }

    @Test fun absentAmbiguousOrNonpositiveTagAndInvalidCreditDoNotRequestRelease() = runBlocking {
        for (rec in listOf(
            recordingJson(tags="[]"),
            recordingJson(title="Dance Practice"),
            recordingJson(title="Music Video Version"),
            recordingJson(tags="""[{"name":"jazz fusion rock","count":9}]"""),
            recordingJson(tags="""[{"name":"jazz fusion","count":0}]"""),
            recordingJson(tags="""[{"name":"jazz fusion","count":1},{"name":"jazz fusion","count":2}]"""),
            recordingJson(credits="""[{"artist":{"id":"$artist"}},{"artist":{"id":"invalid"}}]"""),
            recordingJson(video="null"), recordingJson(video="true"), recordingJson(video="\"false\""),
        )) {
            val f=fixture(rec)
            assertNull((adapter(f).lookup(recording,tag) as MusicBrainzShardLookup.Observed).proof.officialAudioRelease)
            assertEquals(1,f.calls.size)
        }
    }

    @Test fun dataTrackWrongRecordingBootlegAndNonAudioGroupDoNotProveAudio() = runBlocking {
        for (rel in listOf(
            releaseJson(list="data-tracks", trackCount="0"), releaseJson(rec=id(20)),
            releaseJson(status="Bootleg"), releaseJson(group="""{"id":"$group","primary-type":"Other"}"""),
            releaseJson(dataTrack="true"), releaseJson(dataTrack="null"),
            releaseJson(dataTrack="\"false\""),
        )) {
            assertNull((adapter(fixture(rel=rel)).lookup(recording,tag) as MusicBrainzShardLookup.Observed).proof.officialAudioRelease)
        }
    }

    @Test fun incompleteOrMalformedTrackListsCannotProveAbsence() = runBlocking {
        for (rel in listOf(
            releaseJson(rec=id(20), trackCount="2"),
            releaseJson(rec=id(20), trackCount=null),
            releaseJson(rec=id(20), trackCount="\"1\""),
            releaseJson(rec=id(20), position=null),
            releaseJson(rec=id(20), position="0"),
            releaseJson(rec=id(20), position="-1"),
            releaseJson(rec=id(20), position="\"1\""),
            releaseJson(mediumExtra=""","data-tracks":[{"id":"${id(5)}","position":1,"recording":{"id":"$recording"}}]"""),
            releaseJson(mediumExtra=""","pregap":{"id":"${id(5)}","position":0,"recording":{"id":"$recording"}}"""),
        )) {
            assertEquals(MusicBrainzShardLookup.Unavailable, adapter(fixture(rel=rel)).lookup(recording,tag))
        }
    }

    @Test fun exactTrackInPartialListStillProvesPositiveMembership() = runBlocking {
        val rel=releaseJson(trackCount="2")
        assertEquals(release,(adapter(fixture(rel=rel)).lookup(recording,tag) as MusicBrainzShardLookup.Observed).proof.officialAudioRelease)
    }

    @Test fun completeTrackListWithoutExactRecordingIsAConclusiveNegative() = runBlocking {
        val result=adapter(fixture(rel=releaseJson(rec=id(20),trackCount="1"))).lookup(recording,tag)
        assertTrue(result is MusicBrainzShardLookup.Observed)
        assertNull((result as MusicBrainzShardLookup.Observed).proof.officialAudioRelease)
    }

    @Test fun officialWireAudioListWithoutFlagProvesExactTrackInMixedMedium() = runBlocking {
        val rel=releaseJson(mediumExtra=""","data-tracks":[{"id":"${id(6)}","position":2,"recording":{"id":"${id(20)}"}}]""")
        assertEquals(release,(adapter(fixture(rel=rel)).lookup(recording,tag) as MusicBrainzShardLookup.Observed).proof.officialAudioRelease)
        assertEquals(release,(adapter(fixture(rel=releaseJson(dataTrack="false"))).lookup(recording,tag) as MusicBrainzShardLookup.Observed).proof.officialAudioRelease)
    }

    @Test fun mismatchedRecordingMbidIsObservedAsIdentityEvidence() = runBlocking {
        val f=fixture(rec=recordingJson(rec=id(99)))
        val proof=(adapter(f).lookup(recording,tag) as MusicBrainzShardLookup.Observed).proof
        assertEquals(id(99),proof.recordingMbid)
        assertNull(proof.officialAudioRelease)
        assertEquals(1,f.calls.size)
    }

    @Test fun malformedReleaseHintsCannotProveAbsence() = runBlocking {
        val malformed = listOf(
            """[null]""",
            """[{"id":"$release","release-group":$groupJson}]""",
            """[{"id":"invalid-mbid","status":"Official","release-group":$groupJson}]""",
        )
        for (releases in malformed) {
            val f=fixture(rec=recordingJson(releases=releases),rel=releaseJson(rec=id(20)))
            assertEquals(MusicBrainzShardLookup.Unavailable,adapter(f).lookup(recording,tag))
            assertEquals(1,f.calls.size)
        }
    }

    @Test fun incompleteReleaseHintCanBeResolvedByExactReleaseLookup() = runBlocking {
        val hints="""[{"id":"$release","status":"Official","release-group":{"id":"$group"}}]"""
        val f=fixture(rec=recordingJson(releases=hints))
        assertEquals(release,(adapter(f).lookup(recording,tag) as MusicBrainzShardLookup.Observed).proof.officialAudioRelease)
        assertEquals(2,f.calls.size)
    }

    @Test fun incompleteExactReleaseMetadataCannotProveAbsence() = runBlocking {
        for (rel in listOf(
            releaseJson(status=""),
            releaseJson(group="""{"id":"$group"}"""),
            releaseJson(group="""{"id":"invalid-mbid","primary-type":"Album"}"""),
        )) {
            assertEquals(MusicBrainzShardLookup.Unavailable,adapter(fixture(rel=rel)).lookup(recording,tag))
        }
    }

    @Test fun malformedPayloadAndMissingMediaAreUnavailable() = runBlocking {
        for (f in listOf(fixture(rec="not json"),
            fixture(rel=releaseJson(rel=id(99))),fixture(rel="""{"id":"$release","status":"Official","release-group":$groupJson}"""))) {
            assertEquals(MusicBrainzShardLookup.Unavailable,adapter(f).lookup(recording,tag))
        }
    }

    @Test fun missingProofAtBoundedReleaseLimitIsPartialNotNegative() = runBlocking {
        val releases=(2..6).joinToString(",","[","]") { n ->
            """{"id":"${id(n)}","status":"Official","release-group":$groupJson}"""
        }
        val f=Fixture(mapOf("recording/$recording" to recordingJson(releases=releases),
            "release/${id(2)}" to releaseJson(list="data-tracks"),
            "release/${id(3)}" to releaseJson(rel=id(3),list="data-tracks")))
        assertEquals(MusicBrainzShardLookup.Unavailable,adapter(f).lookup(recording,tag))
        assertEquals(3,f.calls.size)
    }

    @Test fun orderedArtistCreditsPreserveJoinPhraseForDisplay() = runBlocking {
        val second=id(9)
        val credits="""[
            {"name":"Artist One","artist":{"id":"$artist","name":"Artist One"},"joinphrase":" & "},
            {"name":"Artist Two","artist":{"id":"$second","name":"Artist Two"}}
        ]"""
        val f=fixture(rec=recordingJson(credits=credits))
        val proof=(adapter(f).lookup(recording,tag) as MusicBrainzShardLookup.Observed).proof
        assertEquals(listOf(artist,second),proof.orderedArtistMbids)
        assertEquals("Artist One & Artist Two",proof.artistDisplay)
    }


    @Test fun blankCreditedNameFallsBackToCanonicalArtistName() = runBlocking {
        val credits="""[{"name":"","artist":{"id":"$artist","name":"Artist"}}]"""
        val f=fixture(rec=recordingJson(credits=credits))
        val proof=(adapter(f).lookup(recording,tag) as MusicBrainzShardLookup.Observed).proof
        assertEquals(listOf(artist),proof.orderedArtistMbids)
        assertEquals("Artist",proof.artistDisplay)
        assertEquals(release,proof.officialAudioRelease)
    }

}
