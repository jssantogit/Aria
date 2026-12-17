package com.music.aria.ui.screens

import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmsPreparedReleaseRatingTest {
    private val artist = AppleMusicWebItem("44", AppleMusicWebKind.ARTIST, "br", "Synthetic Artist")
    private val album = AppleMusicWebItem("99", AppleMusicWebKind.ALBUM, "br", "Synthetic Artist 2nd EP 'Synthetic Release'",
        artistName = artist.title, artistId = artist.id, trackCount = 2)
    private val track = AppleMusicWebItem("101", AppleMusicWebKind.SONG, "br", "First",
        artistName = artist.title, artistId = artist.id, albumId = album.id,
        albumName = "Synthetic Release", trackNumber = 1, discNumber = 1)
    private val next = track.copy(id = "102", title = "Second", trackNumber = 2)
    private val source = AppleMusicWebAlbum(album, listOf(track, next), listOf(artist), false)

    @Test fun onlyRecognizedFormatDecorationsCanBeSeparated() {
        assertEquals("Synthetic Release", amsPlainFolderTitle(album.title, artist.title, false))
        assertEquals("Synthetic Release", amsPlainFolderTitle("Synthetic Artist ‘Synthetic Release’ - Single", artist.title, true))
        assertEquals("Synthetic Release", amsPlainFolderTitle("Synthetic Release - EP", artist.title, false))
        assertNull(amsPlainFolderTitle(album.title, "Other Artist", false))
        assertNull(amsPlainFolderTitle(album.title, artist.title, true))
        assertNull(amsPlainFolderTitle("Synthetic Release (Deluxe) - EP", artist.title, false))
        assertNull(amsPlainFolderTitle("Synthetic Release (Live) - Single", artist.title, true))
        assertNull(amsPlainFolderTitle("Synthetic Release (Remastered) - Single", artist.title, true))
        assertNull(amsPlainFolderTitle("Synthetic Release", artist.title, null))
    }

    @Test fun sourceProofMustBeFullOrderedAndConsistent() {
        assertNotNull(verifiedAmsPreparedReleaseRating(source, true))
        assertNull(verifiedAmsPreparedReleaseRating(source, false))
        assertNull(verifiedAmsPreparedReleaseRating(source.copy(possiblyTruncated = true), true))
        assertNull(verifiedAmsPreparedReleaseRating(source.copy(tracks = listOf(next, track)), true))
        assertNull(verifiedAmsPreparedReleaseRating(source.copy(tracks = listOf(track, next.copy(albumId = "999"))), true))
        assertNull(verifiedAmsPreparedReleaseRating(source.copy(tracks = listOf(track, next.copy(albumName = "Different Edition"))), true))
        assertNull(verifiedAmsPreparedReleaseRating(source.copy(tracks = listOf(track, next.copy(
            storeUrl = "https://music.apple.com/br/album/other/999?i=102",
        ))), true))
        assertNull(verifiedAmsPreparedReleaseRating(source.copy(
            identity = album.copy(trackCount = 1), tracks = listOf(track),
        ), true))
    }

    @Test fun fullPhysicalFolderIsRequiredAndExactEvidenceAndExplicitClearWin() {
        val file1 = "Music/Pop/Synthetic Artist/Synthetic Release/01 First.flac"
        val file2 = "Music/Pop/Synthetic Artist/Synthetic Release/02 Second.m4a"
        val paths = listOf(file1, file2)
        val folder = SymfoniumCatalogRatingEvidence.prepareReleases(paths).single()
        val release = requireNotNull(verifiedAmsPreparedReleaseRating(source, true))
        assertEquals(folder.lookupKey, release.lookupKey)
        val rows = listOf(requireNotNull(SymfoniumCatalogRatingEvidence.fromVerifiedPath(file1, 4.5)))
        val refs = source.tracks.map {
            CatalogLibraryTrackReference("apple_music_web", it.scopedId, it.title, artist.title,
                albumTitle = album.title, trackNumber = it.trackNumber, discNumber = it.discNumber)
        }
        val identities = refs.associate { it.externalId to CatalogLibraryLocalIdentityRepository.RatingIdentity(null, false) }
        fun project(folders: List<com.music.aria.data.listening.PreparedCatalogRelease>,
            exact: List<com.music.aria.data.listening.PreparedCatalogRelease> = emptyList(),
            explicit: Set<String> = emptySet(),
        ) = release.project(refs, folders, exact, emptyList(), rows, identities, explicit)
        assertEquals(mapOf(track.scopedId to 4.5), project(listOf(folder)))
        assertTrue(project(emptyList()).isEmpty())
        assertTrue(project(listOf(folder), explicit = setOf(track.scopedId)).isEmpty())
        val copies = SymfoniumCatalogRatingEvidence.prepareReleases(paths + paths.map { it.replace("/Pop/", "/Copy/") })
        assertEquals(2, copies.size)
        assertTrue(project(copies).isEmpty())
        assertTrue(project(listOf(folder), exact = listOf(folder.copy(lookupKey = release.exactLookupKey))).isEmpty())
        val malformed = SymfoniumCatalogRatingEvidence.prepareReleases(paths + file2.replace("02 Second.m4a", "unknown.flac"))
        assertTrue(malformed.isEmpty())
    }
}
