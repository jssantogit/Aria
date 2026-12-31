package com.music.aria.data.catalog.provider.spotify

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class SpotifyDiscoveryPublicTest {
    private val id = "A".repeat(22)
    private val track = """{"title":"Faixa","uri":"spotify:track:$id","duration":180000}"""
    private fun node(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test fun publicViewsKeepSourceIdentityAndNeverImplyExhaustion() {
        for (kind in listOf(Kind.PLAYLIST,Kind.ALBUM,Kind.ARTIST,Kind.TRACK,Kind.EPISODE)) {
            val key = Key(kind,id)
            val q = Query.forKey(key)
            val body = node("""{"uri":"${key.uri}","id":"$id","name":"Teste","trackList":[$track,$track]}""")
            val page = decodePublic(q,body)
            assertEquals(key,page.subject?.key)
            assertNull(page.next)
            if (kind == Kind.PLAYLIST) {
                assertEquals(listOf(1,2),page.groups.getValue(Section.MEMBERS).map { it.position })
                assertTrue(page.partial)
            }
            assertThrows(IllegalArgumentException::class.java) { decodePublic(q.copy(value="B".repeat(22)),body) }
        }
    }
    @Test fun showsRequireVerifiedEpisodeRelationship() {
        val show = Key(Kind.SHOW,id)
        val body = node("""{"uri":"spotify:episode:$id","id":"$id","title":"Test","relatedEntityUri":"${show.uri}"}""")
        val page = decodePublic(Query.forKey(show),body)
        assertNull(page.subject)
        assertEquals(Kind.EPISODE,page.groups.getValue(Section.EPISODES).single().key.kind)
        assertThrows(IllegalArgumentException::class.java) { decodePublic(Query(Operation.SHOW,"B".repeat(22)),body) }
    }

    @Test fun liveMetadata() {
        assumeTrue(System.getenv("ARIA_SPOTIFY_METADATA_PROBE") == "1")
        runBlocking {
            val client = Discovery(PublicMetadata { println("SPOTIFY_PUBLIC $it") })
            val keys = chartPlaylists.values + listOf(
                requireNotNull(Key.parse("spotify:album:6N9PS4QXF1D0OWPk0Sxtb4")),
                requireNotNull(Key.parse("spotify:artist:0gxyHStUsqpMadRV0Di1Qt")),
                requireNotNull(Key.parse("spotify:show:4rOoJ6Egrf8K2IrywzwOMk")),
                requireNotNull(Key.parse("spotify:episode:07gKzPFkbvGF0cHoeG7ARS")),
                requireNotNull(Key.parse("spotify:track:4uLU6hMCjMI75M1A2tKUQC")),
            )
            val failures = mutableListOf<String>()
            for ((index,key) in keys.withIndex()) {
                println("SPOTIFY_PUBLIC index=$index kind=${key.kind}")
                val outcome = client.load(Query.forKey(key))
                if (outcome is Outcome.Failed) {
                    failures += "$index-${key.kind}-${outcome.problem}"
                    println("SPOTIFY_PUBLIC failed=${failures.last()}")
                    if (outcome.problem in setOf(Problem.RATE,Problem.DENIED,Problem.SESSION)) break
                    kotlinx.coroutines.delay(750)
                    continue
                }
                val page = (outcome as Outcome.Ready).page
                if (key.kind != Kind.SHOW || page.subject != null) assertEquals(key,page.subject?.key)
                val count = page.groups.values.sumOf { it.size }
                println("SPOTIFY_PUBLIC ${key.kind} entries=$count art=${page.subject?.image != null}")
                if (key.kind !in setOf(Kind.TRACK,Kind.EPISODE)) assertTrue(count > 0)
                kotlinx.coroutines.delay(500)
            }
            assertTrue("Public metadata failed $failures",failures.isEmpty())
        }
    }
}
