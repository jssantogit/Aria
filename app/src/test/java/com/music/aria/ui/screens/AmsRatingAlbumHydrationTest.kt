package com.music.aria.ui.screens

import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebArtist
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebCatalog
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebOutcome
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

class AmsRatingAlbumHydrationTest {
    private val artist = AppleMusicWebItem("44", AppleMusicWebKind.ARTIST, "br", "Synthetic Artist")
    private val album = AppleMusicWebItem("987", AppleMusicWebKind.ALBUM, "br", "Synthetic Artist 2nd EP 'Synthetic Release'",
        artistName = artist.title, artistId = artist.id, trackCount = 2)
    private val song = AppleMusicWebItem("123", AppleMusicWebKind.SONG, "br", "First",
        artistName = artist.title, artistId = artist.id, albumId = album.id,
        albumName = album.title, trackNumber = 1, discNumber = 1,
        storeUrl = "https://music.apple.com/br/album/synthetic-release/987?i=123")
    private val first = "Music/Pop/Synthetic Artist/Synthetic Release/01 First.flac"
    private val second = "Music/Pop/Synthetic Artist/Synthetic Release/02 Second.flac"
    private val rating = requireNotNull(SymfoniumCatalogRatingEvidence.fromVerifiedPath(first, 4.5))
    private val folder = SymfoniumCatalogRatingEvidence.prepareReleases(listOf(first, second)).single()
    private val identity = CatalogLibraryLocalIdentityRepository.RatingIdentity(null, false)

    private fun artistClaim(source: AppleMusicWebItem = song): AmsRatingAlbumClaim? {
        val native = AppleMusicWebNativeDetail.Artist(AppleMusicWebArtist(
            artist, listOf(source), emptyList(), listOf(album), emptyList(),
        ))
        val track = appleMusicWebAsSharedDetail(artist.scopedId, native)?.metadataTracks?.single() ?: return null
        val ref = amsDetailRatingReference(track) ?: return null
        return amsRatingAlbumClaim(ref, track.amsRatingAlbumRoute, null)
    }

    private fun searchClaim(): AmsRatingAlbumClaim {
        val row = amsSearchTrack(CatalogSearchItem(
            CatalogNativeIdentity(BuiltInProviderKeys.APPLE_MUSIC_WEB, CatalogSearchKind.TRACK, "123", "br"),
            title = song.title, subtitle = artist.title,
            storeUrl = song.storeUrl, trackAlbumTitle = album.title, trackNumber = 1, discNumber = 1,
            // The verified song-linked URL proves the exact parent when this
            // actual search adapter field is absent on the provider response.
            albumNativeId = null,
        ))!!
        return amsRatingAlbumClaim(amsSearchRatingReference(row)!!, row.albumBrowseId, row.appleStoreUrl)!!
    }

    private fun sourceAlbum(tracks: List<AppleMusicWebItem> = listOf(song, song.copy(
        id = "124", title = "Second", trackNumber = 2, storeUrl = null,
    ))) = AppleMusicWebAlbum(album, tracks, listOf(artist), false)

    private suspend fun project(
        access: AmsRatingAlbumHydration, claim: AmsRatingAlbumClaim, notes: List<com.music.aria.data.listening.PreparedCatalogRating> = listOf(rating),
        explicit: Set<String> = emptySet(),
    ): HydratedAmsRatings = hydrateAmsPreparedRatings(
        access, listOf(claim), notes, mapOf(song.scopedId to identity), emptyList(), explicit,
        scores = { refs -> if (refs.none { it.albumTitle == "Synthetic Release" }) emptyList() else listOf(rating) },
        folders = { key -> listOf(folder).filter { it.lookupKey == key } },
    )

    @Test fun artistAndSearchRowsGetTheSameSavedRatingOnlyAfterNativeAlbumProof() = runTest {
        var requests = 0
        val access = AmsRatingAlbumHydration({ true }, { {} }) { route ->
            val decoded = AppleMusicWebCatalog { _, path, _ ->
                assertEquals("/v1/catalog/br/albums/987", path)
                requests++
                """{"data":[{"id":"987","type":"albums","attributes":{
                    "name":"${album.title}","artistName":"Synthetic Artist","trackCount":2
                },"relationships":{"artists":{"data":[{"id":"44","type":"artists","attributes":{"name":"Synthetic Artist"}}]},
                    "tracks":{"data":[
                    {"id":"123","type":"songs","attributes":{"name":"First","artistName":"Synthetic Artist","trackNumber":1,"discNumber":1}},
                    {"id":"124","type":"songs","attributes":{"name":"Second","artistName":"Synthetic Artist","trackNumber":2,"discNumber":1}}
                    ]}}}]}"""
            }.albumOutcome("987", "br", followTrackPages = false)
            (decoded as? AppleMusicWebOutcome.Complete)?.let {
                appleMusicWebAsSharedDetail(route, AppleMusicWebNativeDetail.Album(it.value))
            }
        }
        val firstClaim = requireNotNull(artistClaim())
        assertTrue(project(access, firstClaim, notes = emptyList()).ratings.isEmpty())
        assertEquals(0, requests)
        assertEquals(mapOf(song.scopedId to 4.5), project(access, firstClaim).ratings)
        assertEquals(mapOf(song.scopedId to 4.5), project(access, searchClaim()).ratings)
        assertEquals(1, requests)
        assertTrue(project(access, searchClaim(), explicit = setOf(song.scopedId)).ratings.isEmpty())
    }

    @Test fun wrongExplicitParentPartialAlbumAndRevokedEvidenceCannotPublish() = runTest {
        assertNull(artistClaim(song.copy(albumId = "999")))
        assertNull(provenAmsRatingAlbumRoute(song.scopedId, "apple_music_web:br:album:999", song.storeUrl))
        assertNull(provenAmsRatingAlbumRoute(song.scopedId, null, song.storeUrl?.replace("?i=123", "?i=124")))
        val claim = requireNotNull(artistClaim())
        val partial = AmsRatingAlbumHydration({ true }, { {} }) { route ->
            appleMusicWebAsSharedDetail(route, AppleMusicWebNativeDetail.Album(sourceAlbum()), incomplete = true)
        }
        assertTrue(project(partial, claim).ratings.isEmpty())
        val wrong = AmsRatingAlbumHydration({ true }, { {} }) { route ->
            val full = sourceAlbum()
            appleMusicWebAsSharedDetail(route, AppleMusicWebNativeDetail.Album(
                full.copy(tracks = listOf(full.tracks[0].copy(id = "125", storeUrl = null), full.tracks[1])),
            ))
        }
        assertTrue(project(wrong, claim).ratings.isEmpty())
        var current = true
        val revoked = AmsRatingAlbumHydration({ current }, { {} }) { route ->
            current = false
            appleMusicWebAsSharedDetail(route, AppleMusicWebNativeDetail.Album(sourceAlbum()))
        }
        assertTrue(project(revoked, claim).ratings.isEmpty())
    }

    @Test fun artistAndSearchReuseTheVocalProofWithoutPropagatingToInstrumentals() = runTest {
        var roots = 0
        val access = AmsRatingAlbumHydration({ true }, { {} }) { route ->
            roots++
            val original = sourceAlbum()
            val complete = original.copy(
                identity = original.identity.copy(trackCount = 4),
                tracks = original.tracks + original.tracks.mapIndexed { index, track ->
                    track.copy(id = (125 + index).toString(), title = "${track.title} (Instrumental)",
                        trackNumber = 3 + index, storeUrl = null)
                },
            )
            appleMusicWebAsSharedDetail(route, AppleMusicWebNativeDetail.Album(complete))
        }
        val artist = project(access, requireNotNull(artistClaim()))
        val search = project(access, searchClaim())
        assertEquals(mapOf(song.scopedId to 4.5), artist.ratings)
        assertEquals(artist.ratings, search.ratings)
        assertEquals(1, artist.vocalStars)
        assertEquals(1, search.vocalStars)
        assertEquals(1, roots)
    }

    @Test fun boundedCheckReadsOnlyFirstProviderPageAndNeverMoreThanTwoRoots() = runTest {
        var pages = 0
        val result = AppleMusicWebCatalog { _, path, _ ->
            pages++
            assertEquals("/v1/catalog/br/albums/987", path)
            """{"data":[{"id":"987","type":"albums","attributes":{
                "name":"${album.title}","artistName":"Synthetic Artist","trackCount":3
            },"relationships":{"tracks":{"data":[{"id":"123","type":"songs","attributes":{"name":"First"}}],
                "next":"/v1/catalog/br/albums/987/tracks?offset=1"}}}]}"""
        }.albumOutcome("987", "br", followTrackPages = false)
        assertTrue(result is AppleMusicWebOutcome.Partial)
        assertEquals(1, pages)
        var roots = 0
        val access = AmsRatingAlbumHydration({ true }, { {} }) { roots++; null }
        listOf("987", "988", "987", "989", "988").forEach { access.load("apple_music_web:br:album:$it") }
        assertEquals(2, roots)
    }
}
