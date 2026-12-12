package com.music.aria

import com.music.aria.data.catalog.metadata.MusicBrainzArtistHit
import com.music.aria.data.catalog.metadata.publicMusicBrainzArtistRows
import com.music.aria.data.catalog.metadata.publicMusicBrainzWorkMatches
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearch
import com.music.aria.data.catalog.metadata.MusicBrainzReleaseGroupHit
import com.music.aria.data.catalog.metadata.isCuratedMusicBrainzReleaseGroup
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearchResult
import com.music.aria.data.catalog.metadata.MusicBrainzClient
import com.music.aria.data.catalog.metadata.MusicBrainzTransport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicBrainzCatalogSearchTest {
    @Test fun workLandingRetainsRawCursorWhileRankingExactMatchBeyondSmallPage() = runBlocking {
        val target = "99999999-9999-4999-8999-999999999999"
        val raw = (1..49).map { index ->
            val id = "00000000-0000-4000-8000-${index.toString().padStart(12, '0')}"
            """{"id":"$id","title":"Unrelated $index","primary-type":"Album","artist-credit":[{"name":"Other"}]}"""
        } + """{"id":"$target","title":"Exact Work","primary-type":"Album","artist-credit":[{"name":"Artist"}]}"""
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>, userAgent: String): String {
                    assertEquals("50", parameters["limit"])
                    assertEquals("0", parameters["offset"])
                    return """{"count":100,"offset":0,"release-groups":[${raw.joinToString(",")}]}"""
                }
            },
        ))
        val result = source.searchReleaseGroups("Artist Exact Work",
            com.music.aria.data.catalog.metadata.MUSICBRAINZ_PUBLIC_WORK_LANDING_LIMIT)
            as MusicBrainzCatalogSearchResult.Success
        assertEquals(target, result.page.items.first().musicBrainzId)
        assertEquals(50, result.page.consumedCount)
        assertEquals(0, result.page.offset)
        assertEquals(100, result.page.total)
    }

    @Test fun exactTitleCreditRankingIsStableAndPreservesRawPageCursor() = runBlocking {
        val one = "11111111-1111-4111-8111-111111111111"
        val two = "22222222-2222-4222-8222-222222222222"
        val three = "33333333-3333-4333-8333-333333333333"
        val four = "44444444-4444-4444-8444-444444444444"
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>,
                    userAgent: String): String =
                    """{"count":30,"offset":0,"recordings":[
                        {"id":"$one","title":"Song","artist-credit":[{"name":"Other"}]},
                        {"id":"$two","title":"Song (Live)","artist-credit":[{"name":"Beyoncé"}]},
                        {"id":"$three","title":"Song","artist-credit":[{"name":"Beyoncé"}]},
                        {"id":"$four","title":"Song","artist-credit":[{"name":"Beyoncé"}]},
                        {}
                    ]}"""
            },
        ))
        for (term in listOf("Song Beyonce", "Beyonce Song")) {
            val page = (source.searchRecordings(term, limit = 5)
                as MusicBrainzCatalogSearchResult.Success).page
            assertEquals(listOf(three, four, one, two), page.items.map { it.musicBrainzId })
            assertEquals(5, page.consumedCount)
            assertEquals(5, page.nextOffset)
        }
    }

    @Test fun releaseGroupSearchRetainsDistinctValidLinkedEditionIds() = runBlocking {
        val id = "11111111-1111-4111-8111-111111111111"
        val linked = "22222222-2222-4222-8222-222222222222"
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>,
                    userAgent: String): String =
                    """{"count":1,"offset":0,"release-groups":[
                        {"id":"$id","title":"Work","primary-type":"Album",
                         "artist-credit":[{"name":"Artist"}],
                         "releases":[{"id":"$linked"},{"id":"$linked"},{"id":"invalid"},{}]}
                    ]}"""
            },
        ))
        val result = source.searchReleaseGroups("Work") as MusicBrainzCatalogSearchResult.Success
        assertEquals(setOf(linked), result.page.items.single().searchLinkedReleaseMbids)
        assertEquals(1, result.page.consumedCount)
    }

    @Test fun publicSearchAdmissionKeepsLiteralNamesakesAndRequiresBothCompoundFields() {
        val artists = listOf(
            MusicBrainzArtistHit("a", "Example", null, null),
            MusicBrainzArtistHit("b", "EXAMPLE", null, null),
            MusicBrainzArtistHit("c", "Example Tribute", null, null),
            MusicBrainzArtistHit("d", "Unrelated", null, null),
        )
        assertEquals(listOf("a", "b"), publicMusicBrainzArtistRows("Example", artists).map { it.musicBrainzId })
        assertEquals(listOf("a", "b"), publicMusicBrainzArtistRows("Example (2)", artists).map { it.musicBrainzId })
        assertEquals(listOf("c"), publicMusicBrainzArtistRows("Example", artists.drop(2))
            .map { it.musicBrainzId })
        assertTrue(publicMusicBrainzWorkMatches("Work Artist", "Work (Live)", "Artist"))
        assertTrue(publicMusicBrainzWorkMatches("Artist Work", "Work 1988", "Artist"))
        assertFalse(publicMusicBrainzWorkMatches("Work Artist", "Work", "Other"))
        assertFalse(publicMusicBrainzWorkMatches("Work Artist", "Artist", "Artist"))
        assertFalse(publicMusicBrainzWorkMatches("Hello", "Hello, Hello, Hello", "Other"))
        assertTrue(publicMusicBrainzWorkMatches("Hello", "Hello Again", "Other"))
        assertTrue(publicMusicBrainzWorkMatches("Artist", "Unrelated title", "Artist"))
    }

    @Test fun publicArtistProjectionRetainsRawCursorAndDoesNotAlterIndependentSearch() = runBlocking {
        val first = "11111111-1111-4111-8111-111111111111"
        val second = "22222222-2222-4222-8222-222222222222"
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>,
                    userAgent: String): String =
                    """{"count":50,"offset":0,"artists":[
                        {"id":"$first","name":"Example"},{"id":"$second","name":"Unrelated"}
                    ]}"""
            },
        ))
        val raw = source.searchArtists("Example") as MusicBrainzCatalogSearchResult.Success
        val display = source.searchPublicArtists("Example") as MusicBrainzCatalogSearchResult.Success
        assertEquals(2, raw.page.items.size)
        assertEquals(listOf(first), display.page.items.map { it.musicBrainzId })
        assertEquals(2, display.page.consumedCount)
        assertEquals(2, display.page.nextOffset)
    }

    @Test fun ambiguousArtistLandingUsesDistinctSourceWorksButKeepsAllNativeIdentities() = runBlocking {
        val first = "11111111-1111-4111-8111-111111111111"
        val supported = "22222222-2222-4222-8222-222222222222"
        val foreign = "33333333-3333-4333-8333-333333333333"
        val release = "44444444-4444-4444-8444-444444444444"
        val calls = mutableListOf<Map<String, String>>()
        fun group(index: Int, title: String, artist: String, name: String = "Example"): String {
            val groupId = "00000000-0000-4000-8000-" + index.toString().padStart(12,'0')
            return """{"id":"$groupId","title":"$title","primary-type":"Album","artist-credit":[{"name":"$name","artist":{"id":"$artist"}}],"releases":[{"id":"$release"}]}"""
        }
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>, userAgent: String): String {
                    calls += parameters
                    return if (parameters["dismax"] == "false") {
                        val groups = listOf(group(1,"Repeated",first),group(2,"Repeated",first),
                            group(3,"Repeated",first),group(4,"First work",supported),
                            group(5,"Second work",supported),group(6,"Other",foreign),
                            group(7,"Wrong credit",first,"Other")).joinToString(",")
                        """{"count":7,"offset":0,"release-groups":[$groups]}"""
                    } else {
                        val offset = parameters["offset"]
                        """{"count":30,"offset":$offset,"artists":[
                            {"id":"$first","name":"Example"},{"id":"$supported","name":"Example"}]}"""
                    }
                }
            },
        ))
        val result = source.searchPublicArtists("Example") as MusicBrainzCatalogSearchResult.Success
        assertEquals(listOf(supported, first), result.page.items.map { it.musicBrainzId })
        assertEquals(2, result.page.nextOffset)
        assertEquals(2, calls.size)
        assertEquals("artist:\"Example\"", calls[1]["query"])
        assertEquals("50", calls[1]["limit"])
        val continuation = source.searchPublicArtists("Example", offset = 2) as MusicBrainzCatalogSearchResult.Success
        assertEquals(listOf(first, supported), continuation.page.items.map { it.musicBrainzId })
        assertEquals(3, calls.size)
    }

    @Test fun artistEvidenceCannotMoveNativeLeaderAcrossSeveralNamesakes() {
        val ids = (1..10).toList()
        val ranked = com.music.aria.data.catalog.metadata.boundedNativeArtistEvidenceOrder(ids) {
            if (it in 5..10) 3 else 0
        }
        assertEquals(1, ranked.first())
        assertEquals(ids.toSet(), ranked.toSet())
        assertTrue(ids.all { kotlin.math.abs(ranked.indexOf(it) - ids.indexOf(it)) <= 1 })
        assertEquals(ids, com.music.aria.data.catalog.metadata.boundedNativeArtistEvidenceOrder(ids) { 1 })
    }

    @Test fun trackLandingDiversifiesVisualFamiliesWithoutDeletingRecordings() {
        val repeated = (1..7).map {
            com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit(
                "recording-$it", "Song", "Artist", 180000L,
                hasOfficialAudioRelease = true,
            ).also { hit -> hit.artistCreditMbids = listOf("artist-a") }
        }
        val alternate = repeated.first().copy(musicBrainzId = "live", title = "Song (Live)")
            .also { it.artistCreditMbids = listOf("artist-a") }
        val namesake = repeated.first().copy(musicBrainzId = "other")
            .also { it.artistCreditMbids = listOf("artist-b") }
        val unknown = repeated.first().copy(musicBrainzId = "unknown")
        val original = repeated + listOf(alternate, namesake, unknown)
        val visible = com.music.aria.data.catalog.metadata.publicMusicBrainzRecordingRows("Song", original)
        assertEquals(listOf("recording-1", "recording-2", "live", "other", "unknown"),
            visible.take(5).map { it.musicBrainzId })
        assertEquals(original.map { it.musicBrainzId }.toSet(), visible.map { it.musicBrainzId }.toSet())
        assertEquals(original, com.music.aria.data.catalog.metadata.publicMusicBrainzRecordingRows(
            "Song", original, diversify = false))
    }

    @Test fun exactArtistIdAndTitleCorroborationIsBoundedAndQuotesLiteralTitle() = runBlocking {
        val id = "11111111-1111-4111-8111-111111111111"
        val calls = mutableListOf<Map<String, String>>()
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>,
                    userAgent: String): String {
                    assertEquals("release-group", path)
                    calls += parameters
                    return """{"count":0,"offset":0,"release-groups":[]}"""
                }
            },
        ))
        assertTrue(source.searchReleaseGroupsForArtistMbidAndTitle(id, "Work") is MusicBrainzCatalogSearchResult.Success)
        assertEquals("arid:$id AND releasegroup:\"Work\"", calls.single()["query"])
        assertEquals("12", calls.single()["limit"])
        assertEquals("false", calls.single()["dismax"])
        assertTrue(source.searchReleaseGroupsForArtistMbidAndTitle("invalid", "Work") is MusicBrainzCatalogSearchResult.Failure)
        assertEquals(1, calls.size)
    }

    @Test fun exactReleaseGroupCorroborationUsesQuotedSourceFieldsAndBoundedLimit() = runBlocking {
        val calls = mutableListOf<Map<String, String>>()
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>,
                    userAgent: String): String {
                    assertEquals("release-group", path)
                    calls += parameters
                    return """{"count":0,"offset":0,"release-groups":[]}"""
                }
            },
        ))
        assertTrue(source.searchReleaseGroupsForTitleArtist("Work", "Artist") is MusicBrainzCatalogSearchResult.Success)
        assertEquals("releasegroup:\"Work\" AND artist:\"Artist\"", calls.single()["query"])
        assertEquals("false", calls.single()["dismax"])
        assertEquals("12", calls.single()["limit"])
        assertTrue(source.searchReleaseGroupsForTitleArtist("Work", "Artist", 13) is MusicBrainzCatalogSearchResult.Failure)
        assertEquals(1, calls.size)
    }

    @Test fun weakReleaseGroupLandingProbesExactWorkAndKeepsOriginalOffsets() = runBlocking {
        val wrong = "11111111-1111-4111-8111-111111111111"
        val target = "22222222-2222-4222-8222-222222222222"
        val other = "33333333-3333-4333-8333-333333333333"
        val requests = mutableListOf<Map<String, String>>()
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>,
                    userAgent: String): String {
                    requests += parameters
                    assertEquals("release-group", path)
                    val offset = parameters["offset"]
                    return if (parameters["dismax"] == "false") {
                        """{"count":2,"offset":0,"release-groups":[
                            {"id":"$target","title":"Exact Work","primary-type":"Single","artist-credit":[{"name":"Artist"}]},
                            {"id":"$other","title":"Exact Work","primary-type":"Other","artist-credit":[{"name":"Artist"}]}
                        ]}"""
                    } else """{"count":90,"offset":$offset,"release-groups":[
                        {"id":"$wrong","title":"Wrong Work","primary-type":"Album","artist-credit":[{"name":"Artist"}]}
                    ]}"""
                }
            },
        ))
        val result = source.searchReleaseGroups("Exact Work Artist", 50, recoverWeakLanding = true) as MusicBrainzCatalogSearchResult.Success
        assertEquals(listOf(target, wrong), result.page.items.map { it.musicBrainzId })
        assertEquals(1, result.page.consumedCount)
        assertEquals(1, result.page.nextOffset)
        assertEquals(2, requests.size)
        assertEquals("releasegroup:\"exact work\" AND artist:\"artist\"", requests[1]["query"])
        assertEquals("12", requests[1]["limit"])
        source.searchReleaseGroups("Exact Work Artist", 50, offset = 1, recoverWeakLanding = true)
        assertEquals(3, requests.size)
        // Capacity/batch reads are strictly one upstream page even if a caller
        // requests a larger limit or the initial response is all weak matches.
        val batch = source.searchReleaseGroups("Exact Work Artist", 100)
            as MusicBrainzCatalogSearchResult.Success
        assertEquals(listOf(wrong), batch.page.items.map { it.musicBrainzId })
        assertEquals(4, requests.size)
        source.searchReleaseGroups("Exact Work Artist", 50)
        assertEquals(5, requests.size)
        source.searchReleaseGroups("Exact Work Artist", 100, recoverWeakLanding = true)
        assertEquals(6, requests.size)
    }

    @Test fun weakRecordingLandingUsesOneFieldedProbeAndPreservesOriginalCursor() = runBlocking {
        val wrong = "11111111-1111-4111-8111-111111111111"
        val target = "22222222-2222-4222-8222-222222222222"
        val release = "33333333-3333-4333-8333-333333333333"
        val calls = mutableListOf<Map<String, String>>()
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>,
                    userAgent: String): String {
                    calls += parameters
                    val offset = parameters["offset"]
                    return if (parameters["dismax"] == "false") {
                        """{"count":2,"offset":0,"recordings":[
                            {"id":"$target","title":"Exact Work","artist-credit":[{"name":"Artist"}],
                             "releases":[{"id":"$release","status":"Official","release-group":{"primary-type":"Album"}}]},
                            {"id":"$wrong","title":"Other Work","artist-credit":[{"name":"Other"}]}
                        ]}"""
                    } else """{"count":90,"offset":$offset,"recordings":[
                        {"id":"$wrong","title":"Wrong Work","artist-credit":[{"name":"Artist"}]}
                    ]}"""
                }
            },
        ))
        val result = source.searchRecordings("Exact Work Artist", 50, recoverWeakLanding = true) as MusicBrainzCatalogSearchResult.Success
        assertEquals(listOf(target, wrong), result.page.items.map { it.musicBrainzId })
        assertEquals(1, result.page.consumedCount)
        assertEquals(1, result.page.nextOffset)
        assertEquals(2, calls.size)
        assertEquals("false", calls[1]["dismax"])
        assertEquals("recording:\"exact work\" AND artist:\"artist\" AND status:official", calls[1]["query"])
        assertEquals("12", calls[1]["limit"])
        source.searchRecordings("Exact Work Artist", 50, offset = 1, recoverWeakLanding = true)
        assertEquals(3, calls.size)
        val batch = source.searchRecordings("Exact Work Artist", 100)
            as MusicBrainzCatalogSearchResult.Success
        assertEquals(listOf(wrong), batch.page.items.map { it.musicBrainzId })
        assertEquals(4, calls.size)
        source.searchRecordings("Exact Work Artist", 50)
        assertEquals(5, calls.size)
        source.searchRecordings("Exact Work Artist", 100, recoverWeakLanding = true)
        assertEquals(6, calls.size)
    }

    @Test fun ambiguousTitleRecoveryUsesOneBroaderFieldProbeAndOfficialAudioEvidence() = runBlocking {
        val wrong = "11111111-1111-4111-8111-111111111111"
        val first = "22222222-2222-4222-8222-222222222222"
        val supported = "33333333-3333-4333-8333-333333333333"
        val releaseA = "44444444-4444-4444-8444-444444444444"
        val releaseB = "55555555-5555-4555-8555-555555555555"
        val calls = mutableListOf<Map<String, String>>()
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>,
                    userAgent: String): String {
                    calls += parameters
                    return if (parameters["dismax"] == "false") {
                        """{"count":2,"offset":0,"recordings":[
                            {"id":"$first","title":"Work","artist-credit":[{"name":"First"}],
                             "releases":[{"id":"$releaseA","status":"Official","release-group":{"primary-type":"Album"}}]},
                            {"id":"$supported","title":"Work","artist-credit":[{"name":"Second"}],
                             "releases":[{"id":"$releaseA","status":"Official","release-group":{"primary-type":"Album"}},
                                         {"id":"$releaseB","status":"Official","release-group":{"primary-type":"Single"}},
                                         {"id":"$releaseB","status":"Official","release-group":{"primary-type":"Single"}}]}
                        ]}"""
                    } else """{"count":90,"offset":0,"recordings":[
                        {"id":"$wrong","title":"Other Work","artist-credit":[{"name":"Artist"}]}
                    ]}"""
                }
            },
        ))
        val result = source.searchRecordings("Work", 50, recoverWeakLanding = true)
            as MusicBrainzCatalogSearchResult.Success
        assertEquals(listOf(supported, first, wrong), result.page.items.map { it.musicBrainzId })
        assertEquals(2, result.page.items.first().searchOfficialAudioReleaseMbids.size)
        assertEquals(1, result.page.nextOffset)
        assertEquals(2, calls.size)
        assertEquals("100", calls[1]["limit"])
        assertEquals("recording:\"Work\" AND status:official", calls[1]["query"])
    }

    @Test fun emptyLiteralRecordingLandingUsesOneNarrowAudioProbeAfterBroadFailure() = runBlocking {
        val id = "11111111-1111-4111-8111-111111111111"
        val other = "22222222-2222-4222-8222-222222222222"
        val release = "33333333-3333-4333-8333-333333333333"
        val calls = mutableListOf<Map<String, String>>()
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>, userAgent: String): String {
                    calls += parameters
                    return when {
                        parameters["query"].orEmpty().contains("primarytype:album") ->
                            """{"count":2,"offset":0,"recordings":[
                                {"id":"$id","title":"Work","artist-credit":[{"name":"First"}],
                                 "releases":[{"id":"$release","status":"Official","release-group":{"primary-type":"Album"}}]},
                                {"id":"$other","title":"Work","artist-credit":[{"name":"Second"}],
                                 "releases":[{"id":"$release","status":"Bootleg","release-group":{"primary-type":"Album"}}]}]}"""
                        parameters["dismax"] == "false" -> "invalid JSON"
                        else -> """{"count":70,"offset":0,"recordings":[{"id":"$other","title":"Different","artist-credit":[{"name":"Second"}]}]}"""
                    }
                }
            },
        ))
        val page = (source.searchRecordings("Work", 50, recoverWeakLanding = true)
            as MusicBrainzCatalogSearchResult.Success).page
        assertEquals(listOf(id, other), page.items.map { it.musicBrainzId })
        assertEquals(1, page.nextOffset)
        assertEquals(3, calls.size)
        assertEquals("100", calls[1]["limit"])
        assertEquals("50", calls[2]["limit"])
        assertEquals("recording:\"Work\" AND status:official AND (primarytype:album OR primarytype:single OR primarytype:ep)", calls[2]["query"])
        val diagnostic = checkNotNull(page.recordingRecovery)
        assertEquals(com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearchFailure.MALFORMED_RESPONSE,
            diagnostic.primaryFailure)
        assertTrue(diagnostic.audioProbeAttempted)
        assertEquals(2, diagnostic.audioProbeRows)
        assertEquals(1, diagnostic.admitted)
    }

    @Test fun sameNameArtistScopeRequiresAnUnambiguousSourceIdentity() {
        val artist = com.music.aria.data.catalog.metadata.MusicBrainzArtistHit(
            "11111111-1111-4111-8111-111111111111", "Beyoncé", null, null)
        val other = artist.copy(musicBrainzId = "22222222-2222-4222-8222-222222222222")
        assertEquals(artist.musicBrainzId, com.music.aria.data.catalog.metadata
            .musicBrainzUnambiguousArtistScope("Beyonce", listOf(artist, artist)))
        assertEquals(null, com.music.aria.data.catalog.metadata
            .musicBrainzUnambiguousArtistScope("Beyonce", listOf(artist, other)))
        assertEquals(null, com.music.aria.data.catalog.metadata
            .musicBrainzUnambiguousArtistScope("Beyonce Song", listOf(artist)))
    }

    @Test fun searchRejectsWrongCursorAndOversizedPageWithoutAdvancing() = runBlocking {
        var body = """{"count":20,"offset":0,"artists":[]}"""
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>,
                    userAgent: String): String {
                    assertEquals("5", parameters["offset"])
                    return body
                }
            },
        ))
        val wrong = source.searchArtists("Artist", limit = 1, offset = 5)
        assertEquals(MusicBrainzCatalogSearchResult.Failure(
            com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearchFailure.MALFORMED_RESPONSE
        ), wrong)
        body = """{"count":20,"offset":5,"artists":[{},{}]}"""
        assertTrue(source.searchArtists("Artist", limit = 1, offset = 5)
            is MusicBrainzCatalogSearchResult.Failure)
        body = """{"count":20,"offset":5,"artists":[{}]}"""
        val valid = source.searchArtists("Artist", limit = 1, offset = 5)
            as MusicBrainzCatalogSearchResult.Success
        assertEquals(6, valid.page.nextOffset)
        assertTrue(valid.page.items.isEmpty())
    }

    @Test fun titleArtistEditionSearchUsesDocumentedLuceneFieldsSafely() = runBlocking {
        val calls = mutableListOf<Map<String, String>>()
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>,
                    userAgent: String): String {
                    assertEquals("release", path)
                    calls += parameters
                    return """{"count":0,"offset":0,"releases":[]}"""
                }
            },
        ))
        assertTrue(source.searchOfficialReleasesForTitleArtist(
            "SUPER REAL ME", "ILLIT", limit = 12,
        ) is MusicBrainzCatalogSearchResult.Success)
        assertEquals(
            """release:"SUPER REAL ME" AND artist:"ILLIT" AND status:official""",
            calls.single()["query"],
        )
        assertEquals("false", calls.single()["dismax"])
        assertEquals("12", calls.single()["limit"])
        assertTrue(source.searchOfficialReleasesForTitleArtist(
            "Album", "Test\" OR arid:*", limit = 12,
        ) is MusicBrainzCatalogSearchResult.Success)
        assertTrue(calls.last()["query"].orEmpty().contains(
            """artist:"Test\" OR arid:*" AND status:official""",
        ))
        assertTrue(source.searchOfficialReleasesForTitleArtist(
            "Album\nAnother", "ILLIT",
        ) is MusicBrainzCatalogSearchResult.Failure)
        assertTrue(source.searchOfficialReleasesForTitleArtist(
            "Album", "ILLIT", limit = 500,
        ) is MusicBrainzCatalogSearchResult.Failure)
        assertEquals(2, calls.size)
    }

    @Test fun editionBarcodeAndTitleArtistQueriesCarryRawMusicBrainzOffsets() =
        runBlocking {
            val requests = mutableListOf<Map<String, String>>()
            val search = MusicBrainzCatalogSearch(MusicBrainzClient(
                transport = object : MusicBrainzTransport {
                    override suspend fun get(
                        path: String, parameters: Map<String, String>, userAgent: String,
                    ): String {
                        assertEquals("release", path)
                        requests += parameters
                        return """{"count":30,"offset":12,"releases":[]}"""
                    }
                },
            ))
            assertTrue(search.searchReleasesByBarcode(
                "8801234567890", limit = 12, offset = 12,
            ) is MusicBrainzCatalogSearchResult.Success)
            assertTrue(search.searchOfficialReleasesForTitleArtist(
                "SUPER REAL ME", "ILLIT", limit = 12, offset = 12,
            ) is MusicBrainzCatalogSearchResult.Success)
            assertEquals(listOf("12", "12"), requests.map { it["offset"] })
            assertEquals("barcode:8801234567890", requests[0]["query"])
            assertEquals(
                """release:"SUPER REAL ME" AND artist:"ILLIT" AND status:official""",
                requests[1]["query"],
            )
            assertEquals(listOf("false", "false"), requests.map { it["dismax"] })
            assertTrue(search.searchOfficialReleasesForTitleArtist(
                "Album", "ILLIT", offset = -1,
            ) is MusicBrainzCatalogSearchResult.Failure)
            assertTrue(search.searchReleasesByBarcode(
                "8801234567890", offset = -1,
            ) is MusicBrainzCatalogSearchResult.Failure)
            assertEquals(2, requests.size)
        }

    @Test fun barcodeEditionSearchUsesExactFieldAndRejectsUnsafeQueries() = runBlocking {
        val calls = mutableListOf<Pair<String, Map<String, String>>>()
        val search = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>,
                    userAgent: String): String {
                    calls += path to parameters
                    return """{"count":1,"offset":0,"releases":[
                        {"id":"541adf5a-48d4-4f7b-a7bb-afd3cea5af27",
                         "title":"SUPER REAL ME","status":"Official",
                         "artist-credit":[{"name":"ILLIT",
                             "artist":{"id":"11111111-1111-4111-8111-111111111111"}}],
                         "release-group":{"id":"529f87a1-1081-48a4-8ee1-3c08de229858",
                             "primary-type":"EP"}}]}"""
                }
            },
        ))
        assertTrue(search.searchReleasesByBarcode("8801234567890", limit = 12)
            is MusicBrainzCatalogSearchResult.Success)
        assertEquals("release", calls.single().first)
        assertEquals("barcode:8801234567890", calls.single().second["query"])
        assertEquals("false", calls.single().second["dismax"])
        assertEquals("12", calls.single().second["limit"])
        assertTrue(search.searchReleasesByBarcode("123 OR arid:*")
            is MusicBrainzCatalogSearchResult.Failure)
        assertTrue(search.searchReleasesByBarcode("000")
            is MusicBrainzCatalogSearchResult.Failure)
        assertEquals(1, calls.size)
    }

    @Test fun groupAndEditionArtistIdentityMustSurviveSearchParsing() = runBlocking {
        val lead = "11111111-1111-4111-8111-111111111111"
        val guest = "22222222-2222-4222-8222-222222222222"
        val search = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(
                    path: String, parameters: Map<String, String>, userAgent: String,
                ): String = when (path) {
                    "release-group" -> """{"count":2,"offset":0,"release-groups":[
                        {"id":"33333333-3333-4333-8333-333333333333",
                         "title":"Short artist alias","primary-type":"Single",
                         "artist-credit":[{"name":"IU","artist":{"id":"$lead","name":"IU"}},
                             {"name":"Guest","joinphrase":" feat. ",
                              "artist":{"id":"$guest","name":"Guest"}}]},
                        {"id":"44444444-4444-4444-8444-444444444444",
                         "title":"Incomplete guest","primary-type":"EP",
                         "artist-credit":[{"name":"IU","artist":{"id":"$lead"}},
                             {"name":"Other artist","artist":{"name":"Other artist"}}]}
                    ]}"""
                    "release" -> """{"count":1,"offset":0,"releases":[
                        {"id":"55555555-5555-4555-8555-555555555555",
                         "title":"Short artist alias","status":"Official",
                         "release-group":{"id":"33333333-3333-4333-8333-333333333333",
                             "primary-type":"Single"},
                         "artist-credit":[{"name":"IU",
                             "artist":{"id":"$guest","name":"IU"}}]}
                    ]}"""
                    else -> error("Unexpected endpoint: $path")
                }
            },
        ))
        val groups = (search.searchReleaseGroups("alias") as
            MusicBrainzCatalogSearchResult.Success<
                com.music.aria.data.catalog.metadata.MusicBrainzReleaseGroupHit
            >).page.items
        val editions = (search.searchReleases("alias") as
            MusicBrainzCatalogSearchResult.Success<
                com.music.aria.data.catalog.metadata.MusicBrainzReleaseHit
            >).page.items
        assertEquals(listOf(lead, guest), groups[0].artistCreditMbids)
        // One incomplete artist-credit makes the whole identity uncertain.
        assertEquals(null, groups[1].artistCreditMbids)
        assertEquals(listOf(guest), editions.single().artistCreditMbids)
        assertEquals("IU", editions.single().artistDisplay)
    }

    @Test fun recentEditorialPaginationAdvancesByRawRowsNotAcceptedReleaseGroups() = runBlocking {
        val observed = mutableListOf<Map<String, String>>()
        val id = "11111111-1111-4111-8111-111111111111"
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(
                    path: String, parameters: Map<String, String>, userAgent: String,
                ): String {
                    assertEquals("release-group", path)
                    observed += parameters
                    return """{"count":200,"offset":100,"release-groups":[
                        {"id":"bad-id","title":"Unverifiable"},
                        {"id":"$id","title":"Verified album","primary-type":"Album",
                            "first-release-date":"2026-11-11",
                            "artist-credit":[{"name":"Artist"}]},
                        {"id":"$id","title":"Verified album","primary-type":"Album",
                            "first-release-date":"2026-11-11",
                            "artist-credit":[{"name":"Artist"}]}
                    ]}"""
                }
            },
        ))
        val result = source.searchRecentReleaseGroups(
            "2026-10-01", "2026-11-23", limit = 25, offset = 100,
        )
        val page = (result as MusicBrainzCatalogSearchResult.Success<
            MusicBrainzReleaseGroupHit>).page
        assertEquals(3, page.consumedCount)
        assertEquals(listOf(id), page.items.map { it.musicBrainzId })
        assertEquals(100, page.offset)
        assertEquals(103, page.nextOffset)
        assertEquals("100", observed.single()["offset"])
        assertEquals("25", observed.single()["limit"])
        assertEquals("false", observed.single()["dismax"])
        assertTrue(observed.single()["query"].orEmpty().contains(
            "firstreleasedate:[2026-10-01 TO 2026-11-23]"))
    }

    @Test
    fun worldwideReleasesAndGenreUseFieldedQueriesNotLocalIndex() = runBlocking {
        val calls = mutableListOf<Pair<String, Map<String, String>>>()
        val search = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(
                    path: String, parameters: Map<String, String>, userAgent: String,
                ): String {
                    calls.add(path to parameters)
                    return """{"count":1,"offset":0,"release-groups":[
                        {"id":"03f3f1f2-12a4-4e47-9d52-459ee4a4f0ce",
                         "title":"Public release","primary-type":"Album",
                         "first-release-date":"2026-11-01",
                         "artist-credit":[{"name":"Artist"}]}
                    ]}"""
                }
            },
        ))
        assertTrue(search.searchRecentReleaseGroups("2026-10-01", "2026-11-05")
            is MusicBrainzCatalogSearchResult.Success)
        assertTrue(search.searchReleaseGroupsForTag("k-pop")
            is MusicBrainzCatalogSearchResult.Success)
        assertTrue(search.searchReleaseGroupsForTag("hip-hop")
            is MusicBrainzCatalogSearchResult.Success)
        assertTrue(search.searchReleaseGroupsForTag("rnb")
            is MusicBrainzCatalogSearchResult.Success)
        assertTrue(search.searchRecentReleaseGroupsForTag(
            "hip-hop", "2026-10-01", "2026-11-05",
        ) is MusicBrainzCatalogSearchResult.Success)
        assertEquals(5, calls.size)
        assertTrue(calls.all { it.first == "release-group" &&
            it.second["dismax"] == "false" })
        assertTrue(calls[0].second["query"].orEmpty().contains(
            "firstreleasedate:[2026-10-01 TO 2026-11-05]"))
        assertTrue(calls[1].second["query"].orEmpty().contains("tag:\"k-pop\""))
        assertTrue(calls[2].second["query"].orEmpty().contains("tag:\"hip hop\""))
        assertTrue(calls[3].second["query"].orEmpty().contains("tag:\"r&b\""))
        assertTrue(calls[4].second["query"].orEmpty().contains("tag:\"hip hop\""))
        assertTrue(calls[4].second["query"].orEmpty().contains(
            "firstreleasedate:[2026-10-01 TO 2026-11-05]"))
    }

    @Test fun verifiedMultiwordGenreTagsUseQuotedFieldedQueriesWithoutLuceneInjection() = runBlocking {
        val requests = mutableListOf<String>()
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(
                    path: String, parameters: Map<String, String>, userAgent: String,
                ): String {
                    requests += parameters["query"].orEmpty()
                    return """{"count":0,"offset":0,"release-groups":[]}"""
                }
            },
        ))
        assertTrue(source.searchReleaseGroupsForTag("death metal")
            is MusicBrainzCatalogSearchResult.Success)
        assertTrue(source.searchRecentReleaseGroupsForTag(
            "jazz fusion", "2026-01-01", "2026-11-22",
        ) is MusicBrainzCatalogSearchResult.Success)
        assertTrue(source.searchAlbumReleaseGroupsForTag("contemporary r&b")
            is MusicBrainzCatalogSearchResult.Success)
        assertTrue(requests[0].contains("tag:\"death metal\""))
        assertTrue(requests[1].contains("tag:\"jazz fusion\""))
        assertTrue(requests[2].contains("tag:\"contemporary r&b\""))
        assertTrue(source.searchReleaseGroupsForTag("metal\" OR artist:*")
            is MusicBrainzCatalogSearchResult.Failure)
        assertTrue(source.searchAlbumReleaseGroupsForTag("death metal AND type:album")
            is MusicBrainzCatalogSearchResult.Failure)
        assertEquals(3, requests.size)
    }

    @Test fun genreAlbumQueryPinsOfficialTagAndAlbumType() = runBlocking {
        val requests = mutableListOf<String>()
        val search = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(
                    path: String, parameters: Map<String, String>, userAgent: String,
                ): String {
                    requests += parameters["query"].orEmpty()
                    assertEquals("release-group", path)
                    assertEquals("false", parameters["dismax"])
                    return """{"count":1,"offset":0,"release-groups":[
                      {"id":"03f3f1f2-12a4-4e47-9d52-459ee4a4f0ce",
                       "title":"Metal album","primary-type":"Album",
                       "artist-credit":[{"name":"Metal Band"}]}
                    ]}"""
                }
            },
        ))
        assertTrue(search.searchAlbumReleaseGroupsForTag("metal")
            is MusicBrainzCatalogSearchResult.Success)
        assertTrue(search.searchAlbumReleaseGroupsForTag("rnb")
            is MusicBrainzCatalogSearchResult.Success)
        assertTrue(requests[0].contains("tag:\"metal\" AND primarytype:album"))
        assertTrue(requests[1].contains("tag:\"r&b\" AND primarytype:album"))
        assertTrue(search.searchAlbumReleaseGroupsForTag("metal OR artist:*")
            is MusicBrainzCatalogSearchResult.Failure)
        assertEquals(2, requests.size)
    }

    @Test
    fun invalidWorldwideRangesAndUnsafeTagsFailWithoutNetwork() = runBlocking {
        var calls = 0
        val search = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(
                    path: String, parameters: Map<String, String>, userAgent: String,
                ): String {
                    calls++
                    return "{}"
                }
            },
        ))
        assertTrue(search.searchRecentReleaseGroups("2026-12-01", "2026-11-05")
            is com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearchResult.Failure)
        assertTrue(search.searchReleaseGroupsForTag("pop OR artist:whatever")
            is com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearchResult.Failure)
        assertTrue(search.searchRecentReleaseGroupsForTag(
            "rock", "2026-12-01", "2026-11-05",
        ) is MusicBrainzCatalogSearchResult.Failure)
        assertTrue(search.searchRecentReleaseGroupsForTag(
            "rock OR arid:*", "2026-11-01", "2026-11-05",
        ) is MusicBrainzCatalogSearchResult.Failure)
        assertEquals(0, calls)
    }

    @Test
    fun paginationConsumesRawServerRowsEvenWhenSomeMbidsAreRejectedOrDuplicated() = runBlocking {
        val original = "e614e432-ca77-41c1-82c1-4e3a24ebbb0c"
        val sped = "3e619ba2-34f0-4649-83d8-05483e2fabe5"
        val search = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>, userAgent: String): String =
                    """{"count":12,"offset":0,"recordings":[
                        {"id":"not-an-mbid","title":"Bad"},
                        {"id":"$original","title":"Magnetic"},
                        {"id":"$original","title":"Magnetic"},
                        {"id":"$sped","title":"Magnetic (sped up)"}
                    ]}"""
            },
        ))
        val page = (search.searchRecordings("Magnetic") as
            MusicBrainzCatalogSearchResult.Success<com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit>).page
        assertEquals(listOf(original, sped), page.items.map { it.musicBrainzId })
        assertEquals(4, page.consumedCount)
        assertEquals(4, page.nextOffset)
    }

    @Test
    fun recordingSearchKeepsOriginalAndSpedUpSeparateAndPaginates() = runBlocking {
        val calls = mutableListOf<Triple<String, Map<String, String>, String>>()
        val search = MusicBrainzCatalogSearch(
            client = MusicBrainzClient(
                transport = object : MusicBrainzTransport {
                    override suspend fun get(path: String, parameters: Map<String, String>, userAgent: String): String {
                        calls.add(Triple(path, parameters, userAgent))
                        return """{"count":2,"offset":25,"recordings":[
                            {"id":"e614e432-ca77-41c1-82c1-4e3a24ebbb0c","title":"Magnetic",
                             "length":160000,"artist-credit":[{"name":"ILLIT"}]},
                            {"id":"3e619ba2-34f0-4649-83d8-05483e2fabe5","title":"Magnetic (sped up)",
                             "length":124000,"artist-credit":[{"name":"ILLIT"}]},
                            {"id":"bad-identity","title":"Magnetic","length":1000}
                        ]}"""
                    }
                },
            ),
        )
        val result = search.searchRecordings("  ILLIT   Magnetic  ", limit = 25, offset = 25)
        assertTrue(result is MusicBrainzCatalogSearchResult.Success)
        val page = (result as MusicBrainzCatalogSearchResult.Success<com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit>).page
        assertEquals(2, page.items.size)
        assertEquals(2, page.total)
        assertEquals(25, page.offset)
        assertEquals(null, page.nextOffset)
        assertEquals(listOf("Magnetic", "Magnetic (sped up)"), page.items.map { it.title })
        assertEquals(listOf(160000L, 124000L), page.items.map { it.durationMs })
        assertEquals(listOf("ILLIT", "ILLIT"), page.items.map { it.artistDisplay })
        assertEquals("recording", calls.single().first)
        assertEquals("ILLIT Magnetic", calls.single().second["query"])
        assertEquals("true", calls.single().second["dismax"])
        assertEquals("25", calls.single().second["limit"])
        assertEquals("25", calls.single().second["offset"])
        assertTrue(calls.single().third.startsWith("Aria/"))
    }

    @Test
    fun browsePaginationMustAdvanceByActualResponseRowsNotRequestedLimit() {
        val page = com.music.aria.data.catalog.metadata.MusicBrainzCatalogPage(
            items = listOf("worldwide", "japan", "international"),
            total = 100, offset = 25,
        )
        assertEquals(28, page.nextOffset)
    }

    @Test
    fun emptyTextFailsClosedWithoutNetworkCall() = runBlocking {
        var calls = 0
        val search = MusicBrainzCatalogSearch(
            client = MusicBrainzClient(transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>, userAgent: String): String {
                    calls++
                    return "{}"
                }
            }),
        )
        assertTrue(search.searchRecordings("   ") is MusicBrainzCatalogSearchResult.Failure)
        assertEquals(0, calls)
    }

    @Test
    fun artistAndReleaseGroupResultsPreserveDistinctMbids() = runBlocking {
        val transport = object : MusicBrainzTransport {
            override suspend fun get(path: String, parameters: Map<String, String>, userAgent: String): String =
                when (path) {
                    "artist" -> """{"count":1,"offset":0,"artists":[{"id":"b51c672b-85e0-48fe-8648-470a2422229f","name":"aespa","disambiguation":"South Korean girl group"}]}"""
                    "release-group" -> """{"count":1,"offset":0,"release-groups":[{"id":"529f87a1-1081-48a4-8ee1-3c08de229858","title":"SUPER REAL ME","primary-type":"EP","secondary-types":["Live","Remix"]}]}"""
                    else -> error("Unexpected MusicBrainz endpoint $path")
                }
        }
        val search = MusicBrainzCatalogSearch(MusicBrainzClient(transport = transport))
        val artists = search.searchArtists("aespa") as MusicBrainzCatalogSearchResult.Success<com.music.aria.data.catalog.metadata.MusicBrainzArtistHit>
        val groups = search.searchReleaseGroups("SUPER REAL ME") as MusicBrainzCatalogSearchResult.Success<com.music.aria.data.catalog.metadata.MusicBrainzReleaseGroupHit>
        assertEquals("b51c672b-85e0-48fe-8648-470a2422229f", artists.page.items.single().musicBrainzId)
        assertEquals("529f87a1-1081-48a4-8ee1-3c08de229858", groups.page.items.single().musicBrainzId)
        assertEquals("EP", groups.page.items.single().primaryType)
        assertEquals("Live|Remix", groups.page.items.single().secondaryTypes)
    }


    @Test fun emptySecondaryTypeListIsExplicitRemovalButMissingFieldIsUnknown() = runBlocking {
        val group = "11111111-1111-4111-8111-111111111111"
        var includeEmpty = true
        val search = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(
                    path: String, parameters: Map<String, String>, userAgent: String,
                ): String {
                    val field = if (includeEmpty) ""","secondary-types":[]""" else ""
                    return """{"count":1,"offset":0,"release-groups":[{
                        "id":"$group","title":"Official album","primary-type":"Album"$field
                    }]}"""
                }
            },
        ))
        val empty = (search.searchReleaseGroups("Official album") as
            MusicBrainzCatalogSearchResult.Success<
                com.music.aria.data.catalog.metadata.MusicBrainzReleaseGroupHit
            >).page.items.single()
        assertEquals("", empty.secondaryTypes)
        includeEmpty = false
        val absent = (search.searchReleaseGroups("Official album") as
            MusicBrainzCatalogSearchResult.Success<
                com.music.aria.data.catalog.metadata.MusicBrainzReleaseGroupHit
            >).page.items.single()
        assertEquals(null, absent.secondaryTypes)
    }

    @Test fun recordingSearchKeepsVerifiedReleaseCoverAssociationWithoutGuessingTitle() = runBlocking {
        val recordingId = "e614e432-ca77-41c1-82c1-4e3a24ebbb0c"
        val release1 = "11111111-1111-4111-8111-111111111111"
        val release2 = "22222222-2222-4222-8222-222222222222"
        val group1 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        val group2 = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
        val transport = object : MusicBrainzTransport {
            override suspend fun get(path: String, parameters: Map<String, String>, userAgent: String): String =
                """{"count":1,"offset":0,"recordings":[{"id":"$recordingId","title":"Magnetic",
                "releases":[{"id":"$release2","status":"Official","date":"2025-01-01","release-group":{"id":"$group2","primary-type":"EP"}},
                            {"id":"$release1","status":"Official","date":"2024-03-25","release-group":{"id":"$group1","primary-type":"EP"}},
                            {"id":"untrusted","date":"2023-01-01"}]}]}"""
        }
        val result = MusicBrainzCatalogSearch(MusicBrainzClient(transport = transport))
            .searchRecordings("Magnetic") as MusicBrainzCatalogSearchResult.Success<com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit>
        assertEquals(release1, result.page.items.single().coverReleaseMbid)
        assertEquals(group1, result.page.items.single().coverGroupMbid)
    }

    @Test
    fun artistScopedDiscoveryUsesValidatedMbidInsteadOfAmbiguousName() = runBlocking {
        val artistMbid = "6b128dd7-e998-4edb-a4f5-400fef190445"
        val requested = mutableListOf<Triple<String, String?, String?>>()
        val transport = object : MusicBrainzTransport {
            override suspend fun get(
                path: String,
                parameters: Map<String, String>,
                userAgent: String,
            ): String {
                requested.add(Triple(path, parameters["query"], parameters["dismax"]))
                return when (path) {
                    "recording" -> """{"count":1,"offset":0,"recordings":[{"id":"e614e432-ca77-41c1-82c1-4e3a24ebbb0c","title":"Magnetic","artist-credit":[{"name":"ILLIT"}]}]}"""
                    "release-group" -> """{"count":1,"offset":0,"release-groups":[{"id":"529f87a1-1081-48a4-8ee1-3c08de229858","title":"SUPER REAL ME","artist-credit":[{"name":"ILLIT"}]}]}"""
                    "release" -> """{"count":1,"offset":0,"releases":[{"id":"11d18da1-1081-48a4-8ee1-3c08de229858","title":"SUPER REAL ME","artist-credit":[{"name":"ILLIT"}]}]}"""
                    else -> error("Unexpected MusicBrainz endpoint")
                }
            }
        }
        val search = MusicBrainzCatalogSearch(MusicBrainzClient(transport = transport))
        val songs = search.searchRecordingsForArtistMbid(artistMbid) as MusicBrainzCatalogSearchResult.Success<com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit>
        val groups = search.searchReleaseGroupsForArtistMbid(artistMbid) as MusicBrainzCatalogSearchResult.Success<com.music.aria.data.catalog.metadata.MusicBrainzReleaseGroupHit>
        val editions = search.searchReleasesForArtistMbid(artistMbid) as MusicBrainzCatalogSearchResult.Success<com.music.aria.data.catalog.metadata.MusicBrainzReleaseHit>
        assertEquals("Magnetic", songs.page.items.single().title)
        assertEquals("SUPER REAL ME", groups.page.items.single().title)
        assertEquals("SUPER REAL ME", editions.page.items.single().title)
        assertEquals(listOf("recording", "release-group", "release"), requested.map { it.first })
        assertTrue(requested.all { (path, query, dismax) ->
            query == (if (path == "recording") "arid:$artistMbid AND status:official"
                else "arid:$artistMbid") && dismax == "false"
        })
    }

    @Test
    fun releaseSearchCarriesOnlyValidatedReleaseGroupIdentityForArtFallback() = runBlocking {
        val release = "11111111-1111-4111-8111-111111111111"
        val group = "22222222-2222-4222-8222-222222222222"
        val invalid = "33333333-3333-4333-8333-333333333333"
        val search = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String, String>, userAgent: String) =
                    """{"count":2,"offset":0,"releases":[
                        {"id":"$release","title":"SUPER REAL ME","release-group":{"id":"$group"}},
                        {"id":"$invalid","title":"Unverified","release-group":{"id":"not-an-mbid"}}
                    ]}"""
            },
        ))
        val rows = (search.searchReleases("SUPER REAL ME") as
            MusicBrainzCatalogSearchResult.Success<com.music.aria.data.catalog.metadata.MusicBrainzReleaseHit>)
            .page.items
        assertEquals(group, rows.first().releaseGroupMbid)
        assertEquals(null, rows.last().releaseGroupMbid)
    }

    @Test
    fun invalidArtistMbidCannotBecomeLuceneSyntaxOrSendNetwork() = runBlocking {
        var calls = 0
        val search = MusicBrainzCatalogSearch(MusicBrainzClient(transport = object : MusicBrainzTransport {
            override suspend fun get(path: String, parameters: Map<String, String>, userAgent: String): String {
                calls++
                return "{}"
            }
        }))
        assertTrue(search.searchRecordingsForArtistMbid("a OR artist:*") is MusicBrainzCatalogSearchResult.Failure)
        assertEquals(0, calls)
    }

    @Test
    fun allDefaultMusicBrainzClientsUseOneProcessWideRateLimiter() {
        val first = MusicBrainzClient()
        val second = MusicBrainzClient()
        assertSame(first.rateLimiter, second.rateLimiter)
    }

    @Test fun duplicateMbidsWithDifferentMetadataConsumeRowsButDisplayOneIdentity() = runBlocking {
        val group = "529f87a1-1081-48a4-8ee1-3c08de229858"
        val search = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(
                    path: String, parameters: Map<String, String>, userAgent: String,
                ): String = """{"count":20,"offset":0,"release-groups":[
                    {"id":"$group","title":"SUPER REAL ME"},
                    {"id":"$group","title":"SUPER REAL ME (alternate metadata)"}
                ]}"""
            },
        ))
        val page = (search.searchReleaseGroups("SUPER REAL ME") as
            MusicBrainzCatalogSearchResult.Success<
                com.music.aria.data.catalog.metadata.MusicBrainzReleaseGroupHit
            >).page
        assertEquals(listOf(group), page.items.map { it.musicBrainzId })
        assertEquals(2, page.consumedCount)
        assertEquals(2, page.nextOffset)
    }

    @Test fun recordingSearchRejectsUnofficialVideoAndRemixCandidatesForCuratedPresentation() = runBlocking {
        val artist = "NewJeans"
        val original = "11111111-1111-4111-8111-111111111111"
        val video = "22222222-2222-4222-8222-222222222222"
        val flip = "33333333-3333-4333-8333-333333333333"
        val performance = "44444444-4444-4444-8444-444444444444"
        val officialRemix = "55555555-5555-4555-8555-555555555555"
        val officialVideoRelease = "77777777-7777-4777-8777-777777777777"
        val release = "66666666-6666-4666-8666-666666666666"
        val search = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(path: String, parameters: Map<String,String>, userAgent: String) =
                    """{"count":6,"offset":0,"recordings":[
                      {"id":"$original","title":"Hurt","artist-credit":[{"name":"$artist"}],
                       "releases":[{"id":"$release","status":"Official","release-group":{"primary-type":"EP"}}]},
                      {"id":"$video","title":"Hurt","video":true,
                       "releases":[{"id":"$release","status":"Official","release-group":{"primary-type":"EP"}}]},
                      {"id":"$flip","title":"OMG (Jersey flip)",
                       "releases":[{"id":"$release","status":"Bootleg","release-group":{"primary-type":"Single"}}]},
                      {"id":"$performance","title":"Cool With You (performance ver.)",
                       "releases":[{"id":"$release","status":"Official","release-group":{"primary-type":"Single"}}]},
                      {"id":"$officialRemix","title":"Hurt (250 Remix)",
                       "releases":[{"id":"$release","status":"Official","release-group":{"primary-type":"Album"}}]},
                      {"id":"$officialVideoRelease","title":"Hurt",
                       "releases":[{"id":"$release","status":"Official","release-group":{"primary-type":"Other"}}]}
                    ]}"""
            }
        ))
        val rows = (search.searchRecordings(artist) as
            MusicBrainzCatalogSearchResult.Success<com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit>).page.items
        assertEquals(listOf("Hurt", "Hurt (250 Remix)"),
            rows.filter { com.music.aria.data.catalog.metadata.isCuratedMusicBrainzRecording(it) }.map { it.title })
        assertEquals(release, rows.first().coverReleaseMbid)
        assertEquals(null, rows[1].coverReleaseMbid)
        assertEquals(null, rows[2].coverReleaseMbid)
        assertEquals(null, rows[1].coverGroupMbid)
        assertEquals(null, rows[2].coverGroupMbid)
        // A clean title and an Official release are insufficient: the
        // only known edition may be a film/video classified as Other.
        assertEquals(null, rows.last().coverReleaseMbid)
        assertTrue(!com.music.aria.data.catalog.metadata.isCuratedMusicBrainzRecording(rows.last()))
    }

    @Test fun missingRecordingVideoOrReleaseListIsUnknownNotNegativeAudioEvidence() = runBlocking {
        val knownVideo = "11111111-1111-4111-8111-111111111111"
        val unknownVideo = "22222222-2222-4222-8222-222222222222"
        val audio = "33333333-3333-4333-8333-333333333333"
        val edition = "44444444-4444-4444-8444-444444444444"
        val group = "55555555-5555-4555-8555-555555555555"
        val search = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(
                    path: String, parameters: Map<String, String>, userAgent: String,
                ): String = """{"count":3,"offset":0,"recordings":[
                    {"id":"$knownVideo","title":"Actual video","video":true,
                     "releases":[{"id":"$edition","status":"Official",
                     "release-group":{"id":"$group","primary-type":"Album"}}]},
                    {"id":"$unknownVideo","title":"Incomplete search result"},
                    {"id":"$audio","title":"Original recording","video":false,
                     "releases":[{"id":"$edition","status":"Official",
                     "release-group":{"id":"$group","primary-type":"Album"}}]}
                ]}"""
            },
        ))
        val rows = (search.searchRecordings("recording") as
            MusicBrainzCatalogSearchResult.Success<
                com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit
            >).page.items
        assertEquals(listOf(knownVideo, unknownVideo, audio), rows.map { it.musicBrainzId })
        // An explicitly video Recording does not have evidence of audio even
        // when the search index lists it in an Official Album group.
        assertEquals(true, rows[0].isVideo)
        assertEquals(false, rows[0].hasOfficialAudioRelease)
        assertEquals(null, rows[0].coverReleaseMbid)
        // Missing fields are NOT video=false or "no official audio release".
        // A later sparse search result must not overwrite positive Room proof.
        assertEquals(null, rows[1].isVideo)
        assertEquals(null, rows[1].hasOfficialAudioRelease)
        assertEquals(null, rows[1].coverReleaseMbid)
        assertEquals(false, rows[2].isVideo)
        assertEquals(true, rows[2].hasOfficialAudioRelease)
        assertEquals(edition, rows[2].coverReleaseMbid)
    }

    @Test fun releasePresentationAllowsOnlyExplicitOfficialEdtionsAndKeepsRawMbids() {
        val official = com.music.aria.data.catalog.metadata.MusicBrainzReleaseHit(
            "11111111-1111-4111-8111-111111111111", "Get Up", "XW",
            "2023-07-21", "NewJeans", status = "Official",
        )
        val curated: (com.music.aria.data.catalog.metadata.MusicBrainzReleaseHit) -> Boolean = {
            com.music.aria.data.catalog.metadata.isCuratedMusicBrainzRelease(it)
        }
        assertTrue(curated(official))
        assertTrue(curated(official.copy(title = "NJWMX (Official Remix)")))
        assertTrue(!curated(official.copy(title = "OMG (Jersey flip)")))
        assertTrue(!curated(official.copy(title = "Hurt (performance ver.)")))
        for (status in listOf(null, "Bootleg", "Promotion", "Pseudo-Release", "Withdrawn")) {
            assertTrue(!curated(official.copy(status = status)))
        }
    }

    @Test fun musicVideoPracticeAndUnverifiedRecordingAreNotPromotedToOfficialAudio() {
        val good = com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit(
            "11111111-1111-4111-8111-111111111111", "Super Shy", "NewJeans", 180000,
            hasOfficialAudioRelease = true,
        )
        val check: (com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit) -> Boolean = { com.music.aria.data.catalog.metadata.isCuratedMusicBrainzRecording(it) }
        assertTrue(check(good))
        assertTrue(!check(good.copy(title = "New Jeans (dance practice fix ver.)")))
        assertTrue(!check(good.copy(title = "Hype Boy (DANIELLE&HAERIN ver.)")))
        assertTrue(!check(good.copy(title = "OMG (ric3show3r \"who is he?\" Jersey flip)")))
        assertTrue(!check(good.copy(title = "Hype Boy (sped up)")))
        assertTrue(!check(good.copy(isVideo = true)))
        assertTrue(!check(good.copy(hasOfficialAudioRelease = false)))
    }


    /**
     * All raw release groups stay searchable/indexed by MBID; General's
     * music-focused cards need the same editorial evidence gate already
     * applied to Recordings/Releases. Other, untyped, and video/fan
     * metadata should not be promoted as albums/EPs/singles.
     */
    @Test fun mainstreamSearchGroupsHideNonEditorialResultsButPreserveLegitimateWorkTypes() {
        val id = "11111111-1111-4111-8111-111111111111"
        val group = MusicBrainzReleaseGroupHit(
            id, "How Sweet & Bubble Gum", "Single", "2024-05-24", "NewJeans",
        )
        assertTrue(isCuratedMusicBrainzReleaseGroup(group))
        assertTrue(isCuratedMusicBrainzReleaseGroup(
            group.copy(title = "Get Up", primaryType = "EP"),
        ))
        assertTrue(isCuratedMusicBrainzReleaseGroup(
            group.copy(title = "Studio album", primaryType = "Album"),
        ))
        // Remix and live are real MusicBrainz secondary classifications:
        // they do not by themselves prove that an audio work is garbage.
        assertTrue(isCuratedMusicBrainzReleaseGroup(
            group.copy(title = "Official live EP", primaryType = "EP", secondaryTypes = "Live"),
        ))
        assertTrue(!isCuratedMusicBrainzReleaseGroup(
            group.copy(title = "Music video", primaryType = "Other"),
        ))
        assertTrue(!isCuratedMusicBrainzReleaseGroup(
            group.copy(primaryType = null),
        ))
        assertTrue(!isCuratedMusicBrainzReleaseGroup(
            group.copy(title = "OMG (Jersey flip)"),
        ))
        assertTrue(!isCuratedMusicBrainzReleaseGroup(
            group.copy(title = "Hype Boy (dance practice)"),
        ))
        assertTrue(!isCuratedMusicBrainzReleaseGroup(
            group.copy(artistDisplay = null),
        ))
    }

    @Test fun officialOtherAndBroadcastReleasesMustNotEnterStreamingEditionTiles() = runBlocking {
        val album = "11111111-1111-4111-8111-111111111111"
        val video = "22222222-2222-4222-8222-222222222222"
        val broadcast = "33333333-3333-4333-8333-333333333333"
        val unknown = "44444444-4444-4444-8444-444444444444"
        val search = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(
                    path: String, parameters: Map<String, String>, userAgent: String,
                ): String = """{"count":4,"offset":0,"releases":[
                    {"id":"$album","title":"Official studio album","status":"Official",
                     "release-group":{"id":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
                                      "primary-type":"Album"}},
                    {"id":"$video","title":"Official visual edition","status":"Official",
                     "release-group":{"id":"bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
                                      "primary-type":"Other"}},
                    {"id":"$broadcast","title":"Official radio edition","status":"Official",
                     "release-group":{"id":"cccccccc-cccc-4ccc-8ccc-cccccccccccc",
                                      "primary-type":"Broadcast"}},
                    {"id":"$unknown","title":"Unclassified official release","status":"Official",
                     "release-group":{"id":"dddddddd-dddd-4ddd-8ddd-dddddddddddd"}}
                ]}"""
            },
        ))
        val page = (search.searchReleases("official") as
            MusicBrainzCatalogSearchResult.Success<
                com.music.aria.data.catalog.metadata.MusicBrainzReleaseHit
            >).page
        // Keep searchable source records; only streaming-style presentation
        // should reject the explicit non-audio ReleaseGroup types.
        assertEquals(4, page.items.size)
        assertEquals(listOf(album, unknown), page.items.filter {
            com.music.aria.data.catalog.metadata.isCuratedMusicBrainzRelease(it)
        }.map { it.musicBrainzId })
    }
    @Test fun artistPopularitySampleFitsOneHundredRowRequestWithoutPaginationFanout() = runBlocking {
        val artist = "11111111-1111-4111-8111-111111111111"
        val recording = "22222222-2222-4222-8222-222222222222"
        val requests = mutableListOf<Map<String, String>>()
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(
            transport = object : MusicBrainzTransport {
                override suspend fun get(
                    path: String, parameters: Map<String, String>, userAgent: String,
                ): String {
                    assertEquals("recording", path)
                    requests += parameters
                    return """{"count":125,"offset":0,"recordings":[
                        {"id":"$recording","title":"Track"}
                    ]}"""
                }
            },
        ))
        val page = (source.searchRecordingsForArtistMbid(artist, limit = 100)
            as MusicBrainzCatalogSearchResult.Success<
                com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit
            >).page
        assertEquals(1, requests.size)
        assertEquals("arid:$artist AND status:official", requests.single()["query"])
        assertEquals("100", requests.single()["limit"])
        assertEquals("0", requests.single()["offset"])
        assertEquals(1, page.consumedCount)
        assertEquals(125, page.total)
        assertEquals(1, page.nextOffset)
    }

}
