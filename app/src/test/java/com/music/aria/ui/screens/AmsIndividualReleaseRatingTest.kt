package com.music.aria.ui.screens

import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebArtist
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebCatalog
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebOutcome
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.CatalogNativeIdentity
import com.music.aria.data.providers.CatalogSearchItem
import com.music.aria.data.providers.CatalogSearchKind
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence
import com.music.aria.ui.AppleMusicWebNativeDetail
import com.music.aria.ui.amsSearchTrack
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AmsIndividualReleaseRatingTest {
    private val artist = AppleMusicWebItem("44", AppleMusicWebKind.ARTIST, "br", "Example Artist")
    private val album = AppleMusicWebItem("987", AppleMusicWebKind.ALBUM, "br", "Example Release - EP",
        artistName = artist.title, artistId = artist.id, trackCount = 6)
    private val original = listOf("First", "Second", "Third")
    private val titles = original + listOf("Other (Japanese Version)", "Guest", "Extra")
    private val songs = titles.mapIndexed { index, title -> AppleMusicWebItem(
        (101 + index).toString(), AppleMusicWebKind.SONG, "br", title,
        artistName = if (index == 4) "Different Artist" else artist.title,
        trackNumber = index + 1, discNumber = 1,
        // The exact native album relationship proves parentage; no redundant ID or URL.
    ) }
    private val native = AppleMusicWebAlbum(album, songs, listOf(artist), false)

    private fun prepared(title: String, position: Int, albumName: String = "Example Release") =
        requireNotNull(SymfoniumCatalogRatingEvidence.fromVerifiedPath(
            "Music/Pop/Example Artist/$albumName/0$position $title.flac", 4.5,
        ))
    private val ratings = original.mapIndexed { index, title -> prepared(title, index + 1) }
    private fun page(source: AppleMusicWebAlbum = native): AppleSharedDetail = requireNotNull(
        appleMusicWebAsSharedDetail(source.identity.scopedId, AppleMusicWebNativeDetail.Album(source)),
    )
    private fun project(
        source: AppleMusicWebAlbum = native,
        alias: List<com.music.aria.data.listening.PreparedCatalogRating> = ratings,
        explicit: Set<String> = emptySet(),
        exact: List<com.music.aria.data.listening.PreparedCatalogRating> = emptyList(),
    ): Map<String, Double> {
        val page = page(source)
        val proof = page.amsIndividualReleaseRating ?: return emptyMap()
        val refs = page.metadataTracks.mapNotNull(::amsDetailRatingReference)
        val identities = refs.associate { it.externalId to CatalogLibraryLocalIdentityRepository.RatingIdentity(null, false) }
        return proof.project(refs, exact, alias, identities, explicit)
    }

    @Test fun threeBackedIndividualMembersProjectInSixTrackFamilyNotGuestOrAlternates() {
        val expected = songs.take(3).associate { it.scopedId to 4.5 }
        assertNull(page().amsPreparedReleaseRating) // a guest doesn't invalidate unrelated member proof
        assertEquals(expected, project())
        assertEquals(expected, project(alias = ratings + prepared(titles[3], 4) + prepared(titles[4], 5)))
        assertEquals(mapOf(songs[2].scopedId to 4.5), project(alias = ratings.takeLast(1)))
        assertEquals(expected - songs[0].scopedId, project(explicit = setOf(songs[0].scopedId)))
        val exactNote = prepared("First", 1, album.title)
        assertEquals(expected - songs[0].scopedId, project(exact = listOf(exactNote)))
    }

    @Test fun decodedCompleteAmsRelationshipDoesNotRequireRedundantSongAlbumFields() = runTest {
        val recovered = AppleMusicWebCatalog { _, path, _ ->
            assertEquals("/v1/catalog/br/albums/987", path)
            val tracks = songs.joinToString(",") {
                """{"id":"${it.id}","type":"songs","attributes":{"name":"${it.title}","artistName":"${it.artistName}",
                    "trackNumber":${it.trackNumber},"discNumber":${it.discNumber}}}"""
            }
            """{"data":[{"id":"987","type":"albums","attributes":{
                "name":"Example Release - EP","artistName":"Example Artist","trackCount":6
            },"relationships":{"artists":{"data":[{"id":"44","type":"artists","attributes":{"name":"Example Artist"}}]},
                "tracks":{"data":[$tracks]}}}]}"""
        }.albumOutcome("987", "br", followTrackPages = false)
        assertTrue(recovered is AppleMusicWebOutcome.Complete)
        val result = (recovered as AppleMusicWebOutcome.Complete<AppleMusicWebAlbum>).value
        assertEquals(3, project(result).size)
    }

    @Test fun memberConflictsAndWrongPositionsBlockOnlyCompetingRatings() {
        val rest = songs.subList(1, 3).associate { it.scopedId to 4.5 }
        assertEquals(rest, project(alias = ratings.drop(1) + prepared("First", 2)))
        assertEquals(rest, project(alias = ratings + ratings[0].copy(pathKey = "different")))
        assertEquals(rest, project(native.copy(tracks = listOf(songs[0].copy(albumId = "999")) + songs.drop(1))))
        assertEquals(rest, project(native.copy(tracks = listOf(songs[0].copy(albumName = "Other Edition")) + songs.drop(1))))
        assertEquals(rest, project(native.copy(tracks = songs.dropLast(1) + songs.last().copy(title = "First"))))
        assertEquals(emptyMap<String, Double>(), project(native.copy(possiblyTruncated = true)))
        assertEquals(emptyMap<String, Double>(), project(native.copy(identity = album.copy(title = "Example Release (Deluxe) - EP"))))
    }

    @Test fun searchAndArtistUseSameProvenParentAndDoNotChooseBetweenCompetingCatalogIds() = runTest {
        val first = songs.first().copy(storeUrl = "https://music.apple.com/br/album/example-release/987?i=101", albumName = album.title)
        val artistPage = requireNotNull(appleMusicWebAsSharedDetail(artist.scopedId, AppleMusicWebNativeDetail.Artist(
            AppleMusicWebArtist(artist, listOf(first), listOf(album), emptyList(), emptyList()),
        )))
        val track = artistPage.metadataTracks.single()
        val artistClaim = requireNotNull(amsRatingAlbumClaim(amsDetailRatingReference(track)!!, track.amsRatingAlbumRoute, null))
        val search = requireNotNull(amsSearchTrack(CatalogSearchItem(
            CatalogNativeIdentity(BuiltInProviderKeys.APPLE_MUSIC_WEB, CatalogSearchKind.TRACK, first.id, "br"),
            title = first.title, subtitle = artist.title, storeUrl = first.storeUrl, trackAlbumTitle = album.title,
            trackNumber = first.trackNumber, discNumber = first.discNumber,
        )))
        val searchClaim = requireNotNull(amsRatingAlbumClaim(amsSearchRatingReference(search)!!, search.albumBrowseId, search.appleStoreUrl))
        val alternate = searchClaim.copy(reference = searchClaim.reference.copy(externalId = "apple_music_web:br:song:202"))
        val identity = CatalogLibraryLocalIdentityRepository.RatingIdentity(null, false)
        val access = AmsRatingAlbumHydration({ true }, { {} }) { route -> page().takeIf { it.page.browseId == route } }
        suspend fun result(claims: List<AmsRatingAlbumClaim>) = hydrateAmsPreparedRatings(
            access, claims, ratings, mapOf(first.scopedId to identity, alternate.reference.externalId to identity),
            emptyList(), emptySet(),
            scores = { refs -> if (refs.any { it.albumTitle == "Example Release" }) ratings else emptyList() },
            folders = { emptyList() },
        ).ratings
        assertEquals(mapOf(first.scopedId to 4.5), result(listOf(artistClaim)))
        assertEquals(mapOf(first.scopedId to 4.5), result(listOf(searchClaim)))
        assertTrue(result(listOf(searchClaim, alternate)).isEmpty())
        // A believable-looking row for a grandfathered/sibling edition must not reuse this page.
        assertTrue(result(listOf(searchClaim.copy(albumRoute = "apple_music_web:br:album:999"))).isEmpty())
    }
}
