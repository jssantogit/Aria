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

    @Test fun completePairedInstrumentalsPermitOnlyTwoContiguousVocalScores() {
        val first = "Music/Pop/Synthetic Artist/Synthetic Release/01 First.flac"
        val second = "Music/Pop/Synthetic Artist/Synthetic Release/02 Second.flac"
        val third = "Music/Pop/Synthetic Artist/Synthetic Release/03 First (Instrumental).flac"
        val fourth = "Music/Pop/Synthetic Artist/Synthetic Release/04 Second (Instrumental).flac"
        val vocalFolder = SymfoniumCatalogRatingEvidence.prepareReleases(listOf(first, second)).single()
        val fullFolder = SymfoniumCatalogRatingEvidence.prepareReleases(listOf(first, second, third, fourth)).single()
        val scores = listOf(first, second, third).map {
            requireNotNull(SymfoniumCatalogRatingEvidence.fromVerifiedPath(it, 4.5))
        }
        val instrumentals = listOf(
            track.copy(id = "103", title = "First (Instrumental)", trackNumber = 3),
            next.copy(id = "104", title = "Second (Instrumental)", trackNumber = 4),
        )
        val full = source.copy(identity = album.copy(trackCount = 4), tracks = source.tracks + instrumentals)
        val proof = requireNotNull(verifiedAmsPreparedReleaseRating(full, true))
        assertEquals(vocalFolder.lookupKey, proof.vocalPrefix?.lookupKey)
        val refs = full.tracks.map {
            CatalogLibraryTrackReference("apple_music_web", it.scopedId, it.title, artist.title,
                albumTitle = album.title, trackNumber = it.trackNumber, discNumber = it.discNumber)
        }
        val identities = refs.associate { it.externalId to CatalogLibraryLocalIdentityRepository.RatingIdentity(null, false) }
        val vocals = setOf(track.scopedId, next.scopedId)
        fun show(fullMatches: List<com.music.aria.data.listening.PreparedCatalogRelease> = emptyList(),
            vocalMatches: List<com.music.aria.data.listening.PreparedCatalogRelease> = listOf(vocalFolder),
            exactVocalMatches: List<com.music.aria.data.listening.PreparedCatalogRelease> = emptyList(),
            explicit: Set<String> = emptySet(),
        ) = proof.project(refs, fullMatches, emptyList(), emptyList(), scores, identities, explicit,
            vocalMatches, exactVocalMatches).keys
        assertEquals(vocals, show())
        assertEquals(setOf(next.scopedId), show(explicit = setOf(track.scopedId)))
        assertEquals(vocals + instrumentals.first().scopedId, show(fullMatches = listOf(fullFolder)))
        assertTrue(show(fullMatches = listOf(fullFolder, fullFolder.copy(folderKey = "different"))).isEmpty())
        assertTrue(show(vocalMatches = listOf(vocalFolder, vocalFolder.copy(folderKey = "different"))).isEmpty())
        assertTrue(show(exactVocalMatches = listOf(vocalFolder)).isEmpty())
        assertNull(verifiedAmsPreparedReleaseRating(full, false))
        val remix = full.copy(tracks = full.tracks.take(3) + instrumentals.last().copy(title = "Second (Remix)"))
        assertNull(verifiedAmsPreparedReleaseRating(remix, true)?.vocalPrefix)
        val reorder = full.copy(tracks = full.tracks.take(2) + listOf(
            instrumentals.last().copy(trackNumber = 3), instrumentals.first().copy(trackNumber = 4),
        ))
        assertNull(verifiedAmsPreparedReleaseRating(reorder, true)?.vocalPrefix)
        val japanese = full.copy(tracks = full.tracks.take(3) + instrumentals.last().copy(title = "Second - Japanese Version"))
        assertNull(verifiedAmsPreparedReleaseRating(japanese, true)?.vocalPrefix)
    }

    @Test fun singletonNeedsAnExplicitSingleWithProvenSameAlbumMember() {
        val single = album.copy(title = "First - Single", isSingle = null, trackCount = 1)
        val member = track.copy(albumName = single.title)
        val source = AppleMusicWebAlbum(single, listOf(member), listOf(artist), false)
        val proof = requireNotNull(verifiedAmsPreparedReleaseRating(source, true))
        val file = "Music/Pop/Synthetic Artist/First/01 First.flac"
        val folder = SymfoniumCatalogRatingEvidence.prepareReleases(listOf(file)).single()
        val row = requireNotNull(SymfoniumCatalogRatingEvidence.fromVerifiedPath(file, 4.5))
        val ref = CatalogLibraryTrackReference("apple_music_web", member.scopedId, member.title, artist.title,
            albumTitle = single.title, trackNumber = 1, discNumber = 1)
        val identity = CatalogLibraryLocalIdentityRepository.RatingIdentity(null, false)
        assertEquals(mapOf(member.scopedId to 4.5), proof.project(listOf(ref), listOf(folder), emptyList(),
            emptyList(), listOf(row), mapOf(member.scopedId to identity), emptySet()))
        assertNull(verifiedAmsPreparedReleaseRating(source.copy(identity = single.copy(isSingle = false)), true))
        assertNull(verifiedAmsPreparedReleaseRating(source.copy(identity = single.copy(title = "First - EP"),
            tracks = listOf(member.copy(albumName = "First - EP"))), true))
        assertNull(verifiedAmsPreparedReleaseRating(source.copy(tracks = listOf(member.copy(albumId = null))), true))
        assertNotNull(verifiedAmsPreparedReleaseRating(source.copy(tracks = listOf(member.copy(albumId = null,
            storeUrl = "https://music.apple.com/br/album/first/99?i=101"))), true))
        assertNull(verifiedAmsPreparedReleaseRating(source.copy(tracks = listOf(member.copy(albumId = "98",
            storeUrl = "https://music.apple.com/br/album/first/99?i=101"))), true))
    }
}
