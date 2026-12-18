package com.music.aria.ui.screens

import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebPage
import com.music.aria.data.stats.RatingsBackupFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmsSmartPlaylistArchiveHydrationTest {
    private fun song(path: String, rating: Int = 10, document: String = path) =
        """{"file":"$path","userRating":$rating,"externalId":"content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3A$document"}"""

    private fun json(vararg rows: String) =
        """[{"providerId":6,"providerUuid":"fixture","songs":[${rows.joinToString(",")}],"albums":[],"artists":[],"genres":[]}]"""

    private val owner = AppleMusicWebItem("555", AppleMusicWebKind.ARTIST, "br", "Sample Band")
    private val release = AppleMusicWebItem("123", AppleMusicWebKind.ALBUM, "br", "Short Release - EP", artistName = owner.title,
        artistId = owner.id, trackCount = 3, isSingle = false)
    private val native = AppleMusicWebAlbum(release, listOf("First", "Second", "Third").mapIndexed { i, title ->
        AppleMusicWebItem("${999 + i}", AppleMusicWebKind.SONG, "br", title, artistName = owner.title,
            artistId = owner.id, discNumber = 1, trackNumber = i + 1)
    }, listOf(owner), false)
    private val first = "Music/Rock/Sample Band/Short Release/01 First.mp3"
    private val second = "Music/Rock/Sample Band/Short Release/02 Second.mp3"
    private val wrong = "Music/Rock/Sample Band/Short Release/02 Other.mp3"

    @Test fun exactNativeParentAllowsAnOrderedSparseReleaseWithoutRequiringSiblingRatings() {
        val hint = RatingsBackupFormat.symfoniumPlaylistHints(json(song(first), song(second, 0))).single()
        assertEquals("Sample Band Short Release", hint.amsReleaseSearchTerm())
        assertFalse(hint.toString().contains("Sample Band"))
        assertTrue(hint.provesAmsRelease(release, native))
        assertFalse(hint.provesAmsRelease(release, native.copy(possiblyTruncated = true)))
        assertFalse(hint.provesAmsRelease(release, native.copy(tracks = native.tracks.reversed())))
        assertFalse(hint.provesAmsRelease(release, native.copy(tracks = native.tracks.map { it.copy(albumId = "9999") })))
        assertFalse(hint.provesAmsRelease(release, native.copy(artists = listOf(owner.copy(id = "111")))))
        val wrongHint = RatingsBackupFormat.symfoniumPlaylistHints(json(song(first), song(wrong))).single()
        assertFalse(wrongHint.provesAmsRelease(release, native))
    }

    @Test fun invalidSafUnratedFoldersAndCompetingDirectoriesNeverSupplyQueries() {
        assertTrue(RatingsBackupFormat.symfoniumPlaylistHints(json(song(first), song(second, document = wrong))).isEmpty())
        assertTrue(RatingsBackupFormat.symfoniumPlaylistHints(json(song(first, 0), song(second, 0))).isEmpty())
        assertTrue(RatingsBackupFormat.symfoniumPlaylistHints(
            json(song(first), song(first.replace("Music/Rock/", "Music/Pop/"))),
        ).isEmpty())
    }

    @Test fun neverQueriesWithoutConsentAndBoundsWorkForEachBatch() = runBlocking {
        val one = RatingsBackupFormat.symfoniumPlaylistHints(json(song(first), song(second))).single()
        val pending = List(AMS_ARCHIVE_RELEASE_BATCH + 1) { one }
        var searchCalls = 0
        var albumCalls = 0
        var saved = 0
        suspend fun run(approved: Boolean, more: Boolean = false, ambiguous: Boolean = false): AmsArchiveHydrationProgress =
            hydrateAmsPlaylistArchiveBatch(pending, 0, "br", approved, { true }, { {} },
                { term, limit ->
                    searchCalls++
                    assertEquals("Sample Band Short Release", term)
                    assertEquals(AMS_ARCHIVE_SEARCH_LIMIT, limit)
                    AppleMusicWebPage(if (ambiguous) listOf(release, release.copy(id = "999")) else listOf(release),
                        1, limit, more)
                },
                { id -> albumCalls++; assertEquals(release.id, id); native },
                { saved++ })
        assertEquals(AmsArchiveHydrationProgress(0, 0, pending.size, true), run(false))
        assertEquals(0, searchCalls)
        assertEquals(4, run(true, more = true).examined)
        assertEquals(0, albumCalls)
        assertEquals(0, run(true, ambiguous = true).admitted)
        assertEquals(0, albumCalls)
        assertEquals(AmsArchiveHydrationProgress(4, 4, 1, true), run(true))
        assertEquals(4, albumCalls)
        assertEquals(4, saved)
    }

    @Test fun revocationDuringFetchDoesNotSaveAnyMetadata() = runBlocking {
        val hint = RatingsBackupFormat.symfoniumPlaylistHints(json(song(first), song(second))).single()
        var current = true
        var saved = 0
        val result = hydrateAmsPlaylistArchiveBatch(listOf(hint), 0, "br", true, { current }, { {} },
            { _, limit -> AppleMusicWebPage(listOf(release), 1, limit, false) },
            { current = false; native }, { saved++ })
        assertFalse(result.routeCurrent)
        assertEquals(0, saved)
    }
}
