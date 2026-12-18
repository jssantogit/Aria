package com.music.aria.data.stats

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence.PlaylistHint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AmsOnlineRatingsRestoreTest {
    private class Cursor : AmsRestoreCursor {
        val writes = mutableListOf<Int>()
        var digest: String? = null
        override fun load(archive: String): Int {
            assertTrue(archive.matches(Regex("[0-9a-f]{64}")))
            assertTrue(digest == null || digest == archive)
            digest = archive
            return writes.lastOrNull() ?: 0
        }
        override fun save(archive: String, position: Int) { assertEquals(digest, archive); writes += position }
    }

    private fun hint(artist: String, album: String, vararg tracks: Pair<Int, String>): PlaylistHint =
        SymfoniumCatalogRatingEvidence.playlistHints(tracks.map { (n, name) ->
            "Music/Fixture/Genre/$artist/$album/${n.toString().padStart(2, '0')} $name.mp3" to true
        }).single()

    private fun album(id: Int, artist: String, title: String, names: List<String>): AppleMusicWebAlbum {
        val owner = AppleMusicWebItem("100", AppleMusicWebKind.ARTIST, "br", artist)
        val identity = AppleMusicWebItem(id.toString(), AppleMusicWebKind.ALBUM, "br", title,
            artistName = artist, artistId = owner.id, trackCount = names.size)
        return AppleMusicWebAlbum(identity, names.mapIndexed { i, name ->
            AppleMusicWebItem((id * 100 + i).toString(), AppleMusicWebKind.SONG, "br", name,
                artistName = artist, artistId = owner.id, albumId = identity.id, albumName = title,
                discNumber = 1, trackNumber = i + 1, genreNames = listOf("Synthetic Genre"))
        }, listOf(owner), false)
    }

    private fun page(vararg items: AppleMusicWebItem, more: Boolean = false) =
        AppleMusicWebPage(items.toList(), 1, 12, more)

    private fun fixtures(size: Int): Pair<List<PlaylistHint>, List<AppleMusicWebAlbum>> {
        val tracks = listOf("Private Fixture Track A", "Private Fixture Track B")
        return (1..size).map { hint("Fixture Artist", "Album $it", 1 to tracks[0], 2 to tracks[1]) } to
            (1..size).map { album(400 + it, "Fixture Artist", "Album $it", tracks) }
    }

    @Test fun oneAuthorizationCanAdvanceAll116GroupsAcrossSerialCohortsWithoutTrackRequests() = runBlocking {
        val (groups, albums) = fixtures(116)
        val byTerm = albums.associateBy { "Fixture Artist ${it.identity.title}" }
        val native = albums.associateBy { it.identity.id }
        val cursor = Cursor()
        val checked = mutableListOf<Int>()
        var pauses = 0
        var albumReads = 0
        val batches = mutableListOf<Int>()
        val result = searchUnknownAmsRestoreReleases(groups, groups.flatMap { it.ratedKeys }.toSet(),
            emptyList(), cursor, { true },
            search = { term ->
                assertFalse(term.contains("Private") || term.contains('/'))
                page(byTerm.getValue(term).identity)
            }, album = { albumReads++; native.getValue(it) },
            promote = { releases, keys ->
                batches += releases.size
                assertEquals(releases.size * 2, keys.size)
                keys.size to 0
            }, onProgress = { checked += it.checked }, pause = { pauses++ })
        assertEquals("completed", result.reason)
        assertEquals(116, albumReads)
        assertEquals(116, result.searched)
        assertEquals(232, result.linked)
        assertEquals(listOf(12, 12, 12, 12, 12, 12, 12, 12, 12, 8), batches)
        assertEquals(9, pauses)
        assertEquals(116, checked.last())
        assertEquals(checked.drop(1), cursor.writes)
    }

    @Test fun partialAmbiguousAndKnownAlbumsNeverTriggerAnUnjustifiedAlbumRead() = runBlocking {
        val (groups, visible) = fixtures(4)
        val byTerm = visible.associateBy { "Fixture Artist ${it.identity.title}" }
        val fetched = mutableListOf<String>()
        val cursor = Cursor()
        val result = searchUnknownAmsRestoreReleases(groups, groups.flatMap { it.ratedKeys }.toSet(),
            listOf(visible[0].identity), cursor, { true },
            search = { term ->
                val hit = byTerm.getValue(term).identity
                when (term) {
                    "Fixture Artist Album 1" -> error("known")
                    "Fixture Artist Album 2" -> page(hit, more = true)
                    "Fixture Artist Album 3" -> page(hit, hit.copy(id = "900"))
                    else -> page(hit)
                }
            }, album = { id -> fetched += id; visible.last().copy(possiblyTruncated = true) },
            promote = { _, _ -> error("All unproved") }, pause = {})
        assertEquals(listOf(visible.last().identity.id), fetched)
        assertEquals(3, result.searched)
        assertEquals(0, result.linked)
        assertEquals(4, result.checked)
    }

    @Test fun cancellationLeavesCommittedCohortsAndAnExplicitReplayResumesWithoutRepeatingThem() = runBlocking {
        val (groups, albums) = fixtures(15)
        val pending = groups.flatMap { it.ratedKeys }.toSet()
        val cursor = Cursor()
        val byTerm = albums.associateBy { "Fixture Artist ${it.identity.title}" }
        val native = albums.associateBy { it.identity.id }
        val first = mutableListOf<String>()
        val later = mutableListOf<String>()
        val inFlight = CompletableDeferred<Unit>()
        val active = async {
            searchUnknownAmsRestoreReleases(groups, pending, emptyList(), cursor, { true },
                search = {
                    first += it
                    if (first.size == 13) {
                        inFlight.complete(Unit)
                        awaitCancellation()
                    } else page(byTerm.getValue(it).identity)
                }, album = { native.getValue(it) }, promote = { _, keys -> keys.size to 0 }, pause = {})
        }
        inFlight.await()
        active.cancelAndJoin()
        assertEquals(listOf(12), cursor.writes)
        val result = searchUnknownAmsRestoreReleases(groups, pending, emptyList(), cursor, { true },
            search = { later += it; page(byTerm.getValue(it).identity) },
            album = { native.getValue(it) }, promote = { _, keys -> keys.size to 0 }, pause = {})
        assertEquals(3, later.size)
        assertTrue(later.none { it in first.take(12) })
        assertEquals(first.last(), later.first())
        assertEquals(6, result.linked)
        assertEquals(15, result.checked)
    }

    @Test fun publicReleaseShapesRequireVocalOrPortableMemberEvidenceAndNeverForeignVariants() = runBlocking {
        val groups = listOf(
            hint("NewJeans", "How Sweet", 1 to "How Sweet", 2 to "Bubble Gum"),
            hint("NewJeans", "Supernatural", 1 to "Supernatural", 2 to "Right Now"),
            hint("ARTMS", "_Dall_", 1 to "Fixture Adjacent Track", 8 to "Unf_Air"),
        )
        val releases = listOf(
            album(800, "NewJeans", "How Sweet - EP",
                listOf("How Sweet", "Bubble Gum", "How Sweet (Instrumental)", "Bubble Gum (Instrumental)")),
            album(801, "NewJeans", "Supernatural - Single",
                listOf("Supernatural", "Right Now", "Supernatural (Instrumental)", "Right Now (Instrumental)")),
            album(802, "ARTMS", "<Dall>", (1..11).map { when (it) {
                1 -> "Fixture Adjacent Track"
                8 -> "Unf/Air"
                else -> "Synthetic Member $it"
            } }),
        )
        val titles = mapOf("NewJeans How Sweet" to releases[0], "NewJeans Supernatural" to releases[1],
            "ARTMS _Dall_" to releases[2])
        val provided = mutableListOf<String>()
        val outcome = searchUnknownAmsRestoreReleases(groups, groups.flatMap { it.ratedKeys }.toSet(),
            emptyList(), Cursor(), { true }, search = { term -> page(titles.getValue(term).identity) },
            album = { id -> releases.single { it.identity.id == id } }, promote = { proved, keys ->
                provided += proved.map { it.identity.id }; keys.size to 0
            }, pause = {})
        assertEquals(setOf("800", "801", "802"), provided.toSet())
        assertEquals(6, outcome.linked)
        val forbidden = hint("NewJeans", "How Sweet", 1 to "How Sweet (Instrumental)", 2 to "Bubble Gum")
        val rejected = searchUnknownAmsRestoreReleases(listOf(forbidden), forbidden.ratedKeys,
            emptyList(), Cursor(), { true }, search = { page(releases[0].identity) },
            album = { releases[0] }, promote = { _, _ -> error("Variant was not proven") }, pause = {})
        assertEquals(0, rejected.linked)
    }
}
