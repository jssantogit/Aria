package com.music.aria

import com.music.aria.data.LocalGroups
import com.music.aria.data.model.BrowseType
import com.music.aria.data.model.Song
import com.music.aria.download.DownloadedCollection
import com.music.aria.download.Downloads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalGroupsTest {

    private fun song(id: String, title: String, artist: String = "Artist", album: String? = "Album", track: Int? = null) =
        Song(videoId = id, title = title, artist = artist, thumbnailUrl = null, albumName = album, trackNumber = track)

    @Test
    fun artistReleaseShelvesKeepActualAlbumMembershipAndDoNotInventMissingAlbums() {
        val songs = listOf(
            song("a", "Track A", album = "Album One"),
            song("b", "Track B", album = "Album One"),
            song("c", "Track C", album = "Single Candidate"),
            song("d", "Loose Track", album = null),
        )
        val shelves = LocalGroups.artistReleaseShelves(
            LocalGroups.artistPageId("local:all", "Artist"), songs,
        )
        assertEquals(listOf("Álbuns", "Singles e EPs"), shelves.map { it.title })
        assertEquals("Album One", shelves.first().items.single().title)
        assertEquals("Single Candidate", shelves.last().items.single().title)
        assertTrue(shelves.flatMap { it.items }.all {
            LocalGroups.typeOf(it.browseId!!) == BrowseType.ALBUM
        })
    }

    @Test
    fun pageIds_roundTripNamesWithColons() {
        val id = LocalGroups.albumPageId("local:downloads", "Live: At The Hall")
        assertEquals("local:downloads", LocalGroups.folderOf(id))
        assertEquals(BrowseType.ALBUM, LocalGroups.typeOf(id))
        assertFalse(LocalGroups.isArtist(id))

        val artist = LocalGroups.artistPageId("local:all", "AC/DC")
        assertEquals("local:all", LocalGroups.folderOf(artist))
        assertEquals(BrowseType.ARTIST, LocalGroups.typeOf(artist))
        assertTrue(LocalGroups.isArtist(artist))
    }

    @Test
    fun folderOf_ignoresEverythingElse() {
        assertNull(LocalGroups.folderOf("local:downloads"))
        assertNull(LocalGroups.folderOf(Downloads.pageIdFor("MPREb_x")))
        assertNull(LocalGroups.folderOf("local:group:bogus:all:x"))
        assertNull(LocalGroups.folderOf(null))
    }

    @Test
    fun songsOf_rebuildsTheGroupInReleaseOrder() {
        val folder = listOf(
            song("b", "B", album = "Live: At The Hall", track = 2),
            song("x", "X", album = "Other"),
            song("a", "A", album = "Live: At The Hall", track = 1),
        )
        val id = LocalGroups.albumPageId("local:all", "Live: At The Hall")
        assertEquals(listOf("a", "b"), LocalGroups.songsOf(id, folder).map { it.videoId })
    }

    @Test
    fun albumsOf_namedReleaseWinsOverItsOwnTags() {
        val tracks = listOf(song("a", "A", album = "Record"), song("b", "B", album = "Tagged"))
        val downloaded = DownloadedCollection(
            id = "MPREb_1",
            title = "record",
            subtitle = "",
            thumbnailUrl = "art",
            playlist = false,
            songs = listOf(tracks[0]),
        )
        val albums = LocalGroups.albumsOf("local:downloads", tracks, listOf(downloaded))
        assertEquals(listOf("record", "Tagged"), albums.map { it.title })
        assertEquals(Downloads.pageIdFor("MPREb_1"), albums[0].browseId)
        assertEquals("MPREb_1", albums[0].downloadId)
        assertEquals("Artist", albums[0].subtitle)
        assertNull(albums[1].downloadId)
    }

    private fun acquired(id: String, edition: String, disc: Int, track: Int, type: String = "Album") =
        song(id, id, album = "Same Title", track = track).copy(
            localAcquisitionFingerprint = "a4-receipt:" + "a".repeat(64),
            acquiredCatalogBibliography = com.music.aria.data.model.AcquiredCatalogBibliography(
                releaseMbid = edition, discNumber = disc, releaseType = type, albumArtist = "Album Artist",
            ),
        )

    @Test
    fun acquiredEditionsRemainSeparateAndReopenInDiscOrder() {
        val one = "00000000-0000-0000-0000-000000000001"
        val two = "00000000-0000-0000-0000-000000000002"
        val tracks = listOf(acquired("disc2", one, 2, 1), acquired("disc1", one, 1, 2),
            acquired("ep", two, 1, 1, "EP"))
        val groups = LocalGroups.albumsOf("local:all", tracks, emptyList())
        assertEquals(2, groups.size)
        assertEquals(2, groups.map { it.browseId }.distinct().size)
        val album = groups.single { it.songs.size == 2 }
        assertEquals("Album Artist", album.subtitle)
        assertEquals(listOf("disc1", "disc2"), LocalGroups.songsOf(album.browseId, tracks).map { it.videoId })
        assertTrue(LocalGroups.songsOf(LocalGroups.albumPageId("local:all", "Same Title"), tracks).isEmpty())
        val shelves = LocalGroups.artistReleaseShelves(LocalGroups.artistPageId("local:all", "Artist"), tracks)
        assertEquals(listOf("Álbuns", "Singles e EPs"), shelves.map { it.title })
        assertTrue(LocalGroups.songsOf(album.browseId, tracks.drop(2)).isEmpty())
    }

    @Test
    fun unverifiedAndPartialCollectionsCannotHideAnotherExactEdition() {
        val one = "00000000-0000-0000-0000-000000000001"
        val two = "00000000-0000-0000-0000-000000000002"
        val a = acquired("a", one, 1, 1)
        val b = acquired("b", one, 1, 2)
        val c = acquired("c", two, 1, 1)
        val old = acquired("old", two, 1, 1).copy(localAcquisitionFingerprint = null)
        val collection = DownloadedCollection(id = "record", title = "Same Title", subtitle = "", thumbnailUrl = null, playlist = false, songs = listOf(a))
        val groups = LocalGroups.albumsOf("local:downloads", listOf(a,b,c,old), listOf(collection))
        assertEquals(3, groups.count { it.downloadId == null })
        assertTrue(groups.any { it.downloadId == null && it.songs.singleOrNull()?.videoId == "old" })
        assertEquals(setOf("a","b"), groups.single { it.songs.size == 2 }.songs.map { it.videoId }.toSet())
        assertEquals(listOf("old"), LocalGroups.songsOf(LocalGroups.albumPageId("local:downloads", "Same Title"),
            listOf(a,b,c,old)).map { it.videoId })
    }
}
