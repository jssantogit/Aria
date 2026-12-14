package com.music.aria.data.catalog.metadata

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LastFmGenreTrackReaderTest {
    private val id = "11111111-1111-4111-8111-111111111111"
    private val payload = """{"tracks":{"track":[{"name":"Song","mbid":"$id","artist":{"name":"Artist"},"@attr":{"rank":"1"}}],"@attr":{"tag":"Jazz","page":"1"}}}"""
    private class Transport(var result: LastFmPublicTagResponse) : LastFmPublicTagTransport {
        var calls = 0
        var onRead: () -> Unit = {}
        override suspend fun topTags(apiKey: String): LastFmPublicTagResponse =
            error("Track read must not request tags")
        override suspend fun topTracks(apiKey: String, tag: String): LastFmPublicTagResponse {
            assertEquals("test-key", apiKey)
            assertEquals("jazz", tag)
            calls++
            onRead()
            return result
        }
    }

    @Test fun validReadAndDeniedInputsRespectTransportBoundary() = runBlocking {
        val transport = Transport(LastFmPublicTagResponse(200, payload))
        val reader = LastFmPublicGenreReader(transport)
        assertEquals(LastFmGenreTrackRead.Denied, reader.readTopTracks("test-key", "Jazz") { false })
        assertEquals(LastFmGenreTrackRead.Unavailable, reader.readTopTracks("", "Jazz") { true })
        assertEquals(0, transport.calls)
        assertEquals(LastFmGenreTrackRead.Success(listOf(LastFmGenreTrackHint(id, "Song", "Artist", 1))),
            reader.readTopTracks("test-key", "Jazz") { true })
        assertEquals(1, transport.calls)
    }

    @Test fun rateLimitsAndMalformedResponsesNeverBecomeSuccess() = runBlocking {
        for ((response, expected) in listOf(
            LastFmPublicTagResponse(429, "") to LastFmGenreTrackRead.RateLimited,
            LastFmPublicTagResponse(200, """{"error":29}""") to LastFmGenreTrackRead.RateLimited,
            LastFmPublicTagResponse(403, "") to LastFmGenreTrackRead.Unavailable,
            LastFmPublicTagResponse(200, "{}") to LastFmGenreTrackRead.Unavailable,
            LastFmPublicTagResponse(200, payload.replace("Jazz", "Pop")) to LastFmGenreTrackRead.Unavailable,
        )) {
            val transport = Transport(response)
            assertEquals(expected, LastFmPublicGenreReader(transport).readTopTracks("test-key", "Jazz") { true })
            assertEquals(1, transport.calls)
        }
    }

    @Test fun revocationAndCancellationDoNotPublish() = runBlocking {
        val transport = Transport(LastFmPublicTagResponse(200, payload))
        var current = true
        transport.onRead = { current = false }
        val reader = LastFmPublicGenreReader(transport)
        assertEquals(LastFmGenreTrackRead.Denied, reader.readTopTracks("test-key", "Jazz") { current })
        transport.onRead = { throw CancellationException("cancelled") }
        try {
            reader.readTopTracks("test-key", "Jazz") { true }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            // Cancellation is propagated, not converted to a retryable failure.
        }
    }
}
