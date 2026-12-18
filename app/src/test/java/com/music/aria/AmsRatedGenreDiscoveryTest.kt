package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.ProviderCapability
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.*
import org.junit.Test

class AmsRatedGenreDiscoveryTest {
    private fun data(vararg rows: String) = """{"data":[${rows.joinToString(",")}]}"""
    private fun song(id: Int, album: Int, genres: String = """["K-Pop","Pop"]""") =
        """{"id":"$id","type":"songs","attributes":{"name":"Song $id","artistName":"Fixture Artist",
            "albumName":"Release $album","genreNames":$genres,"discNumber":1,"trackNumber":1,
            "url":"https://music.apple.com/br/album/release/$album?i=$id"}}"""
    private fun album(id: Int, member: String, count: Int = 1) =
        """{"id":"$id","type":"albums","attributes":{"name":"Release $id","trackCount":$count},
              "relationships":{"tracks":${data(member)}}}"""
    private val official = "pl.48229b41bbfc47d7af39dae8e8b5276e"
    private fun playlist(id: String, vararg tracks: String) =
        """{"id":"$id","type":"playlists","attributes":{"name":"KPOPWRLD","curatorName":"Apple Music: k-pop",
              "playlistType":"editorial"},"relationships":{"tracks":${data(*tracks)}}}"""

    @Test fun publicRowsNominateOnlyCompleteSameParentAlbumsAndStopOnThrottle() = runBlocking {
        val paths = mutableListOf<String>()
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { capability, path, _ ->
            assertEquals(ProviderCapability.EDITORIAL_DISCOGRAPHY, capability)
            paths += path
            when {
                path.endsWith(official) -> data(playlist(official, song(21, 41),
                    song(22, 42, "[]"), song(23, 43), song(24, 44), song(25, 45)))
                "/playlists/" in path -> throw AppleMusicWebHttpException(404)
                path.endsWith("/genres") || path.endsWith("/groupings") -> data()
                path.endsWith("/41") -> data(album(41, song(21, 41)))
                path.endsWith("/42") -> data(album(42, song(22, 42), count = 2))
                path.endsWith("/43") -> data(album(43, song(99, 43)))
                path.endsWith("/44") -> throw AppleMusicWebHttpException(429)
                else -> error("Unexpected $path")
            }
        })
        val admitted = collectAmsRatedGenreAlbums(catalog, "br", "k-pop") { rows ->
            assertEquals(listOf("21", "22", "23", "24", "25"), rows.map { it.id })
            assertEquals(emptyList<String>(), rows[1].genreNames)
            listOf("99", "41", "42", "43", "44", "45")
        }
        assertEquals(listOf("41"), admitted.map { it.identity.id })
        assertEquals(listOf("41", "42", "43", "44"),
            paths.filter { "/albums/" in it }.map { it.substringAfterLast('/') })
        assertTrue(paths.none { "/songs/" in it || it.endsWith("/tracks") })
    }
    @Test fun timeoutReturnsOnlyAlbumsAlreadyProvenAndCancelsTheSocketRead() = runBlocking {
        var pendingCancelled = false
        val calls = mutableListOf<String>()
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { _, path, _ ->
            calls += path
            when {
                path.endsWith(official) -> data(playlist(official, song(21, 41), song(22, 42), song(23, 43)))
                "/playlists/" in path -> throw AppleMusicWebHttpException(404)
                path.endsWith("/genres") || path.endsWith("/groupings") -> data()
                path.endsWith("/41") -> data(album(41, song(21, 41)))
                path.endsWith("/42") -> try { awaitCancellation() } finally { pendingCancelled = true }
                else -> error("No read expected after timeout: $path")
            }
        })
        val albums = collectAmsRatedGenreAlbums(catalog, "br", "k-pop", maxDurationMs = 1_000) {
            listOf("41", "42", "43")
        }
        assertEquals(listOf("41"), albums.map { it.identity.id })
        assertTrue(pendingCancelled)
        assertFalse(calls.any { it.endsWith("/43") })
    }

}
