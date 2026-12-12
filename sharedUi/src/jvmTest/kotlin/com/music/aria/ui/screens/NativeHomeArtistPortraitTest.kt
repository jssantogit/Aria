package com.music.aria.ui.screens

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeHomeArtistPortraitTest {
    @Test fun nativeAmsPortraitKeepsItsProviderVerifiedCdnVariant() {
        val url = "https://is1-ssl.mzstatic.com/image/thumb/example/400x400cc.jpg"
        org.junit.Assert.assertEquals(url, nativeShelfArtworkModel("apple_music_web:br:artist:123", url))
        org.junit.Assert.assertNull(nativeShelfArtworkModel("itunes:br:artist:123", url))
    }

    @Test fun typedArtistRoutesUseTheSameCircularShelfGeometry() {
        assertTrue(homeShelfUsesArtistPortrait("catalog:ARTIST:aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"))
        assertTrue(homeShelfUsesArtistPortrait("itunes:br:artist:123"))
        assertTrue(homeShelfUsesArtistPortrait("discogs:artist:123"))
    }

    @Test fun releaseGenrePlaylistAndMalformedRoutesRetainTheirOwnGeometry() {
        for (route in listOf(null, "Artista", "local:all",
            "catalog:RELEASE:aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
            "catalog:GENRE:k-pop", "itunes:br:album:123",
            "itunes:br:artist:0", "discogs:release:123",
            "discogs:artist:123/extra", "discogs:artist:0")) {
            assertFalse(route, homeShelfUsesArtistPortrait(route))
        }
    }
    @Test fun editorialArtworkIsDisplayOnlyAndRequiresExactDiscogsReleaseAndLargeImage() {
        val id = "discogs:release:123"
        val proof = EditorialShelfArtwork(
            "https://is1-ssl.mzstatic.com/image/thumb/example/600x600bb.jpg",
            "https://music.apple.com/br/album/example/123",
            "badge",
        )
        val map = mapOf(id to proof, "discogs:artist:123" to proof,
            "itunes:br:album:123" to proof)
        org.junit.Assert.assertEquals(proof, editorialShelfArtworkFor(id, map))
        org.junit.Assert.assertNull(editorialShelfArtworkFor("discogs:release:124", map))
        org.junit.Assert.assertNull(editorialShelfArtworkFor("discogs:artist:123", map))
        org.junit.Assert.assertNull(editorialShelfArtworkFor("itunes:br:album:123", map))
        org.junit.Assert.assertNull(editorialShelfArtworkFor(id, mapOf(id to
            proof.copy(artworkUrl = proof.artworkUrl.replace("600x600", "100x100")))))
    }

    @Test fun loadedAppleArtworkMustBelongToTheExactPromotedAsset() {
        val proof = EditorialShelfArtwork(
            "https://is1-ssl.mzstatic.com/image/thumb/example/600x600bb.jpg",
            "https://music.apple.com/br/album/example/123", "badge",
        )
        org.junit.Assert.assertTrue(editorialShelfArtworkLoaded(proof, proof.artworkUrl))
        org.junit.Assert.assertTrue(editorialShelfArtworkLoaded(proof,
            proof.artworkUrl.replace("600x600", "100x100")))
        org.junit.Assert.assertFalse(editorialShelfArtworkLoaded(proof,
            proof.artworkUrl.replace("example", "different")))
        org.junit.Assert.assertFalse(editorialShelfArtworkLoaded(proof, null))
        org.junit.Assert.assertFalse(editorialShelfArtworkLoaded(proof, 123))
    }

    @Test fun discogsAttributionLinksOnlyExactTypedSourceIdentities() {
        org.junit.Assert.assertEquals("https://www.discogs.com/release/123",
            discogsAttributionUrlFor("discogs:release:123"))
        org.junit.Assert.assertEquals("https://www.discogs.com/artist/456",
            discogsAttributionUrlFor("discogs:artist:456"))
        for (id in listOf(null, "discogs:master:123", "discogs:release:0",
            "discogs:release:0123", "discogs:release:123/extra", "discogs:artist:123?x=y",
            "discogs:release:1234567890123", "itunes:br:album:123", "local:all",
            "https://example.com/123")) {
            org.junit.Assert.assertNull(id, discogsAttributionUrlFor(id))
        }
    }

}
