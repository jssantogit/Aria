package com.music.aria.data.catalog.provider.spotify

import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.*

class SpotifyDiscoveryProtocolTest {
    @Test fun registry() {
        assertEquals(4, chartPlaylists.values.distinct().size)
        assertEquals(13, Operation.entries.count { it.hash.length == 64 })
        for (op in Operation.entries.filter { it.hash.isNotEmpty() }) {
            val q = Query(op, if (op == Operation.COLORS) "spotify:image:" + "f".repeat(40) else "a".repeat(22))
            assertEquals(op.wire, q.body()["operationName"]!!.jsonPrimitive.content)
        }
    }
    @Test fun links() {
        val key = chartPlaylists.values.first()
        assertEquals(key, Key.parse(key.url + "?si=foo"))
        assertEquals(key, Key.parse(key.uri))
        assertNull(Key.parse(key.url.replace(".com", ".com.invalid")))
        assertNull(Key.parse("spotify:user:.."))
    }
}
