package com.music.aria

import com.music.aria.data.catalog.metadata.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LastFmPublicGenreReaderTest {
    private val payload = """{"toptags":{"tag":[{"name":"Jazz","count":100}]}}"""

    @Test fun deniedAndUnconfiguredNeverReadTransport() = runBlocking {
        var calls = 0
        val reader = LastFmPublicGenreReader(LastFmPublicTagTransport {
            calls++
            LastFmPublicTagResponse(200, payload)
        })
        assertEquals(LastFmPublicGenreRead.Denied, reader.readTopTags("test-key") { false })
        assertEquals(LastFmPublicGenreRead.NeedsConfiguration, reader.readTopTags("") { true })
        assertEquals(0, calls)
    }

    @Test fun revokedResponseCannotPublish() = runBlocking {
        var current = true
        val reader = LastFmPublicGenreReader(LastFmPublicTagTransport {
            current = false
            LastFmPublicTagResponse(200, payload)
        })
        assertEquals(LastFmPublicGenreRead.Denied, reader.readTopTags("test-key") { current })
    }

    @Test fun rateLimitAndInvalidKeyAreNotEmptySuccessfulResults() = runBlocking {
        for ((response, expected) in listOf(
            LastFmPublicTagResponse(429, "") to LastFmPublicGenreRead.RateLimited,
            LastFmPublicTagResponse(200, """{"error":29}""") to LastFmPublicGenreRead.RateLimited,
            LastFmPublicTagResponse(200, """{"error":10}""") to LastFmPublicGenreRead.NeedsConfiguration,
            LastFmPublicTagResponse(503, "") to LastFmPublicGenreRead.Unavailable,
            LastFmPublicTagResponse(200, "{}") to LastFmPublicGenreRead.Malformed,
        )) {
            var calls = 0
            val reader = LastFmPublicGenreReader(LastFmPublicTagTransport { calls++; response })
            assertEquals(expected, reader.readTopTags("test-key") { true })
            assertEquals(1, calls)
        }
    }

    @Test fun validPublicTagsRemainUsageEvidence() = runBlocking {
        val reader = LastFmPublicGenreReader(LastFmPublicTagTransport { LastFmPublicTagResponse(200, payload) })
        assertEquals(LastFmPublicGenreRead.Success(listOf(LastFmCommunityGenreEvidence("jazz", 100))),
            reader.readTopTags("test-key") { true })
    }
}
